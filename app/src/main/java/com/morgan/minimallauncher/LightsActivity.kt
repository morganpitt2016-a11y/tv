package com.morgan.minimallauncher

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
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
 * The Lights panel (Control Centre → Lights): TV mode / Colour / Off, a row of preset colours, a colour wheel you
 * steer with the remote (OK to grab it, then the arrows move round it), Strength and Brightness, the light box's own
 * effects, and a sleep timer - with a line saying what the lights are doing and why. Changes show straight away.
 */
class LightsActivity : Activity() {
    private var link: MagicHue.Link? = null
    private lateinit var status: TextView
    private lateinit var modeButtons: Map<String, TextView>
    private lateinit var wheel: Wheel
    private lateinit var strengthBar: Slider
    private lateinit var brightBar: Slider
    private lateinit var wheelHint: TextView
    private lateinit var effectButtons: Map<String, TextView>
    private lateinit var timerButtons: Map<Int, TextView>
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
            hue = LightsMode.hue(c); strength = LightsMode.strength(c)
            onPick = { h, s -> LightsMode.setColour(c, h, s); colourChanged() }
            onGrab = { showWheelHint() }
            setOnFocusChangeListener { _, _ -> showWheelHint() }
        }
        lower.addView(wheel, LinearLayout.LayoutParams(dp(c, 230f), dp(c, 230f)))
        val sliders = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        strengthBar = Slider(c, "Strength", LightsMode.strength(c)) { v -> LightsMode.setColour(c, LightsMode.hue(c), v); colourChanged() }
        brightBar = Slider(c, "Brightness", LightsMode.brightness(c), min = 5) { v -> LightsMode.setBrightness(c, v); colourChanged() }
        sliders.addView(strengthBar, LinearLayout.LayoutParams(dp(c, 460f), dp(c, 70f)))
        sliders.addView(brightBar, LinearLayout.LayoutParams(dp(c, 460f), dp(c, 70f)).apply { topMargin = dp(c, 12f) })
        wheelHint = GlassUi.text(c, "", 13f, R.font.inter_regular, 0x99FFFFFF.toInt())
        sliders.addView(wheelHint, LinearLayout.LayoutParams(dp(c, 460f), -2).apply { topMargin = dp(c, 14f) })
        lower.addView(sliders, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 40f) })
        col.addView(lower, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 12f) })

        // Effects - run by the light box itself
        col.addView(GlassUi.text(c, "Effects", 13f, R.font.inter_semibold, 0x99FFFFFF.toInt()), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 18f) })
        val effects = LinearLayout(c).apply { clipChildren = false }
        effectButtons = LightsMode.EFFECTS.associate { e ->
            e.key to button(e.name) { link?.hangUp(); link = null; LightsMode.playEffect(this, e.key); refresh(); GlassUi.toast(this, e.name) }
                .also { effects.addView(it, LinearLayout.LayoutParams(dp(c, 160f), dp(c, 42f)).apply { marginEnd = dp(c, 12f) }) }
        }
        col.addView(effects, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 8f) })

        // Sleep timer
        col.addView(GlassUi.text(c, "Sleep timer", 13f, R.font.inter_semibold, 0x99FFFFFF.toInt()), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 18f) })
        val timers = LinearLayout(c).apply { clipChildren = false }
        timerButtons = linkedMapOf(0 to "No timer", 30 to "30 min", 60 to "1 hour", 120 to "2 hours").mapValues { (m, label) ->
            button(label) {
                LightsMode.setTimer(this, m); Prefs.setInt(this, "lights_timer_pick", m); refresh()
                GlassUi.toast(this, if (m == 0) "Sleep timer off" else "Lights off in $label")
            }.also { timers.addView(it, LinearLayout.LayoutParams(dp(c, 160f), dp(c, 42f)).apply { marginEnd = dp(c, 12f) }) }
        }
        col.addView(timers, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 8f); bottomMargin = dp(c, 12f) })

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

    /** While the wheel is grabbed, Back lets go of it rather than closing the panel. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && (wheel.grabbed || wheel.releasedByBack)) {
            if (event.action == KeyEvent.ACTION_DOWN && wheel.grabbed) { wheel.release(); wheel.releasedByBack = true }
            if (event.action == KeyEvent.ACTION_UP) wheel.releasedByBack = false
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showWheelHint() {
        wheelHint.text = when {
            wheel.grabbed -> "Steering the colour: the arrows move round the wheel (hold to go faster) - OK or Back when it's right"
            wheel.isFocused -> "Press OK to steer the colour wheel · ◀ ▶ turns it"
            else -> "◀ ▶ to change · Back when you're done"
        }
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
        if (!wheel.grabbed) { wheel.hue = LightsMode.hue(this); wheel.strength = LightsMode.strength(this); wheel.invalidate() }
        strengthBar.set(LightsMode.strength(this)); brightBar.set(LightsMode.brightness(this))
        val fx = if (m == LightsMode.EFFECT) LightsMode.effect(this) else null
        effectButtons.forEach { (k, b) -> b.isSelected = k == fx; b.setTextColor(if (k == fx) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()) }
        val off = LightsMode.offAt(this)
        val chosen = if (off == null) 0 else Prefs.int(this, "lights_timer_pick", 0)
        timerButtons.forEach { (k, b) -> val on = k == chosen; b.isSelected = on; b.setTextColor(if (on) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()) }
        status.text = statusLine()
        showWheelHint()
    }

    private var reachable: Boolean? = null

    private fun statusLine(): String {
        if (MagicHue.ip(this) == null) return "No lights found - set them up in Settings › Magic Hue Lights"
        if (RoomLights.isDown(this)) return "Switched off for Cinema Mode / Night Mode - they come back when that ends"
        if (reachable == false) return "Can't reach the lights - if they're stuck on one colour, unplug the light box for 10 seconds"
        val now = when (LightsMode.mode(this)) {
            LightsMode.TV -> "TV mode: the lights follow the picture during films, and the wallpaper on the home screen"
            LightsMode.COLOUR -> "Colour: ${LightsMode.colourName(this)} at ${LightsMode.brightness(this)}% - films leave it as it is"
            LightsMode.EFFECT -> "Effect: ${LightsMode.effectName(this)} - the light box runs it by itself, even with the TV off"
            else -> "Off - films leave them off"
        }
        val off = LightsMode.offAt(this) ?: return now
        return now + " · off at " + android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(off))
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

    /**
     * The colour wheel: every colour round the edge, fading to white in the middle. Focused, ◀ ▶ turn it; press OK to
     * grab it and the arrows move the marker anywhere on it (held, it speeds up) - OK or Back lets go.
     */
    private class Wheel(c: Context) : View(c) {
        var hue = 0
        var strength = 60
        var onPick: (Int, Int) -> Unit = { _, _ -> }
        var onGrab: (Boolean) -> Unit = {}
        var grabbed = false
            private set
        /** Back was used to let go: its key-up mustn't also close the panel. */
        var releasedByBack = false
        private var disc: Bitmap? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        init { isFocusable = true; contentDescription = "Colour wheel" }

        private fun radius() = min(width, height) / 2f - dp(context, 20f)

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val r = radius().toInt().coerceAtLeast(1)
            // Drawn once: hue round the circle, strength out from the white centre.
            val size = r * 2
            val px = IntArray(size * size)
            val hsv = floatArrayOf(0f, 0f, 1f)
            for (y in 0 until size) for (x in 0 until size) {
                val dx = x - r + 0.5f; val dy = y - r + 0.5f
                val d = kotlin.math.sqrt(dx * dx + dy * dy) / r
                if (d > 1f) continue
                hsv[0] = ((Math.toDegrees(kotlin.math.atan2(dy, dx).toDouble()) + 360) % 360).toFloat(); hsv[1] = d
                px[y * size + x] = Color.HSVToColor(hsv)
            }
            disc = Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f; val cy = height / 2f; val r = radius()
            disc?.let { canvas.drawBitmap(it, cx - r, cy - r, paint) }
            edge.strokeWidth = dp(context, if (grabbed) 4f else 2f).toFloat()
            edge.color = if (grabbed) Color.WHITE else if (isFocused) 0xCCFFFFFF.toInt() else 0x44FFFFFF
            canvas.drawCircle(cx, cy, r + dp(context, 3f), edge)
            val a = Math.toRadians(hue.toDouble()); val d = r * strength / 100f
            val dx = cx + d * cos(a).toFloat(); val dy = cy + d * sin(a).toFloat()
            dot.color = 0x99000000.toInt()
            canvas.drawCircle(dx, dy, dp(context, if (isFocused) 15f else 11f).toFloat(), dot)
            dot.color = Color.WHITE
            canvas.drawCircle(dx, dy, dp(context, if (isFocused) 13f else 10f).toFloat(), dot)
            dot.color = Color.HSVToColor(floatArrayOf(hue.toFloat(), strength / 100f, 1f))
            canvas.drawCircle(dx, dy, dp(context, if (isFocused) 9f else 7f).toFloat(), dot)
        }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            if (!gainFocus && grabbed) release()
            invalidate()
        }

        fun release() { grabbed = false; invalidate(); onGrab(false) }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (event.repeatCount == 0) { grabbed = !grabbed; invalidate(); onGrab(grabbed) }
                return true
            }
            if (!grabbed) {
                // Not grabbed: ◀ ▶ still turn it; ▲ ▼ move on to the next thing.
                val step = if (event.repeatCount > 4) 15 else 5
                val d = when (keyCode) { KeyEvent.KEYCODE_DPAD_LEFT -> -step; KeyEvent.KEYCODE_DPAD_RIGHT -> step; else -> return super.onKeyDown(keyCode, event) }
                hue = ((hue + d) % 360 + 360) % 360
                invalidate(); onPick(hue, strength)
                return true
            }
            // Grabbed: the arrows move the marker like a pointer - faster the longer they're held.
            val step = when { event.repeatCount > 12 -> 0.09f; event.repeatCount > 4 -> 0.05f; else -> 0.025f }
            val a = Math.toRadians(hue.toDouble()); val s = strength / 100f
            var x = s * cos(a).toFloat(); var y = s * sin(a).toFloat()
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> x -= step
                KeyEvent.KEYCODE_DPAD_RIGHT -> x += step
                KeyEvent.KEYCODE_DPAD_UP -> y -= step
                KeyEvent.KEYCODE_DPAD_DOWN -> y += step
                else -> return super.onKeyDown(keyCode, event)
            }
            val len = kotlin.math.sqrt(x * x + y * y)
            if (len > 1f) { x /= len; y /= len }
            val newS = (kotlin.math.min(len, 1f) * 100).toInt()
            // Right in the middle the direction means nothing: keep the hue, just go white.
            if (newS > 2) hue = ((Math.toDegrees(kotlin.math.atan2(y, x).toDouble()) + 360) % 360).toInt()
            strength = newS
            invalidate(); onPick(hue, strength)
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
