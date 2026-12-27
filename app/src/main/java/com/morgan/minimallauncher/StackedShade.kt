package com.morgan.minimallauncher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable

/**
 * Several soft full-screen shades (left, bottom, top) flattened into one small picture that is stretched over the
 * screen. Drawn separately, the TV had to blend each one over the whole screen for every frame; this looks the same
 * and costs one pass.
 */
class StackedShade(private val layers: List<Pair<Drawable, (Rect) -> Rect>>) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var flat: Bitmap? = null

    override fun onBoundsChange(b: Rect) {
        flat = null
        if (b.isEmpty) return
        val w = (b.width() / SHRINK).coerceAtLeast(1); val h = (b.height() / SHRINK).coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.scale(w / b.width().toFloat(), h / b.height().toFloat())
        val whole = Rect(0, 0, b.width(), b.height())
        for ((d, place) in layers) { d.bounds = place(whole); d.draw(canvas) }
        flat = out
    }

    override fun draw(canvas: Canvas) { flat?.let { canvas.drawBitmap(it, null, bounds, paint) } }
    override fun setAlpha(a: Int) { paint.alpha = a; invalidateSelf() }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf; invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object { const val SHRINK = 4 }
}
