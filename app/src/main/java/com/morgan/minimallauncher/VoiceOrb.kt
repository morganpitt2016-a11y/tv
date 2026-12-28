package com.morgan.minimallauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/**
 * The listening light: a ball of smoked glass with a streak of light running through it. The streak rises and falls with
 * your voice, and ripples by itself while the words are worked out.
 */
internal class VoiceOrb(c: Context) : View(c) {
    /** How loud you are, 0 to 1. */
    @Volatile var level = 0f
    /** You've finished: it's working out the words. */
    @Volatile var thinking = false

    private val d = c.resources.displayMetrics.density
    private var now = 0f
    private val t0 = SystemClock.uptimeMillis()
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d }
    private val ball = Path()
    private val wave = Path()
    /** The streak, widest and faintest first (a soft glow without blurring, which TV boxes are slow at). */
    private val strokes = listOf(15f to 0x16, 10f to 0x22, 6f to 0x40, 3f to 0x90, 1.4f to 0xFF).map { (w, a) ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = w * d; strokeCap = Paint.Cap.ROUND; alpha = a }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val r = minOf(w, h) / 2f - d
        val cx = w / 2f; val cy = h / 2f
        ball.reset(); ball.addCircle(cx, cy, r, Path.Direction.CW)
        glass.shader = LinearGradient(0f, cy - r, 0f, cy + r, intArrayOf(0xFF17181C.toInt(), 0xFF3A3C43.toInt(), 0xFF8B8E96.toInt(), 0xFFC4C7CD.toInt()),
            floatArrayOf(0f, 0.42f, 0.72f, 1f), Shader.TileMode.CLAMP)
        shine.shader = RadialGradient(cx, cy - r * 0.75f, r * 0.9f, 0x4DFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        rim.shader = LinearGradient(0f, cy - r, 0f, cy + r, 0x66FFFFFF, 0x1FFFFFFF, Shader.TileMode.CLAMP)
        // Warm at one end, white in the middle, cool blue at the other, fading out at the glass.
        val light = LinearGradient(cx - r, 0f, cx + r, 0f, intArrayOf(0x00FFB37A, 0xFFFFB37A.toInt(), 0xFFFFF3E2.toInt(), 0xFFEAF6FF.toInt(), 0xFF7CC4FF.toInt(), 0x007CC4FF),
            floatArrayOf(0f, 0.2f, 0.42f, 0.58f, 0.8f, 1f), Shader.TileMode.CLAMP)
        strokes.forEach { it.shader = light }
    }

    override fun onDraw(canvas: Canvas) {
        val t = (SystemClock.uptimeMillis() - t0) / 1000f
        val want = if (thinking) 0.35f + 0.25f * sin(t * 6f) else level
        now += (want - now) * 0.22f
        val w = width.toFloat(); val h = height.toFloat()
        val r = minOf(w, h) / 2f - d
        val left = w / 2f - r
        canvas.save()
        canvas.clipPath(ball)
        canvas.drawPaint(glass)
        canvas.drawPaint(shine)
        val tall = r * (0.13f + 0.5f * now)
        wave.reset()
        val steps = 28
        for (i in 0..steps) {
            val f = i / steps.toFloat()
            val ends = sin(f * PI.toFloat())                                   // still where it meets the glass
            val y = h / 2f + ends * tall * (sin(f * 6.3f + t * 3.2f) + 0.35f * sin(f * 11f - t * 4.6f))
            val x = left + f * 2 * r
            if (i == 0) wave.moveTo(x, y) else wave.lineTo(x, y)
        }
        for (p in strokes) canvas.drawPath(wave, p)
        canvas.restore()
        canvas.drawPath(ball, rim)
        postInvalidateOnAnimation()
    }
}
