package com.gravador.tela

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import java.io.File
import java.nio.ByteOrder

/**
 * Captura som interno (AudioPlaybackCapture), microfone, ou os dois misturados,
 * codifica em AAC e grava num .m4a temporário. O serviço junta com o vídeo no final.
 */
class AudioEngine(
    private val projection: MediaProjection,
    private val useInternal: Boolean,
    private val useMic: Boolean,
    private val outFile: File,
    private val micGain: Float,
    private val intGain: Float
) {
    @Volatile var paused = false
    @Volatile private var running = false
    private var thread: Thread? = null
    private var internalRec: AudioRecord? = null
    private var micRec: AudioRecord? = null

    private companion object {
        const val RATE = 44100
        const val FRAMES = 1024
    }

    @SuppressLint("MissingPermission")
    fun start() {
        try {
            if (useInternal) {
                val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                val fmt = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()
                internalRec = AudioRecord.Builder()
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(FRAMES * 4 * 8)
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build()
                if (internalRec?.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("captura de som interno indisponível")
                }
            }
            if (useMic) {
                val min = AudioRecord.getMinBufferSize(
                    RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                micRec = AudioRecord(
                    MediaRecorder.AudioSource.MIC, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(min, FRAMES * 2 * 8)
                )
                if (micRec?.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("microfone indisponível")
                }
            }
            internalRec?.startRecording()
            micRec?.startRecording()
            running = true
            thread = Thread { loop() }.also { it.start() }
        } catch (e: Exception) {
            releaseRecords()
            throw e
        }
    }

    fun stop() {
        running = false
        try { thread?.join(8000) } catch (_: InterruptedException) {}
        thread = null
        releaseRecords()
    }

    private fun releaseRecords() {
        try { internalRec?.stop() } catch (_: Exception) {}
        try { internalRec?.release() } catch (_: Exception) {}
        internalRec = null
        try { micRec?.stop() } catch (_: Exception) {}
        try { micRec?.release() } catch (_: Exception) {}
        micRec = null
    }

    private fun clip(v: Int): Short = v.coerceIn(-32768, 32767).toShort()

    private fun loop() {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var track = -1
        var started = false
        try {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            codec = c
            val m = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            val info = MediaCodec.BufferInfo()

            fun drain(eos: Boolean) {
                var tries = 0
                while (true) {
                    val idx = c.dequeueOutputBuffer(info, if (eos) 10_000L else 0L)
                    if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        tries++
                        if (!eos || tries > 300) return
                        continue
                    }
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = m.addTrack(c.outputFormat)
                        m.start()
                        started = true
                        continue
                    }
                    if (idx < 0) continue
                    val buf = c.getOutputBuffer(idx)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                    if (buf != null && info.size > 0 && started) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        m.writeSampleData(track, buf, info)
                    }
                    c.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }

            val pcm = ShortArray(FRAMES * 2)
            val micBuf = ShortArray(FRAMES)
            var totalFrames = 0L

            while (running) {
                java.util.Arrays.fill(pcm, 0.toShort())
                var got = false

                val ir = internalRec
                if (ir != null) {
                    val n = ir.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                    if (n > 0) {
                        got = true
                        if (intGain != 1f) {
                            for (k in 0 until n) pcm[k] = clip((pcm[k] * intGain).toInt())
                        }
                    }
                }
                val mr = micRec
                if (mr != null) {
                    val n = mr.read(micBuf, 0, micBuf.size, AudioRecord.READ_BLOCKING)
                    if (n > 0) {
                        got = true
                        for (k in 0 until n) {
                            val v = (micBuf[k] * micGain).toInt()
                            pcm[2 * k] = clip(pcm[2 * k] + v)
                            pcm[2 * k + 1] = clip(pcm[2 * k + 1] + v)
                        }
                    }
                }
                if (!got) {
                    Thread.sleep(5)
                    continue
                }
                if (paused) continue

                var idx = -1
                var tries = 0
                while (idx < 0 && tries < 50) {
                    drain(false)
                    idx = c.dequeueInputBuffer(10_000L)
                    tries++
                }
                if (idx >= 0) {
                    val ib = c.getInputBuffer(idx)!!
                    ib.clear()
                    ib.order(ByteOrder.LITTLE_ENDIAN)
                    ib.asShortBuffer().put(pcm, 0, pcm.size)
                    val pts = totalFrames * 1_000_000L / RATE
                    c.queueInputBuffer(idx, 0, pcm.size * 2, pts, 0)
                    totalFrames += FRAMES
                }
            }

            var idx = -1
            var tries = 0
            while (idx < 0 && tries < 100) {
                drain(false)
                idx = c.dequeueInputBuffer(10_000L)
                tries++
            }
            if (idx >= 0) {
                c.queueInputBuffer(
                    idx, 0, 0, totalFrames * 1_000_000L / RATE,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                )
            }
            drain(true)
        } catch (_: Exception) {
            // áudio falhou: o serviço salva só o vídeo
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { if (started) muxer?.stop() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
        }
    }
}
