package com.gravador.tela

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator

/** Botão de gravar desenhado na mão: círculo vira quadrado arredondado e pulsa gravando. */
class RecordButton(context: Context) : View(context) {

    var active: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                morphTo(if (value) 1f else 0f)
            }
        }

    private var morph = 0f
    private var pulse = 0f
    private var morphAnim: ValueAnimator? = null
    private var pulseAnim: ValueAnimator? = null

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x66FFFFFF
    }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFFFFF.toInt()
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun morphTo(target: Float) {
        morphAnim?.cancel()
        morphAnim = ValueAnimator.ofFloat(morph, target).apply {
            duration = 220
            addUpdateListener {
                morph = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        if (target == 1f) startPulse() else stopPulse()
    }

    private fun startPulse() {
        pulseAnim?.cancel()
        pulseAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                pulse = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnim?.cancel()
        pulseAnim = null
        pulse = 0f
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active) startPulse()
    }

    override fun onDetachedFromWindow() {
        morphAnim?.cancel()
        pulseAnim?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val r = minOf(w, h) / 2f
        glowPaint.shader = RadialGradient(
            w / 2f, h / 2f, r,
            intArrayOf(0x55FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP
        )
        ringPaint.strokeWidth = r * 0.04f
        pulsePaint.strokeWidth = r * 0.03f
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f

        canvas.drawCircle(cx, cy, r, glowPaint)
        canvas.drawCircle(cx, cy, r * 0.72f, ringPaint)

        if (morph > 0.5f) {
            pulsePaint.alpha = ((1f - pulse) * 200).toInt()
            canvas.drawCircle(cx, cy, r * (0.72f + 0.26f * pulse), pulsePaint)
        }

        val half = lerp(r * 0.56f, r * 0.30f, morph)
        val corner = lerp(half, r * 0.10f, morph)
        fillPaint.shader = LinearGradient(
            cx - half, cy - half, cx + half, cy + half,
            0xFFFFFFFF.toInt(), 0xFF7A7A7A.toInt(), Shader.TileMode.CLAMP
        )
        box.set(cx - half, cy - half, cx + half, cy + half)
        canvas.drawRoundRect(box, corner, corner, fillPaint)
    }
}
