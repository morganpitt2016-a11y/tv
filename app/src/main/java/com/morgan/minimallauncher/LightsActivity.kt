package com.morgan.minimallauncher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.morgan.minimallauncher.GlassUi.dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The Lights panel (Control Centre → Lights): TV mode / Colour / Off, a row of preset colours, a colour wheel
 * (◀ ▶ turns it), Strength and Brightness (◀ ▶), and a line saying what the lights are doing and why.
 * Changes show on the lights straight away.
 */
class LightsActivity : Activity() {
    private var link: MagicHue.Link? = null
    private lateinit var status: TextView
    private lateinit var modeButtons: Map<String, TextView>
    private lateinit var wheel: Wheel
    private lateinit var strengthBar: Slider
    private lateinit var brightBar: Slider
    private val bg = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        val root = FrameLayout(c).apply { setBackgroundColor(0xFF000000.toInt()) }
        GlassUi.installBackdrop(root)
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(c, 48f), dp(c, 26f), dp(c, 48f), dp(c, 18f)) }

        col.addView(GlassUi.text(c, "Lights", 26f, R.font.inter_semibold))
        status = GlassUi.text(c, "", 13f, R.font.inter_medium, 0xB3FFFFFF.toInt())
        col.addView(status, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 6f) })

        // Mode
        val modes = LinearLayout(c)
        modeButtons = linkedMapOf(LightsMode.TV to "TV mode", LightsMode.COLOUR to "Colour", LightsMode.OFF to "Off").mapValues { (m, label) ->
            button(label) { choose(m) }.also { modes.addView(it, LinearLayout.LayoutParams(dp(c, 160f), dp(c, 42f)).apply { marginEnd = dp(c, 12f) }) }
        }
        col.addView(modes, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 14f) })

        // Presets
        col.addView(GlassUi.text(c, "Colours", 13f, R.font.inter_semibold, 0x99FFFFFF.toInt()), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 14f) })
        val presets = LinearLayout(c)
        for (p in LightsMode.PRESETS) {
            presets.addView(swatch(p), LinearLayout.LayoutParams(dp(c, 48f), dp(c, 48f)).apply { marginEnd = dp(c, 16f) })
        }
        col.addView(presets, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 8f); bottomMargin = dp(c, 4f) }.also { presets.setPadding(dp(c, 6f), dp(c, 6f), dp(c, 6f), dp(c, 6f)); presets.clipToPadding = false; presets.clipChildren = false })

        // Wheel + sliders
        val lower = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        wheel = Wheel(c).apply {
            hue = LightsMode.hue(c)
            onTurn = { h -> LightsMode.setColour(c, h, LightsMode.strength(c)); colourChanged() }
        }
        lower.addView(wheel, LinearLayout.LayoutParams(dp(c, 200f), dp(c, 200f)))
        val sliders = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        strengthBar = Slider(c, "Strength", LightsMode.strength(c)) { v -> LightsMode.setColour(c, LightsMode.hue(c), v); colourChanged() }
        brightBar = Slider(c, "Brightness", LightsMode.brightness(c), min = 5) { v -> LightsMode.setBrightness(c, v); colourChanged() }
        sliders.addView(strengthBar, LinearLayout.LayoutParams(dp(c, 460f), dp(c, 70f)))
        sliders.addView(brightBar, LinearLayout.LayoutParams(dp(c, 460f), dp(c, 70f)).apply { topMargin = dp(c, 12f) })
        sliders.addView(GlassUi.text(c, "◀ ▶ to change · Back when you're done", 13f, R.font.inter_regular, 0x80FFFFFF.toInt()),
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 14f) })
        lower.addView(sliders, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 40f) })
        col.addView(lower, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 12f) })

        // Fits a TV screen (960 x 540); scrolls rather than cutting anything off if text is set larger.
        val scroll = android.widget.ScrollView(c).apply { isFillViewport = true; clipChildren = false }
        col.clipChildren = false; col.clipToPadding = false; lower.clipChildren = false; modes.clipChildren = false
        scroll.addView(col, FrameLayout.LayoutParams(-1, -2))
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        UiSounds.attach(this)
        refresh()
        modeButtons[LightsMode.mode(c)]?.requestFocus()
        checkReachable()
    }

    override fun onDestroy() {
        link?.hangUp(); link = null      // keep whatever the lights now show
        bg.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------- actions ----------

    private fun choose(m: String) {
        link?.hangUp(); link = null
        LightsMode.setMode(this, m)
        refresh()
    }

    /** A colour, strength or brightness changed: switch to Colour mode and show it now. */
    private fun colourChanged() {
        if (LightsMode.mode(this) != LightsMode.COLOUR) { Prefs.setString(this, "lights_mode", LightsMode.COLOUR); MagicHue.setSync(this, false) }
        if (!RoomLights.isDown(this)) {
            val ip = MagicHue.ip(this)
            if (ip != null) {
                val l = link ?: MagicHue.Link(ip).also { it.begin(); link = it }
                val rgb = LightsMode.rgb(this)
                l.colour(rgb[0], rgb[1], rgb[2])
            }
        }
        refresh()
    }

    private fun refresh() {
        val m = LightsMode.mode(this)
        modeButtons.forEach { (k, b) -> b.isSelected = k == m; b.setTextColor(if (k == m) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()) }
        wheel.hue = LightsMode.hue(this); wheel.strength = LightsMode.strength(this); wheel.invalidate()
        strengthBar.set(LightsMode.strength(this)); brightBar.set(LightsMode.brightness(this))
        status.text = statusLine()
    }

    private var reachable: Boolean? = null

    private fun statusLine(): String {
        if (MagicHue.ip(this) == null) return "No lights found - set them up in Settings › Magic Hue Lights"
        if (RoomLights.isDown(this)) return "Switched off for Cinema Mode / Night Mode - they come back when that ends"
        if (reachable == false) return "Can't reach the lights - if they're stuck on one colour, unplug the light box for 10 seconds"
        return when (LightsMode.mode(this)) {
            LightsMode.TV -> "TV mode: the lights follow the picture during films, and the wallpaper on the home screen"
            LightsMode.COLOUR -> "Colour: ${LightsMode.colourName(this)} at ${LightsMode.brightness(this)}% - films leave it as it is"
            else -> "Off - films leave them off"
        }
    }

    /** One quick connection test, so the status can say when the light box can't be reached. */
    private fun checkReachable() {
        val ip = MagicHue.ip(this) ?: return
        Thread {
            val ok = try { java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, 5577), 2000) }; true } catch (_: Exception) { false }
            bg.post { if (!isDestroyed) { reachable = ok; status.text = statusLine() } }
        }.start()
    }

    // ---------- pieces ----------

    private fun button(label: String, onClick: () -> Unit) = GlassUi.text(this, label, 17f, R.font.inter_semibold).apply {
        gravity = Gravity.CENTER
        isFocusable = true; isClickable = true
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_selected), GradientDrawable().apply { cornerRadius = dp(context, 26f).toFloat(); setColor(0xFFFFFFFF.toInt()) })
            addState(intArrayOf(), GlassUi.panel(context, 26f))
        }
        setOnClickListener { onClick() }
        setOnFocusChangeListener { v, f -> v.animate().scaleX(if (f) 1.06f else 1f).scaleY(if (f) 1.06f else 1f).setDuration(120).start() }
    }

    private fun swatch(p: LightsMode.Preset): View = View(this).apply {
        val shown = Color.HSVToColor(floatArrayOf(p.hue.toFloat(), p.strength / 100f, 1f))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(shown); setStroke(dp(context, 2f), 0x55FFFFFF) }
        isFocusable = true; isClickable = true
        contentDescription = p.name
        setOnClickListener { LightsMode.setColour(context, p.hue, p.strength); colourChanged(); GlassUi.toast(this@LightsActivity, p.name) }
        setOnFocusChangeListener { v, f ->
            (v.background as GradientDrawable).setStroke(dp(context, if (f) 4f else 2f), if (f) 0xFFFFFFFF.toInt() else 0x55FFFFFF)
            v.animate().scaleX(if (f) 1.18f else 1f).scaleY(if (f) 1.18f else 1f).setDuration(120).start()
        }
    }

    /** The colour wheel: a ring of every hue; ◀ ▶ moves round it (hold to keep going). */
    private class Wheel(c: Context) : View(c) {
        var hue = 0
        var strength = 60
        var onTurn: (Int) -> Unit = {}
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        private val centre = Paint(Paint.ANTI_ALIAS_FLAG)
        init { isFocusable = true; contentDescription = "Colour wheel" }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f; val cy = height / 2f
            ring.strokeWidth = dp(context, 22f).toFloat()
            val r = min(cx, cy) - dp(context, 20f)          // the marker (up to 17) and half the ring stay inside
            val cols = IntArray(13) { Color.HSVToColor(floatArrayOf((it * 30f) % 360f, 1f, 1f)) }
            ring.shader = SweepGradient(cx, cy, cols, null)
            canvas.drawCircle(cx, cy, r, ring)
            centre.color = Color.HSVToColor(floatArrayOf(hue.toFloat(), strength / 100f, 1f))
            canvas.drawCircle(cx, cy, r - dp(context, 24f), centre)
            val a = Math.toRadians(hue.toDouble())
            val dx = cx + r * cos(a).toFloat(); val dy = cy + r * sin(a).toFloat()
            dot.color = Color.WHITE
            canvas.drawCircle(dx, dy, dp(context, if (isFocused) 17f else 13f).toFloat(), dot)
            dot.color = Color.HSVToColor(floatArrayOf(hue.toFloat(), 1f, 1f))
            canvas.drawCircle(dx, dy, dp(context, if (isFocused) 12f else 9f).toFloat(), dot)
        }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect); invalidate()
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            val step = if (event.repeatCount > 4) 15 else 5
            val d = when (keyCode) { KeyEvent.KEYCODE_DPAD_LEFT -> -step; KeyEvent.KEYCODE_DPAD_RIGHT -> step; else -> return super.onKeyDown(keyCode, event) }
            hue = ((hue + d) % 360 + 360) % 360
            invalidate(); onTurn(hue)
            return true
        }
    }

    /** A labelled bar: ◀ ▶ changes it in steps of 5. */
    private class Slider(c: Context, private val label: String, start: Int, private val min: Int = 0, private val onChange: (Int) -> Unit) : LinearLayout(c) {
        private var value = start
        private val title = GlassUi.text(c, "", 16f, R.font.inter_semibold)
        private val fill = View(c).apply { background = GradientDrawable().apply { cornerRadius = dp(c, 6f).toFloat(); setColor(Color.WHITE) } }
        private val track = FrameLayout(c).apply {
            background = GradientDrawable().apply { cornerRadius = dp(c, 6f).toFloat(); setColor(0x33FFFFFF) }
            addView(fill, FrameLayout.LayoutParams(0, -1))
        }
        init {
            orientation = VERTICAL
            setPadding(dp(c, 18f), dp(c, 12f), dp(c, 18f), dp(c, 12f))
            background = GlassUi.panel(c, 18f)
            isFocusable = true
            addView(title)
            addView(track, LayoutParams(-1, dp(c, 12f)).apply { topMargin = dp(c, 12f) })
            setOnFocusChangeListener { v, f -> v.animate().scaleX(if (f) 1.03f else 1f).scaleY(if (f) 1.03f else 1f).setDuration(120).start() }
            set(start)
        }
        fun set(v: Int) {
            value = v.coerceIn(min, 100)
            title.text = "$label  ${value}%"
            post { fill.layoutParams = (fill.layoutParams as FrameLayout.LayoutParams).apply { width = (track.width * value / 100f).toInt() }; fill.requestLayout() }
        }
        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            val d = when (keyCode) { KeyEvent.KEYCODE_DPAD_LEFT -> -5; KeyEvent.KEYCODE_DPAD_RIGHT -> 5; else -> return super.onKeyDown(keyCode, event) }
            set(value + d); onChange(value)
            return true
        }
    }
}
