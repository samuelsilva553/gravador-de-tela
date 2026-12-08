package com.gravador.tela

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.concurrent.Executors

/** Editor leve: seleção de vídeo e corte sem reencodar, preservando as faixas compatíveis. */
class VideoEditorActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var info: TextView
    private lateinit var startLabel: TextView
    private lateinit var endLabel: TextView
    private lateinit var startBar: SeekBar
    private lateinit var endBar: SeekBar
    private lateinit var exportButton: Button
    private var source: Uri? = null
    private var durationUs = 0L
    private var startUs = 0L
    private var endUs = 0L
    private var busy = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun time(ms: Long): String = String.format(Locale.US, "%02d:%02d", ms / 60000, (ms / 1000) % 60)
    private fun label(text: String, size: Float = 15f) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(0xFFFFFFFF.toInt())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF111111.toInt()
        window.navigationBarColor = 0xFF080808.toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
            setBackgroundColor(0xFF101010.toInt())
        }
        root.addView(label("Editor de vídeo", 27f))
        root.addView(label("Corte rápido sem recompactar o vídeo", 14f).apply { setTextColor(0xFFAAAAAA.toInt()) })
        val choose = Button(this).apply { text = "Escolher vídeo"; setOnClickListener { pickVideo() } }
        root.addView(choose, params(0, 18))
        info = label("Selecione um vídeo para começar.")
        root.addView(info, params(0, 20))
        startLabel = label("Início: 00:00")
        root.addView(startLabel, params(0, 10))
        startBar = SeekBar(this).apply { max = 1000; isEnabled = false }
        root.addView(startBar)
        endLabel = label("Fim: 00:00")
        root.addView(endLabel, params(0, 14))
        endBar = SeekBar(this).apply { max = 1000; progress = 1000; isEnabled = false }
        root.addView(endBar)
        startBar.setOnSeekBarChangeListener(listener { p ->
            startUs = (durationUs * p / 1000).coerceAtMost((durationUs - 1).coerceAtLeast(0))
            if (startUs >= endUs) { endUs = minOf(durationUs, startUs + 1_000_000); endBar.progress = (endUs * 1000 / durationUs.coerceAtLeast(1)).toInt() }
            updateLabels()
        })
        endBar.setOnSeekBarChangeListener(listener { p ->
            endUs = (durationUs * p / 1000).coerceAtLeast(minOf(durationUs, startUs + 1))
            if (endUs <= startUs) { startUs = maxOf(0, endUs - 1_000_000); startBar.progress = (startUs * 1000 / durationUs.coerceAtLeast(1)).toInt() }
            updateLabels()
        })
        exportButton = Button(this).apply { text = "Exportar corte"; isEnabled = false; setOnClickListener { export() } }
        root.addView(exportButton, params(0, 24))
        root.addView(label("Dica: o corte é feito sem reencodificação, então a posição final pode ajustar-se ao quadro-chave mais próximo. O arquivo original não é alterado.", 13f).apply { setTextColor(0xFFAAAAAA.toInt()) }, params(0, 18))
        setContentView(root)
    }

    private fun params(weight: Int, top: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, if (weight == 0) LinearLayout.LayoutParams.WRAP_CONTENT else 0, weight.toFloat()).apply { topMargin = dp(top) }
    private fun listener(change: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) { if (user && durationUs > 0) change(p) }
        override fun onStartTrackingTouch(s: SeekBar?) {}
        override fun onStopTrackingTouch(s: SeekBar?) {}
    }

    private fun pickVideo() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "video/*"; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        startActivityForResult(i, 40)
    }

    @Deprecated("Compatibilidade com seleção de documentos")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 40 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
        try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(this, uri)
            durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000
            retriever.release()
            require(durationUs > 0) { "Não foi possível ler a duração deste vídeo." }
            source = uri; startUs = 0; endUs = durationUs
            startBar.isEnabled = true; endBar.isEnabled = true; exportButton.isEnabled = true
            startBar.progress = 0; endBar.progress = 1000
            info.text = "Vídeo carregado • ${time(durationUs / 1000)}"
            updateLabels()
        } catch (e: Exception) { toast("Não foi possível abrir o vídeo: ${e.message}") }
    }

    private fun updateLabels() {
        startLabel.text = "Início: ${time(startUs / 1000)}"
        endLabel.text = "Fim: ${time(endUs / 1000)}"
    }

    private fun export() {
        val uri = source ?: return
        if (busy) return
        busy = true; exportButton.isEnabled = false; exportButton.text = "Exportando…"
        val from = startUs; val to = endUs
        executor.execute {
            var temp: File? = null
            try {
                val tempFile = File(cacheDir, "corte_${System.currentTimeMillis()}.mp4")
                temp = tempFile
                trim(uri, tempFile, from, to)
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "Corte_${System.currentTimeMillis()}.mp4")
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/GravadorDeTela")
                }
                val outUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("Não foi possível criar o arquivo final")
                try {
                    contentResolver.openOutputStream(outUri)?.use { output -> FileInputStream(tempFile).use { input -> input.copyTo(output) } } ?: error("Falha ao salvar o vídeo")
                } catch (e: Exception) { contentResolver.delete(outUri, null, null); throw e }
                runOnUiThread { toast("Corte salvo em Filmes/GravadorDeTela"); finish() }
            } catch (e: Exception) {
                runOnUiThread { toast("Falha na exportação: ${e.message}"); exportButton.isEnabled = true; exportButton.text = "Exportar corte"; busy = false }
            } finally { temp?.delete() }
        }
    }

    private fun trim(uri: Uri, output: File, fromUs: Long, toUs: Long) {
        require(toUs > fromUs) { "O fim precisa ser depois do início." }
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(this, uri, null)
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val map = HashMap<Int, Int>()
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) map[i] = muxer.addTrack(format)
            }
            require(map.isNotEmpty()) { "Nenhuma faixa de áudio ou vídeo compatível." }
            muxer.start()
            map.keys.forEach { extractor.selectTrack(it) }
            extractor.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buffer = java.nio.ByteBuffer.allocate(2 * 1024 * 1024)
            val info = android.media.MediaCodec.BufferInfo()
            while (true) {
                val track = extractor.sampleTrackIndex
                if (track < 0) break
                val sampleTime = extractor.sampleTime
                if (sampleTime < 0 || sampleTime >= toUs) break
                val destTrack = map[track]
                if (destTrack != null) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.set(0, size, (sampleTime - fromUs).coerceAtLeast(0), extractor.sampleFlags)
                    muxer.writeSampleData(destTrack, buffer, info)
                }
                if (!extractor.advance()) break
            }
            muxer.stop()
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    override fun onDestroy() { executor.shutdown(); super.onDestroy() }
}
