package com.gravador.tela

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

private val ACCENT = 0xFFFFFFFF.toInt()
private val ACCENT2 = 0xFF8C8C8C.toInt()
private val ON_ACCENT = 0xFF000000.toInt()
private val TXT = 0xFFFFFFFF.toInt()
private val SUB = 0xFF9E9E9E.toInt()
private const val GLASS = 0x14FFFFFF
private const val STROKE = 0x24FFFFFF

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 500L)
        }
    }

    private lateinit var timerTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var recBtn: RecordButton
    private lateinit var pauseBtn: ImageView
    private lateinit var lastCard: LinearLayout
    private lateinit var lastName: TextView
    private lateinit var micBox: View
    private lateinit var intBox: View

    private lateinit var cAudio: Choice
    private lateinit var cRes: Choice
    private lateinit var cFps: Choice
    private lateinit var cBit: Choice
    private lateinit var cCodec: Choice
    private lateinit var cOrient: Choice
    private lateinit var cCount: Choice
    private lateinit var swOff: Switch
    private lateinit var swVib: Switch

    private var audioWanted = 0
    private var lastRenderedState = -1
    private var lastRenderedStatus = ""
    private var lastRenderedTimer = ""
    private var lastRenderedUri: String? = null
    private var lastRenderedName = ""

    private companion object {
        const val REQ_PERM = 10
        const val REQ_PROJ = 11
    }

    // ------------------------------------------------------------ UI helpers

    private fun prefs(): SharedPreferences = getSharedPreferences("cfg", Context.MODE_PRIVATE)

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun shape(fill: Int, radiusDp: Int, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != 0) setStroke(dp(1), stroke)
        }

    private fun accentBg(radiusDp: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(ACCENT, ACCENT2)).apply {
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun txt(t: String, sp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = t
            textSize = sp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun lp(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(top) }

    private fun sub(t: String, top: Int = 16): TextView =
        txt(t, 13f, SUB).apply { layoutParams = lp(top) }

    private fun card(title: String?, vararg kids: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(GLASS, 22, STROKE)
            setPadding(dp(16), dp(16), dp(16), dp(18))
            if (title != null) {
                addView(txt(title, 12f, ACCENT, true).apply { letterSpacing = 0.18f })
            }
            for (k in kids) addView(k)
        }

    /** Seleção em chips: uma linha ou mais, selecionado com gradiente. */
    private inner class Choice(
        val key: String,
        labels: List<String>,
        def: Int,
        perRow: Int,
        val onChange: (Int) -> Unit = {}
    ) {
        val root = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lp(8)
        }
        var selected: Int = prefs().getInt(key, def)
        private val cells = ArrayList<TextView>()

        init {
            var row: LinearLayout? = null
            for ((i, label) in labels.withIndex()) {
                if (i % perRow == 0) {
                    val r = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
                    root.addView(r, lp(if (i == 0) 0 else 8))
                    row = r
                }
                val t = TextView(this@MainActivity).apply {
                    text = label
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(12), dp(6), dp(12))
                    setOnClickListener { select(i) }
                }
                cells.add(t)
                row!!.addView(
                    t,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (i % perRow != 0) leftMargin = dp(8)
                    }
                )
            }
            val rem = labels.size % perRow
            if (rem != 0) {
                repeat(perRow - rem) {
                    row!!.addView(
                        View(this@MainActivity),
                        LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(8) }
                    )
                }
            }
            paint()
        }

        fun select(i: Int) {
            selected = i
            paint()
            prefs().edit().putInt(key, i).apply()
            onChange(i)
        }

        private fun paint() {
            for ((i, t) in cells.withIndex()) {
                if (i == selected) {
                    t.background = accentBg(12)
                    t.setTextColor(ON_ACCENT)
                    t.typeface = Typeface.DEFAULT_BOLD
                } else {
                    t.background = shape(GLASS, 12, STROKE)
                    t.setTextColor(0xFFBDBDBD.toInt())
                    t.typeface = Typeface.DEFAULT
                }
            }
        }
    }

    private fun gainBox(title: String, key: String): LinearLayout {
        val head = txt("$title: ${prefs().getInt(key, 100)}%", 13f, SUB).apply { layoutParams = lp(16) }
        val sb = SeekBar(this).apply {
            max = 300
            progress = prefs().getInt(key, 100)
            progressTintList = ColorStateList.valueOf(ACCENT)
            thumbTintList = ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    head.text = "$title: $p%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    prefs().edit().putInt(key, s?.progress ?: 100).apply()
                }
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(head)
            addView(sb)
        }
    }

    private fun switchRow(label: String, key: String, def: Boolean): Switch =
        Switch(this).apply {
            text = label
            textSize = 15f
            setTextColor(TXT)
            isChecked = prefs().getBoolean(key, def)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(ACCENT, 0xFF8A8A8A.toInt()))
            trackTintList = ColorStateList(states, intArrayOf(0x66FFFFFF, 0x33FFFFFF))
            setPadding(0, dp(10), 0, dp(10))
            layoutParams = lp(6)
            setOnCheckedChangeListener { _, c -> prefs().edit().putBoolean(key, c).apply() }
        }

    private fun pill(label: String, primary: Boolean, onClick: () -> Unit): TextView =
        txt(label, 14f, if (primary) ON_ACCENT else TXT, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(13), dp(8), dp(13))
            background = if (primary) accentBg(14) else shape(GLASS, 14, STROKE)
            setOnClickListener { onClick() }
        }

    // ------------------------------------------------------------ construção da tela

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(36))
        }
        scroll.addView(col)
        setContentView(scroll)

        // cabeçalho
        col.addView(txt("Gravador De Tela", 30f, TXT, true))
        col.addView(sub("Leve, sem anúncios, com som interno", 2))

        // herói: timer + botão + pausa + status
        timerTv = txt("00:00", 48f, TXT).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        recBtn = RecordButton(this).apply { setOnClickListener { onRecClick() } }
        pauseBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_pause)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = shape(0x1FFFFFFF, 28, STROKE)
            visibility = View.INVISIBLE
            setOnClickListener { send(RecorderService.ACTION_PAUSE) }
        }
        statusTv = txt("Pronto para gravar", 14f, SUB).apply { gravity = Gravity.CENTER }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(
                recBtn,
                LinearLayout.LayoutParams(dp(170), dp(170)).apply {
                    leftMargin = dp(12); rightMargin = dp(12)
                }
            )
            addView(pauseBtn, LinearLayout.LayoutParams(dp(56), dp(56)))
        }
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = shape(GLASS, 28, STROKE)
            setPadding(dp(16), dp(22), dp(16), dp(22))
            addView(timerTv, lp())
            addView(row, lp(8))
            addView(statusTv, lp(8))
        }
        col.addView(hero, lp(20))

        // Acesso direto ao editor, separado das configurações do gravador.
        col.addView(
            card("EDIÇÃO DE VÍDEO",
                txt("Corte trechos dos seus vídeos sem alterar o arquivo original.", 13f, SUB).apply { layoutParams = lp(6) },
                pill("Abrir editor de vídeo", true) { startActivity(Intent(this, VideoEditorActivity::class.java)) }
            ), lp(14)
        )

        // áudio
        cAudio = Choice("audio", listOf("Sem áudio", "Microfone", "Som interno", "Interno + Mic"), 2, 2) {
            updateGainBoxes(it)
        }
        micBox = gainBox("Volume do microfone", "micgain")
        intBox = gainBox("Volume do som interno", "intgain")
        col.addView(
            card("ÁUDIO", cAudio.root, micBox, intBox).also {
                // card() já adicionou os filhos: garante margem de topo do primeiro chip
            },
            lp(14)
        )
        updateGainBoxes(cAudio.selected)

        // vídeo
        cRes = Choice("res", listOf("480p", "720p", "1080p", "1440p", "Nativa"), 1, 3)
        cFps = Choice("fps", listOf("24", "30", "60", "90"), 1, 4)
        cBit = Choice("bit", listOf("Auto", "4 Mbps", "8 Mbps", "16 Mbps", "24 Mbps", "40 Mbps"), 0, 3)
        cCodec = Choice("codec", listOf("H.264 (compatível)", "HEVC (arquivo menor)"), 0, 2)
        col.addView(
            card(
                "VÍDEO",
                sub("Resolução", 10), cRes.root,
                sub("Taxa de quadros (fps)"), cFps.root,
                sub("Qualidade (bitrate)"), cBit.root,
                sub("Codec"), cCodec.root
            ),
            lp(14)
        )

        // gravação
        cOrient = Choice("orient", listOf("Automática", "Retrato", "Paisagem"), 0, 3)
        cCount = Choice("count", listOf("Sem", "3 s", "5 s", "10 s"), 1, 4)
        swOff = switchRow("Parar ao bloquear a tela", "screenoff", true)
        swVib = switchRow("Vibrar ao iniciar e parar", "vib", false)
        col.addView(
            card(
                "GRAVAÇÃO",
                sub("Orientação do vídeo", 10), cOrient.root,
                sub("Contagem regressiva"), cCount.root,
                swOff, swVib
            ),
            lp(14)
        )

        // última gravação
        lastName = txt("", 13f, SUB).apply { layoutParams = lp(8) }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                pill("Assistir", true) { openLast() },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(
                pill("Compartilhar", false) { shareLast() },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = dp(8)
                }
            )
        }
        btnRow.layoutParams = lp(12)
        lastCard = card("ÚLTIMA GRAVAÇÃO", lastName, btnRow)
        col.addView(lastCard, lp(14))

        col.addView(
            txt(
                "Salvo em Filmes/GravadorDeTela. Alguns apps e jogos bloqueiam a captura do som " +
                    "interno; se o vídeo sair mudo, use Microfone ou Interno + Mic. " +
                    "A orientação é definida quando a gravação começa.",
                12f, SUB
            ).apply { layoutParams = lp(16) }
        )
    }

    private fun updateGainBoxes(mode: Int) {
        micBox.visibility = if (mode == 1 || mode == 3) View.VISIBLE else View.GONE
        intBox.visibility = if (mode == 2 || mode == 3) View.VISIBLE else View.GONE
    }

    override fun onStart() {
        super.onStart()
        RecorderService.listener = { runOnUiThread { render() } }
        handler.post(ticker)
    }

    override fun onStop() {
        RecorderService.listener = null
        handler.removeCallbacks(ticker)
        super.onStop()
    }

    // ------------------------------------------------------------ estado

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) {
            String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        } else {
            String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
        }
    }

    private fun render() {
        val st = RecorderService.state
        val active = st == RecorderService.S_COUNT || st == RecorderService.S_REC || st == RecorderService.S_PAUSE
        if (st != lastRenderedState) {
            recBtn.active = active
            recBtn.alpha = if (st == RecorderService.S_SAVE) 0.5f else 1f
            pauseBtn.visibility = if (st == RecorderService.S_REC || st == RecorderService.S_PAUSE) View.VISIBLE else View.INVISIBLE
            pauseBtn.setImageResource(if (st == RecorderService.S_PAUSE) R.drawable.ic_play else R.drawable.ic_pause)
            lastRenderedState = st
        }
        val timer: String
        val status: String
        when (st) {
            RecorderService.S_COUNT -> { timer = RecorderService.countLeft.toString(); status = "Começando… abra o app que quer gravar" }
            RecorderService.S_REC -> { timer = fmt(RecorderService.elapsedMs()); status = "Gravando" }
            RecorderService.S_PAUSE -> { timer = fmt(RecorderService.elapsedMs()); status = "Pausado" }
            RecorderService.S_SAVE -> { timer = fmt(RecorderService.elapsedMs()); status = "Salvando vídeo…" }
            else -> { timer = "00:00"; status = RecorderService.lastMessage ?: "Pronto para gravar" }
        }
        if (timer != lastRenderedTimer) { timerTv.text = timer; lastRenderedTimer = timer }
        if (status != lastRenderedStatus) { statusTv.text = status; lastRenderedStatus = status }
        val uri = prefs().getString("last_uri", null)
        val name = prefs().getString("last_name", "") ?: ""
        if (uri != lastRenderedUri) { lastCard.visibility = if (uri == null) View.GONE else View.VISIBLE; lastRenderedUri = uri }
        if (name != lastRenderedName) { lastName.text = name; lastRenderedName = name }
    }

    // ------------------------------------------------------------ ações

    private fun send(action: String) {
        startService(Intent(this, RecorderService::class.java).setAction(action))
    }

    private fun onRecClick() {
        when (RecorderService.state) {
            RecorderService.S_IDLE -> prepareStart()
            RecorderService.S_SAVE -> {}
            else -> send(RecorderService.ACTION_STOP)
        }
    }

    private fun prepareStart() {
        audioWanted = cAudio.selected
        val need = ArrayList<String>()
        if (audioWanted != 0 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) need.add(Manifest.permission.POST_NOTIFICATIONS)

        if (need.isEmpty()) askProjection() else requestPermissions(need.toTypedArray(), REQ_PERM)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code != REQ_PERM) return
        if (audioWanted != 0 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            audioWanted = 0
            Toast.makeText(this, "Sem permissão de áudio: gravando sem som", Toast.LENGTH_LONG).show()
        }
        askProjection()
    }

    private fun askProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJ)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJ) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Captura de tela não autorizada", Toast.LENGTH_SHORT).show()
            return
        }

        val target = intArrayOf(480, 720, 1080, 1440, 0)[cRes.selected]
        val fps = intArrayOf(24, 30, 60, 90)[cFps.selected]
        val mbps = if (cBit.selected == 0) 0 else intArrayOf(4, 8, 16, 24, 40)[cBit.selected - 1]
        val count = intArrayOf(0, 3, 5, 10)[cCount.selected]

        val i = Intent(this, RecorderService::class.java)
            .setAction(RecorderService.ACTION_START)
            .putExtra(RecorderService.EXTRA_CODE, resultCode)
            .putExtra(RecorderService.EXTRA_DATA, data)
            .putExtra(RecorderService.EXTRA_SHORT, target)
            .putExtra(RecorderService.EXTRA_ORIENT, cOrient.selected)
            .putExtra(RecorderService.EXTRA_FPS, fps)
            .putExtra(RecorderService.EXTRA_MBPS, mbps)
            .putExtra(RecorderService.EXTRA_HEVC, cCodec.selected == 1)
            .putExtra(RecorderService.EXTRA_AUDIO, audioWanted)
            .putExtra(RecorderService.EXTRA_MIC_GAIN, prefs().getInt("micgain", 100))
            .putExtra(RecorderService.EXTRA_INT_GAIN, prefs().getInt("intgain", 100))
            .putExtra(RecorderService.EXTRA_COUNT, count)
            .putExtra(RecorderService.EXTRA_SCREEN_OFF, swOff.isChecked)
            .putExtra(RecorderService.EXTRA_VIB, swVib.isChecked)
        startForegroundService(i)
        moveTaskToBack(true)
    }

    private fun openLast() {
        val u = prefs().getString("last_uri", null) ?: return
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse(u), "video/mp4")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: Exception) {
            Toast.makeText(this, "Não foi possível abrir o vídeo", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareLast() {
        val u = prefs().getString("last_uri", null) ?: return
        try {
            val send = Intent(Intent.ACTION_SEND)
                .setType("video/mp4")
                .putExtra(Intent.EXTRA_STREAM, Uri.parse(u))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, "Compartilhar gravação"))
        } catch (_: Exception) {
            Toast.makeText(this, "Não foi possível compartilhar", Toast.LENGTH_SHORT).show()
        }
    }
}
