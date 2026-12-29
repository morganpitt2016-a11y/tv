package com.morgan.minimallauncher

import android.app.Activity
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.morgan.minimallauncher.GlassUi.dp
import kotlin.math.abs

/**
 * Equalizer: six bands (sub, bass, low-mid, mid, treble, air) you set by ear, with presets and a live visualiser
 * that reacts to whatever's playing. Works on everything the TV decodes (Virtual Surround / Decode / Projector) -
 * including over Bluetooth to a soundbar, because the sound is shaped here before it's sent. Not in Auto passthrough.
 */
class EqActivity : Activity() {
    private val labels = listOf("Deep", "Bass", "Warmth", "Middle", "Voices", "Sparkle")
    private val gains = IntArray(6)
    private lateinit var bars: List<Band>
    private lateinit var viz: Viz

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        val s = SoundProfile.get(c)
        s.eqBands.copyInto(gains)

        val root = FrameLayout(c).apply { setBackgroundColor(0xFF000000.toInt()) }
        GlassUi.installBackdrop(root)
        viz = Viz(c)
        root.addView(viz, FrameLayout.LayoutParams(-1, -1))

        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        col.addView(GlassUi.text(c, "Equaliser", 30f, R.font.inter_semibold).apply { gravity = Gravity.CENTER })
        col.addView(GlassUi.text(c, "Left and right choose a slider, up and down move it", 15f, R.font.inter_medium, 0x99FFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 6f); bottomMargin = dp(c, 18f) })

        // Presets down the left, then the six bands.
        val rowWrap = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

        presets = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; background = GlassUi.panel(c, 22f); setPadding(dp(c, 10f), dp(c, 14f), dp(c, 10f), dp(c, 6f)); clipChildren = false; clipToPadding = false }
        for ((name, curve) in PRESETS) presets.addView(presetChip(name, curve), LinearLayout.LayoutParams(dp(c, 150f), -2).apply { bottomMargin = dp(c, 8f) })
        rowWrap.addView(presets, LinearLayout.LayoutParams(-2, -1).apply { marginEnd = dp(c, 22f) })

        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM; background = GlassUi.panel(c, 22f); setPadding(dp(c, 14f), dp(c, 12f), dp(c, 14f), dp(c, 4f)) }
        bars = (0 until 6).map { i ->
            Band(i).also { b ->
                row.addView(b, LinearLayout.LayoutParams(dp(c, 64f), dp(c, 300f)).apply { marginStart = dp(c, 8f); marginEnd = dp(c, 8f) })
            }
        }
        rowWrap.addView(row, LinearLayout.LayoutParams(-2, -2))
        col.addView(rowWrap, LinearLayout.LayoutParams(-2, -2))
        root.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        setContentView(root)
        UiSounds.attach(this)
        bars[0].requestFocus()
        showChosen()
    }

    private lateinit var presets: LinearLayout

    /** The preset the sliders match, if any, wears the soft patch. */
    private fun showChosen() = PRESETS.forEachIndexed { i, (_, curve) ->
        val on = curve.contentEquals(gains)
        presets.getChildAt(i).background = GlassUi.rowBackground(this, 14f, if (on) 0x2BFFFFFF else 0x00FFFFFF)
    }

    override fun onResume() { super.onResume(); SoundEvents.vizOn = true; viz.start() }
    override fun onPause() { super.onPause(); SoundEvents.vizOn = false; viz.stop() }

    private fun apply() {
        val cur = SoundProfile.get(this).copy(sub = gains[0], eq1 = gains[1], eq2 = gains[2], eq3 = gains[3], eq4 = gains[4], eq5 = gains[5])
        SoundProfile.saveEq(this, cur)
        VirtualSurround.settings = cur                 // playing audio updates straight away
        showChosen()
    }

    private fun presetChip(name: String, curve: IntArray): View {
        val c = this
        val t = GlassUi.text(c, name, 15f, R.font.inter_semibold).apply {
            gravity = Gravity.CENTER
            setTextColor(GlassUi.primaryText())
            setPadding(dp(c, 14f), dp(c, 12f), dp(c, 14f), dp(c, 12f))
            background = GlassUi.rowBackground(c, 14f)
            isFocusable = true; isClickable = true
            setOnClickListener {
                curve.copyInto(gains); apply(); bars.forEach { it.invalidate() }
            }
        }
        GlassUi.focusLift(t, 1.04f)
        return t
    }

    /** One vertical band slider. Up/Down change its gain; Left/Right fall through to move between bands/presets. */
    private inner class Band(val index: Int) : View(this@EqActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = GlassUi.font(this@EqActivity, R.font.inter_medium) }
        private val track = RectF()
        init { isFocusable = true; isFocusableInTouchMode = true }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            val step = when (keyCode) { KeyEvent.KEYCODE_DPAD_UP -> 1; KeyEvent.KEYCODE_DPAD_DOWN -> -1; else -> return super.onKeyDown(keyCode, event) }
            gains[index] = (gains[index] + step).coerceIn(-10, 10)
            apply(); invalidate()
            return true
        }

        override fun onFocusChanged(gainFocus: Boolean, dir: Int, rect: android.graphics.Rect?) {
            super.onFocusChanged(gainFocus, dir, rect); invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val w = width.toFloat(); val h = height.toFloat()
            val cx = w / 2f
            val trackW = 8f * d
            val top = 24f * d; val bot = h - 34f * d
            val mid = (top + bot) / 2f
            val focused = isFocused
            // Track.
            p.color = 0x33FFFFFF; track.set(cx - trackW / 2, top, cx + trackW / 2, bot)
            canvas.drawRoundRect(track, trackW / 2, trackW / 2, p)
            // Zero line.
            p.color = 0x55FFFFFF; canvas.drawRect(cx - 14 * d, mid - 1 * d, cx + 14 * d, mid + 1 * d, p)
            // Fill from centre to the knob.
            val frac = gains[index] / 10f
            val knobY = mid - frac * (mid - top)
            p.color = if (focused) 0xFFFFFFFF.toInt() else 0xA6FFFFFF.toInt()
            canvas.drawRoundRect(cx - trackW / 2, minOf(knobY, mid), cx + trackW / 2, maxOf(knobY, mid), trackW / 2, trackW / 2, p)
            // Knob.
            p.color = if (focused) 0xFFFFFFFF.toInt() else 0xCCFFFFFF.toInt()
            canvas.drawCircle(cx, knobY, (if (focused) 11f else 8f) * d, p)
            // dB + label.
            p.color = 0xFFFFFFFF.toInt(); p.textAlign = Paint.Align.CENTER; p.textSize = 13f * d
            val g = gains[index]
            canvas.drawText((if (g > 0) "+$g" else "$g"), cx, top - 8 * d, p)
            p.color = if (focused) 0xFFFFFFFF.toInt() else 0x99FFFFFF.toInt(); p.textSize = 13f * d
            canvas.drawText(labels[index], cx, h - 12 * d, p)
        }
    }

    /** Soft bars along the bottom that follow whatever is playing. */
    private inner class Viz(ctx: Activity) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var running = false
        private val tick = object : Runnable {
            override fun run() { if (!running) return; invalidate(); postOnAnimation(this) }
        }
        fun start() { if (!running) { running = true; postOnAnimation(tick) } }
        fun stop() { running = false }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            // Spectrum strip along the very bottom: four bands, mirrored, soft.
            val levels = floatArrayOf(SoundEvents.vBass, SoundEvents.vLow, SoundEvents.vMid, SoundEvents.vHigh)
            if (levels.all { it < 0.03f }) return              // nothing playing: no row of stubs along the bottom
            val n = 28
            val bw = w / n
            for (i in 0 until n) {
                val t = abs(i - (n - 1) / 2f) / ((n - 1) / 2f)       // 0 centre .. 1 edges
                val band = levels[(t * 3f).toInt().coerceIn(0, 3)]
                val bh = h * 0.03f + band * h * 0.33f * (1f - 0.4f * t)
                val x = i * bw
                p.shader = LinearGradient(0f, h - bh, 0f, h, 0x40FFFFFF, 0x08FFFFFF, Shader.TileMode.CLAMP)
                canvas.drawRoundRect(x + bw * 0.18f, h - bh, x + bw * 0.82f, h, bw * 0.3f, bw * 0.3f, p)
            }
            p.shader = null
        }
    }

    companion object {
        // dB curves: sub, 120, 300, 1k, 4k, 12k.
        private val PRESETS = listOf(
            "Flat" to intArrayOf(0, 0, 0, 0, 0, 0),
            "Movie" to intArrayOf(4, 2, -1, 0, 2, 3),
            "Music" to intArrayOf(2, 3, 0, -1, 2, 2),
            "Voice" to intArrayOf(-2, -1, 1, 4, 2, 0),
            "More Bass" to intArrayOf(7, 5, 1, 0, 0, 1),
        )
    }
}
