package com.morgan.minimallauncher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * Projector Mode: makes the launcher sit right on a projected image in a dark room, without losing the Liquid Glass
 * look. Rather than a flat grey dim (which kills the glass), it lays a soft vignette that darkens only the edges -
 * where a projector's brightness falls off anyway - and keeps the middle crisp and bright. Plus an optional
 * safe-area margin so nothing runs off the edge of the throw. All off unless Projector Mode is on, so a TV is untouched.
 * The projected video picture itself is firmware-controlled and not reachable by an app; this shapes our own UI only.
 */
object ProjectorUi {
    fun on(c: Context) = Prefs.bool(c, "projector_mode", false)
    /** Edge vignette strength 0..6 (0 = off). */
    fun vignette(c: Context) = if (on(c)) Prefs.int(c, "proj_vignette", 3) else 0
    /** Safe-area margin as a % of the screen, 0..6 (0 = off). */
    fun margin(c: Context) = if (on(c)) Prefs.int(c, "proj_margin", 0) else 0

    // Never over the video or the screensaver.
    private val SKIP = setOf("PlayerActivity", "AmbientActivity", "ExternalPlayActivity")

    fun apply(a: Activity) {
        if (a.javaClass.simpleName in SKIP) return
        val root = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        // Safe-area margin (overscan): keep everything inside the projected image.
        val m = margin(a)
        val dm = a.resources.displayMetrics
        val padX = dm.widthPixels * m / 100
        val padY = dm.heightPixels * m / 100
        if (root.paddingLeft != padX || root.paddingTop != padY) root.setPadding(padX, padY, padX, padY)
        // Edge vignette overlay.
        val existing = root.getTag(R.id.proj_overlay) as? Vignette
        val v = vignette(a)
        if (v <= 0) { existing?.let { root.removeView(it) }; root.setTag(R.id.proj_overlay, null); return }
        val overlay = existing ?: Vignette(a).also {
            it.isClickable = false; it.isFocusable = false
            root.addView(it, FrameLayout.LayoutParams(-1, -1))
            root.setTag(R.id.proj_overlay, it)
        }
        overlay.strength = v / 6f
        overlay.bringToFront()
        overlay.invalidate()
    }

    /** A soft dark ring around the edges; the centre stays fully clear so the glass reads as normal. */
    private class Vignette(ctx: Context) : View(ctx) {
        var strength = 0.5f
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0 || h <= 0) return
            val edgeAlpha = (strength * 150f).toInt().coerceIn(0, 190)
            // Clear from ~45% out to a dark edge; nothing dims the central image.
            p.shader = RadialGradient(
                w / 2f, h / 2f, maxOf(w, h) * 0.72f,
                intArrayOf(0x00000000, 0x00000000, (edgeAlpha shl 24)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, p)
        }
    }
}
