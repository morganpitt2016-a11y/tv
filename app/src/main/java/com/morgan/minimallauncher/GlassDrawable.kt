package com.morgan.minimallauncher

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Clear glass over the home picture: the ready-made blurred copy of what's behind it, a neutral tint and light along
 * the top edge. Everything is painted straight on (no live blur, no clipping), so it costs the TV next to nothing.
 */
class GlassDrawable(private val radius: Float, private val tint: Int, density: Float) : Drawable() {
    private val now = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val before = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val film = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.75f * density }
    private val box = RectF()
    private val line = RectF()
    private val place = Matrix()
    private var small: Bitmap? = null
    private var old: Bitmap? = null
    private var mix = 1f
    private var stageW = 0f; private var stageH = 0f
    private var x = 0f; private var y = 0f
    private var fade: ValueAnimator? = null

    /** Where this glass sits on the stage, so the blur lines up with the picture behind it. */
    fun setPlace(left: Float, top: Float, w: Float, h: Float) {
        if (left == x && top == y && w == stageW && h == stageH) return
        x = left; y = top; stageW = w; stageH = h
        aim(); invalidateSelf()
    }

    fun show(blur: Bitmap, ms: Long) {
        if (blur === small) return
        fade?.cancel()
        old = small; small = blur
        before.shader = now.shader
        now.shader = BitmapShader(blur, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        aim()
        if (old == null || ms <= 0) { mix = 1f; old = null; invalidateSelf(); return }
        fade = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; interpolator = Motion.standard
            addUpdateListener { mix = it.animatedValue as Float; if (mix >= 1f) { old = null; before.shader = null }; invalidateSelf() }
            start()
        }
    }

    private fun aim() {
        if (stageW <= 0f) return
        for ((p, b) in listOf(now to small, before to old)) {
            if (b == null) continue
            place.setScale(stageW / b.width, stageH / b.height)
            place.postTranslate(-x, -y)
            p.shader?.setLocalMatrix(place)
        }
    }

    override fun onBoundsChange(b: Rect) {
        box.set(b)
        val i = edge.strokeWidth / 2
        line.set(b.left + i, b.top + i, b.right - i, b.bottom - i)
        edge.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.top + b.height() * 0.5f, 0x47FFFFFF, 0x1AFFFFFF, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        if (old != null) { before.alpha = 255; canvas.drawRoundRect(box, radius, radius, before) }
        if (small != null) { now.alpha = (mix * 255).toInt(); canvas.drawRoundRect(box, radius, radius, now) }
        canvas.drawRoundRect(box, radius, radius, film)
        canvas.drawRoundRect(line, radius, radius, edge)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
