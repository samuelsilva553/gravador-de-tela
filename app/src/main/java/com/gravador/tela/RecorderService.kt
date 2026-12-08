package com.gravador.tela

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.Display
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecorderService : Service() {

    companion object {
        const val ACTION_START = "com.gravador.tela.START"
        const val ACTION_STOP = "com.gravador.tela.STOP"
        const val ACTION_PAUSE = "com.gravador.tela.PAUSE"

        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val EXTRA_SHORT = "short"      // lado menor alvo em px (0 = nativo)
        const val EXTRA_ORIENT = "orient"    // 0 auto, 1 retrato, 2 paisagem
        const val EXTRA_FPS = "fps"
        const val EXTRA_MBPS = "mbps"        // 0 = automático
        const val EXTRA_HEVC = "hevc"
        const val EXTRA_AUDIO = "audio"      // 0 nenhum, 1 mic, 2 interno, 3 interno + mic
        const val EXTRA_MIC_GAIN = "micgain"
        const val EXTRA_INT_GAIN = "intgain"
        const val EXTRA_COUNT = "count"
        const val EXTRA_SCREEN_OFF = "screenoff"
        const val EXTRA_VIB = "vib"

        const val S_IDLE = 0
        const val S_COUNT = 1
        const val S_REC = 2
        const val S_PAUSE = 3
        const val S_SAVE = 4

        private const val CH = "rec"
        private const val NID = 1

        @Volatile var state = S_IDLE
        @Volatile var countLeft = 0
        @Volatile var lastMessage: String? = null
        @Volatile var listener: (() -> Unit)? = null
        @Volatile private var baseMs = 0L
        @Volatile private var runStart = 0L

        fun elapsedMs(): Long =
            baseMs + (if (runStart > 0L) SystemClock.elapsedRealtime() - runStart else 0L)
    }

    private val handler = Handler(Looper.getMainLooper())

    private var projection: MediaProjection? = null
    private var vDisplay: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var audio: AudioEngine? = null
    private var videoFile: File? = null
    private var audioFile: File? = null

    private var cfgShort = 720
    private var cfgOrient = 0
    private var cfgFps = 30
    private var cfgMbps = 0
    private var cfgHevc = false
    private var cfgAudio = 0
    private var cfgMic = 1f
    private var cfgInt = 1f
    private var cfgCount = 0
    private var cfgScreenOff = true
    private var cfgVib = false

    private var receiverOn = false
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (state == S_REC || state == S_PAUSE) finishRecording()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_START -> start(intent)
            ACTION_STOP -> stopRequested()
            ACTION_PAUSE -> togglePause()
            else -> if (state == S_IDLE) stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (state == S_COUNT || state == S_REC || state == S_PAUSE) {
            releaseAll()
            state = S_IDLE
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------ início

    @Suppress("DEPRECATION")
    private fun start(i: Intent) {
        val audioMode = i.getIntExtra(EXTRA_AUDIO, 0)
        createChannel()

        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if ((audioMode == 1 || audioMode == 3) && Build.VERSION.SDK_INT >= 30) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        startForeground(NID, buildNotification(), type)
        if (state != S_IDLE) return

        try {
            lastMessage = null
            cfgAudio = audioMode
            cfgShort = i.getIntExtra(EXTRA_SHORT, 720)
            cfgOrient = i.getIntExtra(EXTRA_ORIENT, 0)
            cfgFps = i.getIntExtra(EXTRA_FPS, 30)
            cfgMbps = i.getIntExtra(EXTRA_MBPS, 0)
            cfgHevc = i.getBooleanExtra(EXTRA_HEVC, false)
            cfgMic = i.getIntExtra(EXTRA_MIC_GAIN, 100) / 100f
            cfgInt = i.getIntExtra(EXTRA_INT_GAIN, 100) / 100f
            cfgCount = i.getIntExtra(EXTRA_COUNT, 0)
            cfgScreenOff = i.getBooleanExtra(EXTRA_SCREEN_OFF, true)
            cfgVib = i.getBooleanExtra(EXTRA_VIB, false)

            val code = i.getIntExtra(EXTRA_CODE, 0)
            val data = i.getParcelableExtra<Intent>(EXTRA_DATA)
                ?: throw IllegalStateException("sem dados de captura")

            val mpm = getSystemService(MediaProjectionManager::class.java)
            val p = mpm.getMediaProjection(code, data)
            projection = p
            // Obrigatório registrar o callback antes de criar o VirtualDisplay (Android 14+)
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (projection !== p) return
                    if (state == S_COUNT) abort(getString(R.string.cancelado))
                    else if (state == S_REC || state == S_PAUSE) finishRecording()
                }
            }, handler)

            countLeft = cfgCount
            state = S_COUNT
            refresh()
            tickCount()
        } catch (e: Exception) {
            fail(e)
        }
    }

    private fun tickCount() {
        if (state != S_COUNT) return
        if (countLeft <= 0) {
            begin()
            return
        }
        refresh()
        handler.postDelayed({
            countLeft--
            tickCount()
        }, 1000L)
    }

    @Suppress("DEPRECATION")
    private fun realMetrics(): DisplayMetrics {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val m = DisplayMetrics()
        d.getRealMetrics(m)
        return m
    }

    private fun begin() {
        try {
            val m = realMetrics()
            var sw = m.widthPixels
            var sh = m.heightPixels
            if ((cfgOrient == 1 && sw > sh) || (cfgOrient == 2 && sh > sw)) {
                val t = sw; sw = sh; sh = t
            }
            val shortSide = minOf(sw, sh)
            val scale = if (cfgShort == 0 || cfgShort >= shortSide) 1f else cfgShort.toFloat() / shortSide
            val w = maxOf(2, (sw * scale).toInt() and 1.inv())
            val h = maxOf(2, (sh * scale).toInt() and 1.inv())
            val bitrate = if (cfgMbps > 0) cfgMbps * 1_000_000
            else (w.toLong() * h * cfgFps / 7).toInt().coerceIn(2_000_000, 40_000_000)

            val stamp = System.currentTimeMillis()
            val vf = File(cacheDir, "v_$stamp.mp4")
            videoFile = vf

            val r = newRecorder()
            recorder = r
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setVideoEncoder(
                if (cfgHevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264
            )
            r.setVideoSize(w, h)
            r.setVideoFrameRate(cfgFps)
            r.setVideoEncodingBitRate(bitrate)
            r.setOutputFile(vf.absolutePath)
            r.prepare()

            val p = projection ?: throw IllegalStateException("captura encerrada")
            vDisplay = p.createVirtualDisplay(
                "gravador", w, h, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, null
            )
            r.start()

            if (cfgAudio != 0) {
                val af = File(cacheDir, "a_$stamp.m4a")
                audioFile = af
                val eng = AudioEngine(
                    p,
                    cfgAudio == 2 || cfgAudio == 3,
                    cfgAudio == 1 || cfgAudio == 3,
                    af, cfgMic, cfgInt
                )
                audio = eng
                eng.start()
            }

            baseMs = 0L
            runStart = SystemClock.elapsedRealtime()
            state = S_REC
            if (cfgScreenOff) registerScreenOff()
            vibrate()
            refresh()
        } catch (e: Exception) {
            fail(e)
        }
    }

    // ------------------------------------------------------------ controle

    private fun stopRequested() {
        when (state) {
            S_COUNT -> abort(getString(R.string.cancelado))
            S_REC, S_PAUSE -> finishRecording()
            S_IDLE -> stopSelf()
            else -> {}
        }
    }

    private fun togglePause() {
        try {
            if (state == S_REC) {
                recorder?.pause()
                audio?.paused = true
                baseMs = elapsedMs()
                runStart = 0L
                state = S_PAUSE
            } else if (state == S_PAUSE) {
                recorder?.resume()
                audio?.paused = false
                runStart = SystemClock.elapsedRealtime()
                state = S_REC
            }
        } catch (_: Exception) {}
        refresh()
    }

    private fun finishRecording() {
        unregisterScreenOff()
        baseMs = elapsedMs()
        runStart = 0L
        state = S_SAVE
        refresh()

        var ok = true
        try { recorder?.stop() } catch (_: RuntimeException) { ok = false }
        try { vDisplay?.release() } catch (_: Exception) {}
        vDisplay = null
        try { recorder?.reset(); recorder?.release() } catch (_: Exception) {}
        recorder = null

        val p = projection
        projection = null
        val eng = audio
        audio = null
        val vf = videoFile
        val af = audioFile
        videoFile = null
        audioFile = null

        Thread {
            try { eng?.stop() } catch (_: Exception) {}
            try { p?.stop() } catch (_: Exception) {}
            var result: Pair<Uri, String>? = null
            if (ok && vf != null && vf.exists() && vf.length() > 0L) {
                try {
                    result = mux(vf, if (eng != null) af else null)
                } catch (_: Exception) {
                    result = null
                }
            }
            try { vf?.delete() } catch (_: Exception) {}
            try { af?.delete() } catch (_: Exception) {}
            handler.post { onSaved(result) }
        }.start()
    }

    private fun onSaved(result: Pair<Uri, String>?) {
        state = S_IDLE
        if (result != null) {
            getSharedPreferences("cfg", Context.MODE_PRIVATE).edit()
                .putString("last_uri", result.first.toString())
                .putString("last_name", result.second)
                .apply()
            lastMessage = getString(R.string.salvo)
        } else {
            lastMessage = getString(R.string.erro_curto)
        }
        vibrate()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        listener?.invoke()
    }

    private fun abort(msg: String) {
        releaseAll()
        state = S_IDLE
        lastMessage = msg
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        listener?.invoke()
    }

    private fun fail(e: Exception) {
        releaseAll()
        state = S_IDLE
        lastMessage = getString(R.string.erro_iniciar) + ": " + (e.message ?: e.javaClass.simpleName)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        listener?.invoke()
    }

    private fun releaseAll() {
        handler.removeCallbacksAndMessages(null)
        unregisterScreenOff()
        runStart = 0L
        try { audio?.stop() } catch (_: Exception) {}
        audio = null
        try { vDisplay?.release() } catch (_: Exception) {}
        vDisplay = null
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.reset(); recorder?.release() } catch (_: Exception) {}
        recorder = null
        val p = projection
        projection = null
        try { p?.stop() } catch (_: Exception) {}
        try { videoFile?.delete() } catch (_: Exception) {}
        try { audioFile?.delete() } catch (_: Exception) {}
        videoFile = null
        audioFile = null
    }

    // ------------------------------------------------------------ salvar (junta vídeo + áudio)

    private fun mux(video: File, audioF: File?): Pair<Uri, String> {
        val name = "Gravacao_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"

        // 1) Junta vídeo + áudio num arquivo temporário normal (o MediaMuxer grava
        //    bem em arquivo comum; em descritor do MediaStore o MP4 saía corrompido).
        var finalFile = video
        val hasAudio = audioF != null && audioF.exists() && audioF.length() > 0L
        var merged: File? = null
        if (hasAudio) {
            val out = File(cacheDir, "m_" + System.currentTimeMillis() + ".mp4")
            try {
                muxFiles(video, audioF!!, out)
                if (out.exists() && out.length() > 0L) {
                    merged = out
                    finalFile = out
                }
            } catch (_: Exception) {
                try { out.delete() } catch (_: Exception) {}
            }
        }

        // 2) Copia byte a byte para a galeria. Se a junção falhou, salva o vídeo puro.
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/GravadorDeTela")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val u = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
            ?: throw IllegalStateException("MediaStore recusou o arquivo")
        try {
            contentResolver.openOutputStream(u, "wt")?.use { os ->
                finalFile.inputStream().use { it.copyTo(os, 256 * 1024) }
                os.flush()
            } ?: throw IllegalStateException("não abriu o arquivo")
            contentResolver.update(u, ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }, null, null)
            return Pair(u, name)
        } catch (e: Exception) {
            try { contentResolver.delete(u, null, null) } catch (_: Exception) {}
            throw e
        } finally {
            try { merged?.delete() } catch (_: Exception) {}
        }
    }

    /** Junta as duas trilhas intercalando as amostras por tempo (como um MP4 normal). */
    private fun muxFiles(video: File, audioF: File, out: File) {
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val ve = MediaExtractor()
        var ae: MediaExtractor? = null
        var started = false
        try {
            ve.setDataSource(video.absolutePath)
            val vi = findTrack(ve, "video/")
            ve.selectTrack(vi)
            val vOut = muxer.addTrack(ve.getTrackFormat(vi))

            var aOut = -1
            try {
                val ex = MediaExtractor()
                ex.setDataSource(audioF.absolutePath)
                val ai = findTrack(ex, "audio/")
                ex.selectTrack(ai)
                aOut = muxer.addTrack(ex.getTrackFormat(ai))
                ae = ex
            } catch (_: Exception) {
                ae = null
            }

            muxer.start()
            started = true

            val buf = ByteBuffer.allocate(8 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val vt = if (ve.sampleTrackIndex >= 0) ve.sampleTime else -1L
                val at = if (ae != null && ae.sampleTrackIndex >= 0) ae.sampleTime else -1L
                if (vt < 0 && at < 0) break
                val useVideo = vt >= 0 && (at < 0 || vt <= at)
                val ex = if (useVideo) ve else ae!!
                val track = if (useVideo) vOut else aOut

                buf.clear()
                val size = ex.readSampleData(buf, 0)
                if (size < 0) {
                    ex.advance()
                    continue
                }
                info.set(0, size, ex.sampleTime, ex.sampleFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(track, buf, info)
                ex.advance()
            }
            muxer.stop()
            started = false
        } finally {
            try { if (started) muxer.stop() } catch (_: Exception) {}
            try { muxer.release() } catch (_: Exception) {}
            try { ve.release() } catch (_: Exception) {}
            try { ae?.release() } catch (_: Exception) {}
        }
    }

    private fun findTrack(ex: MediaExtractor, prefix: String): Int {
        for (t in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(t).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith(prefix)) return t
        }
        throw IllegalStateException("trilha $prefix não encontrada")
    }

    // ------------------------------------------------------------ utilidades

    @Suppress("DEPRECATION")
    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()

    private fun registerScreenOff() {
        if (receiverOn) return
        val f = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenOff, f, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenOff, f)
        }
        receiverOn = true
    }

    private fun unregisterScreenOff() {
        if (!receiverOn) return
        try { unregisterReceiver(screenOff) } catch (_: Exception) {}
        receiverOn = false
    }

    private fun vibrate() {
        if (!cfgVib) return
        try {
            getSystemService(Vibrator::class.java)
                ?.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    private fun refresh() {
        try {
            getSystemService(NotificationManager::class.java).notify(NID, buildNotification())
        } catch (_: Exception) {}
        listener?.invoke()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH, getString(R.string.canal), NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun action(icon: Int, title: Int, act: String, code: Int): Notification.Action {
        val pi = PendingIntent.getService(
            this, code,
            Intent(this, RecorderService::class.java).setAction(act),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Action.Builder(
            Icon.createWithResource(this, icon), getString(title), pi
        ).build()
    }

    private fun buildNotification(): Notification {
        val text = when (state) {
            S_COUNT -> getString(R.string.comeca_em, countLeft)
            S_REC -> getString(R.string.gravando)
            S_PAUSE -> getString(R.string.pausado)
            S_SAVE -> getString(R.string.salvando)
            else -> getString(R.string.preparando)
        }
        val openPi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openPi)
            .setColor(0xFFFFFFFF.toInt())
            .setOngoing(true)
        if (state == S_REC) {
            b.addAction(action(R.drawable.ic_pause, R.string.pausar, ACTION_PAUSE, 2))
        } else if (state == S_PAUSE) {
            b.addAction(action(R.drawable.ic_play, R.string.retomar, ACTION_PAUSE, 2))
        }
        if (state == S_COUNT || state == S_REC || state == S_PAUSE) {
            b.addAction(action(R.drawable.ic_stop, R.string.parar, ACTION_STOP, 3))
        }
        return b.build()
    }
}
