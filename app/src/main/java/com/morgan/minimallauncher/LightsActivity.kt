package com.morgan.minimallauncher

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.morgan.minimallauncher.GlassUi.dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The Lights page (Control Centre → Lights). Left: the TV on a dark wall, glowing the way the lights are set. Right:
 * TV Mode / Colour / Off, the colours (the first opens the colour wheel, where the TV was), Brightness and Strength, and
 * a sleep timer. A line under the title says what the lights are doing and why. Changes show straight away.
 */
class LightsActivity : Activity() {
    private var link: PhilipsLights.Link? = null
    private lateinit var room: RoomView
    private lateinit var controls: LinearLayout
    private lateinit var status: TextView
    private lateinit var modeButtons: Map<String, TextView>
    private lateinit var colourName: TextView
    private lateinit var custom: Swatch
    private lateinit var swatches: List<Swatch>
    private lateinit var wheel: Wheel
    private lateinit var wheelHint: TextView
    private lateinit var strengthBar: Slider
    private lateinit var brightBar: Slider
    private lateinit var timerNote: TextView
    private lateinit var timerButtons: Map<Int, TextView>
    private val bg = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        val root = FrameLayout(c).apply { clipChildren = false }
        room = RoomView(c)
        root.addView(room, FrameLayout.LayoutParams(-1, -1))

        // Left: what the lights are doing
        val words = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        words.addView(GlassUi.text(c, "Lights", 28f, R.font.inter_semibold))
        status = GlassUi.text(c, "", 13f, R.font.inter_medium, 0xB3FFFFFF.toInt()).apply { maxLines = 3 }
        words.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 6f) })
        root.addView(words, FrameLayout.LayoutParams(dp(c, 312f), -2).apply { leftMargin = dp(c, 48f); topMargin = dp(c, 40f) })

        // The colour wheel, in the TV's place while it's open
        wheel = Wheel(c).apply {
            visibility = View.INVISIBLE
            onPick = { h, s -> LightsMode.setColour(c, h, s); colourChanged() }
            onDone = { colourChanged(); closeWheel() }
        }
        val across = dp(c, RoomView.CX * 2)
        root.addView(wheel, FrameLayout.LayoutParams(dp(c, 236f), dp(c, 236f)).apply { leftMargin = dp(c, RoomView.CX - 118f); topMargin = dp(c, RoomView.CY - 118f) })
        wheelHint = GlassUi.text(c, "The arrows move round the wheel\nPress OK when it’s right", 13f, R.font.inter_medium, 0xB3FFFFFF.toInt()).apply {
            gravity = Gravity.CENTER; alpha = 0f
        }
        root.addView(wheelHint, FrameLayout.LayoutParams(across, -2).apply { topMargin = dp(c, RoomView.CY + 124f) })

        // Right: the controls
        controls = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(c, 20f), dp(c, 24f), dp(c, 20f), dp(c, 24f)); clipChildren = false; clipToPadding = false
        }
        val (modes, modeViews) = segments(listOf(LightsMode.TV to "TV Mode", LightsMode.COLOUR to "Colour", LightsMode.OFF to "Off")) { choose(it) }
        modeButtons = modeViews
        controls.addView(modes, LinearLayout.LayoutParams(-1, dp(c, 42f)))

        colourName = note()
        controls.addView(heading("Colour", colourName), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 24f) })
        custom = Swatch(c, null).apply { contentDescription = "Colour wheel"; setOnClickListener { openWheel() } }
        swatches = listOf(custom) + LightsMode.PRESETS.map { p ->
            Swatch(c, p).apply { contentDescription = p.name; setOnClickListener { LightsMode.setColour(c, p.hue, p.strength); colourChanged() } }
        }
        val row = LinearLayout(c).apply { clipChildren = false }
        for (s in swatches) {
            s.onFocus = { sayColour() }
            row.addView(s, LinearLayout.LayoutParams(0, -1, 1f))
        }
        stopAtEnds(row)
        // The first and last circles line up with the edges of what's above and below.
        controls.addView(row, LinearLayout.LayoutParams(-1, dp(c, 46f)).apply { topMargin = dp(c, 6f); marginStart = -dp(c, 6f); marginEnd = -dp(c, 6f) })

        brightBar = Slider(c, "Brightness", LightsMode.brightness(c), min = 5) { v -> LightsMode.setBrightness(c, v); colourChanged() }
        strengthBar = Slider(c, "Strength", LightsMode.strength(c)) { v -> LightsMode.setColour(c, LightsMode.hue(c), v); colourChanged() }
        val bars = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; background = GlassUi.panel(c, 14f); clipChildren = false }
        bars.addView(brightBar, LinearLayout.LayoutParams(-1, dp(c, 46f)))
        bars.addView(View(c).apply { setBackgroundColor(0x1FFFFFFF) }, LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(c, 16f); marginEnd = dp(c, 16f) })
        bars.addView(strengthBar, LinearLayout.LayoutParams(-1, dp(c, 46f)))
        controls.addView(bars, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 16f) })

        timerNote = note()
        controls.addView(heading("Sleep Timer", timerNote), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 24f) })
        val names = linkedMapOf(0 to "Off", 30 to "30 min", 60 to "1 hour", 120 to "2 hours")
        val (timers, timerViews) = segments(names.toList()) { m ->
            LightsMode.setTimer(this, m); Prefs.setInt(this, "lights_timer_pick", m); refresh()
        }
        timerButtons = timerViews
        timerViews.forEach { (m, b) -> b.contentDescription = if (m == 0) "Sleep timer off" else "Sleep timer ${names[m]}" }
        controls.addView(timers, LinearLayout.LayoutParams(-1, dp(c, 42f)).apply { topMargin = dp(c, 10f) })

        // Fits the screen; scrolls rather than cutting anything off if text is set larger.
        val scroll = android.widget.ScrollView(c).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; isFocusable = false }
        scroll.addView(controls, FrameLayout.LayoutParams(-1, -2))
        root.addView(scroll, FrameLayout.LayoutParams(dp(c, 480f), -1, Gravity.END).apply { marginEnd = dp(c, 28f) })
        setContentView(root)
        UiSounds.attach(this)
        refresh()
        (modeButtons[LightsMode.mode(c)] ?: modeButtons.getValue(LightsMode.TV)).requestFocus()
        checkReachable()
        Bg.run { val p = wallpaper(); bg.post { if (!isDestroyed && p != null) { room.show(p); refresh() } } }
    }

    private var shown: List<Any?> = emptyList()
    /** The sleep timer, Night Mode or someone's phone can change the lights while this page is open. */
    private val watchOver = object : Runnable {
        override fun run() {
            val c = this@LightsActivity
            val now = listOf(LightsMode.mode(c), LightsMode.hue(c), LightsMode.strength(c), LightsMode.brightness(c), LightsMode.offAt(c), RoomLights.isDown(c))
            if (now != shown && !wheel.open) { val first = shown.isEmpty(); shown = now; if (!first) refresh() }
            bg.postDelayed(this, 3_000)
        }
    }
    override fun onStart() { super.onStart(); bg.removeCallbacks(watchOver); bg.post(watchOver) }
    override fun onStop() { super.onStop(); bg.removeCallbacks(watchOver) }

    override fun onDestroy() {
        link?.hangUp(); link = null      // keep whatever the lights now show
        bg.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** While the wheel is open, Back puts it away rather than closing the page. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (VoiceActivity.isVoiceKey(event)) return VoiceActivity.key(this, event)
        if (event.keyCode == KeyEvent.KEYCODE_BACK && (wheel.open || wheel.closedByBack)) {
            if (event.action == KeyEvent.ACTION_DOWN && wheel.open) { wheel.closedByBack = true; closeWheel() }
            if (event.action == KeyEvent.ACTION_UP) wheel.closedByBack = false
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------- the wheel ----------

    private fun openWheel() {
        wheel.hue = LightsMode.hue(this); wheel.strength = LightsMode.strength(this)
        wheel.open = true
        wheel.visibility = View.VISIBLE; wheel.alpha = 0f; wheel.scaleX = 0.92f; wheel.scaleY = 0.92f
        wheel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.PANEL).setInterpolator(Motion.standard).start()
        wheelHint.animate().alpha(1f).setDuration(Motion.PANEL).start()
        controls.animate().alpha(0.3f).setDuration(Motion.PANEL).start()
        room.hideTv(true)
        wheel.requestFocus()
        controls.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    }

    private fun closeWheel() {
        if (!wheel.open) return
        wheel.open = false
        controls.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        custom.requestFocus()
        wheel.animate().alpha(0f).setDuration(Motion.FADE).withEndAction { if (!wheel.open) wheel.visibility = View.INVISIBLE }.start()
        wheelHint.animate().alpha(0f).setDuration(Motion.FADE).start()
        controls.animate().alpha(1f).setDuration(Motion.FADE).start()
        room.hideTv(false)
        refresh()
    }

    // ---------- actions ----------

    private fun choose(m: String) {
        link?.hangUp(); link = null
        LightsMode.setMode(this, m)
        refresh()
    }

    /** A colour, strength or brightness changed: switch to Colour mode and show it now. */
    private fun colourChanged() {
        if (LightsMode.mode(this) != LightsMode.COLOUR) { Prefs.setString(this, "lights_mode", LightsMode.COLOUR); PhilipsLights.setSync(this, false) }
        PhilipsLights.handsOff = true
        RoomLights.wake(this)
        PhilipsLights.room(this)?.let { lights ->
            val l = link ?: PhilipsLights.Link(lights).also { it.begin(); link = it }
            val rgb = LightsMode.rgb(this)
            l.colour(rgb[0], rgb[1], rgb[2])
        }
        refresh()
    }

    private fun refresh() {
        val m = LightsMode.mode(this)
        val hue = LightsMode.hue(this); val strength = LightsMode.strength(this)
        modeButtons.forEach { (k, b) -> b.isSelected = k == m }
        val preset = LightsMode.PRESETS.firstOrNull { it.hue == hue && it.strength == strength }
        for (s in swatches) s.chosen(m == LightsMode.COLOUR && s.preset == preset, soft(hue, strength))
        strengthBar.set(strength); brightBar.set(LightsMode.brightness(this))
        val off = LightsMode.offAt(this)
        val picked = if (off == null) 0 else Prefs.int(this, "lights_timer_pick", 0)
        timerButtons.forEach { (k, b) -> b.isSelected = k == picked }
        timerNote.text = off?.let { "Lights off at " + android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(it)) }.orEmpty()
        status.text = statusLine()
        sayColour()
        val dark = PhilipsLights.room(this) == null || RoomLights.isDown(this) || reachable == false
        when {
            dark || m == LightsMode.OFF -> room.glow(0, 0, 0f)
            m == LightsMode.COLOUR -> soft(hue, strength).let { room.glow(it, it, 0.35f + 0.65f * LightsMode.brightness(this) / 100f) }
            m == LightsMode.TV -> room.glowLikePicture()
            else -> soft(30, 45).let { room.glow(it, it, 0.5f) }
        }
    }

    /** The circle you're on, or else the colour that's showing. */
    private fun sayColour() {
        val on = swatches.firstOrNull { it.isFocused }
        colourName.text = when {
            on != null -> on.preset?.name ?: "Colour Wheel"
            LightsMode.mode(this) == LightsMode.COLOUR -> LightsMode.colourName(this)
            else -> ""
        }
    }

    private var reachable: Boolean? = null

    private fun statusLine(): String {
        if (PhilipsLights.room(this) == null) return "No lights found. Set them up in Settings, Philips Lights."
        if (RoomLights.isDown(this)) return "Off for Night Mode. Choose TV Mode or a colour to bring them back now."
        if (reachable == false) return "Can’t reach the lights. Check they’re switched on at the wall."
        return when (LightsMode.mode(this)) {
            LightsMode.TV -> "Following your films, and the wallpaper on Home"
            LightsMode.COLOUR -> "Staying on ${LightsMode.colourName(this).let { if (it == "Custom") "your own colour" else it }}, even during films"
            LightsMode.ROOM -> "Set in My Room. Films leave them as they are."
            else -> "Off, even during films"
        }
    }

    /** One quick connection test, so the page can say when the lights can't be reached. */
    private fun checkReachable() {
        val lights = PhilipsLights.room(this) ?: return
        Thread {
            val ok = PhilipsLights.answering(lights)
            bg.post { if (!isDestroyed) { reachable = ok; refresh() } }
        }.start()
    }

    /** The wallpaper in use, sharp enough for the little TV. */
    private fun wallpaper(): Bitmap? = try {
        when (val p = WallpaperRotator.current) {
            is WallpaperLibrary.Photo.Bundled -> BitmapFactory.decodeResource(resources, p.res, BitmapFactory.Options().apply { inSampleSize = 2 })
            is WallpaperLibrary.Photo.Local -> WallpaperLibrary.decodeFile(p.file, 640)
            is WallpaperLibrary.Photo.Online -> WallpaperLibrary.hdFile(this, p).takeIf { it.exists() }?.let { WallpaperLibrary.decodeFile(it, 640) }
        }
    } catch (e: Exception) { null }

    // ---------- pieces ----------

    private fun note() = GlassUi.text(this, "", 13f, R.font.inter_medium, GlassUi.SECONDARY)

    private fun heading(words: String, note: TextView) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(context, 4f), 0, dp(context, 4f), 0)
        addView(GlassUi.text(context, words, 15f, R.font.inter_semibold), LinearLayout.LayoutParams(0, -2, 1f))
        addView(note)
    }

    /** One glass capsule with a choice in each part: a soft patch on the one in use, white on the one you're on. */
    private fun <T> segments(items: List<Pair<T, String>>, pick: (T) -> Unit): Pair<LinearLayout, Map<T, TextView>> {
        val bar = LinearLayout(this).apply {
            background = GlassUi.panel(context, 21f); clipChildren = false; clipToPadding = false
            val p = dp(context, 3f); setPadding(p, p, p, p)
        }
        val views = LinkedHashMap<T, TextView>()
        for ((key, label) in items) {
            val b = GlassUi.text(this, label, 14.5f, R.font.inter_semibold).apply {
                gravity = Gravity.CENTER; isFocusable = true; isClickable = true
                setTextColor(GlassUi.primaryText())
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(context, 18f).toFloat(); setColor(0xF7FFFFFF.toInt()) })
                    addState(intArrayOf(android.R.attr.state_selected), GlassUi.chosen(context, 18f))
                }
                setOnClickListener { pick(key) }
            }
            GlassUi.focusLift(b, 1.05f)
            bar.addView(b, LinearLayout.LayoutParams(0, -1, 1f)); views[key] = b
        }
        stopAtEnds(bar)
        return bar to views
    }

    private fun stopAtEnds(row: ViewGroup) {
        for (i in 0 until row.childCount) row.getChildAt(i).let { if (it.id == View.NO_ID) it.id = View.generateViewId() }
        row.getChildAt(0).let { it.nextFocusLeftId = it.id }
        row.getChildAt(row.childCount - 1).let { it.nextFocusRightId = it.id }
    }

    companion object {
        /** A light's colour as it looks on a wall: gentler than the pure one the lamp is sent. */
        fun soft(hue: Int, strength: Int) = Color.HSVToColor(floatArrayOf(hue.toFloat(), strength / 100f * 0.78f, 0.96f))
    }

    /** The dark wall with the TV on it, and the light behind the TV. */
    private class RoomView(c: Context) : View(c) {
        private var pic: BitmapShader? = null
        private var picSize = 1f to 1f
        private var picLeft = 0xFFE8C9A0.toInt()
        private var picRight = 0xFFE8C9A0.toInt()
        private var left = 0; private var right = 0; private var level = 0f; private var tv = 1f
        private var toLeft = 0; private var toRight = 0; private var toLevel = 0f
        private var moving: ValueAnimator? = null
        private var fading: ValueAnimator? = null
        private val light = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val box = RectF()

        fun show(b: Bitmap) {
            pic = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); picSize = b.width.toFloat() to b.height.toFloat()
            picLeft = average(b, 0f); picRight = average(b, 0.6f)
            invalidate()
        }

        /** The usual colour of the 40% of the picture starting at [from], lifted to look like light. */
        private fun average(b: Bitmap, from: Float): Int {
            var r = 0L; var g = 0L; var bl = 0L; var n = 0
            for (y in 0 until 12) for (x in 0 until 12) {
                val p = b.getPixel(((from + 0.4f * x / 12) * b.width).toInt().coerceIn(0, b.width - 1), (y * b.height / 12).coerceIn(0, b.height - 1))
                r += Color.red(p); g += Color.green(p); bl += Color.blue(p); n++
            }
            val hsv = FloatArray(3)
            Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (bl / n).toInt(), hsv)
            hsv[1] = (hsv[1] * 1.25f).coerceAtMost(0.7f); hsv[2] = 0.92f
            return Color.HSVToColor(hsv)
        }

        fun glowLikePicture() = glow(picLeft, picRight, 0.75f)

        fun glow(l: Int, r: Int, to: Float) {
            // Fading out keeps its colour; fading in starts with the new one.
            val nl = if (to == 0f) toLeft else l; val nr = if (to == 0f) toRight else r
            if (nl == toLeft && nr == toRight && to == toLevel) return
            if (level == 0f) { left = nl; right = nr }
            val fl = left; val fr = right; val from = level
            toLeft = nl; toRight = nr; toLevel = to
            moving?.cancel()
            val mix = ArgbEvaluator()
            moving = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = Motion.PANEL
                addUpdateListener {
                    val t = it.animatedValue as Float
                    left = mix.evaluate(t, fl, nl) as Int; right = mix.evaluate(t, fr, nr) as Int; level = from + (to - from) * t
                    invalidate()
                }
                start()
            }
        }

        fun hideTv(on: Boolean) {
            fading?.cancel()
            fading = ValueAnimator.ofFloat(tv, if (on) 0f else 1f).apply {
                duration = Motion.PANEL
                addUpdateListener { tv = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDetachedFromWindow() { moving?.cancel(); fading?.cancel(); super.onDetachedFromWindow() }

        private fun pool(canvas: Canvas, x: Float, y: Float, r: Float, colour: Int, strength: Float) {
            fun at(a: Float) = (colour and 0xFFFFFF) or ((a * strength * 255).toInt().coerceIn(0, 255) shl 24)
            light.shader = RadialGradient(x, y, r, intArrayOf(at(0.8f), at(0.62f), at(0.36f), at(0.15f), at(0.04f), at(0f)),
                floatArrayOf(0f, 0.25f, 0.45f, 0.66f, 0.85f, 1f), Shader.TileMode.CLAMP)
            canvas.save(); canvas.scale(1f, 0.74f, x, y)
            canvas.drawCircle(x, y, r, light)
            canvas.restore()
        }

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            canvas.drawColor(0xFF08080A.toInt())
            val cx = CX * d; val cy = CY * d; val hw = 150f * d; val hh = hw * 9 / 16
            if (level > 0.004f) {
                pool(canvas, cx - hw * 0.55f, cy, 300f * d, left, level * 0.72f)
                pool(canvas, cx + hw * 0.55f, cy, 300f * d, right, level * 0.72f)
            }
            if (tv <= 0f) return
            val a = (tv * 255).toInt()
            box.set(cx - hw - 3 * d, cy - hh - 3 * d, cx + hw + 3 * d, cy + hh + 3 * d)
            paint.shader = null; paint.color = 0xFF050506.toInt(); paint.alpha = a
            canvas.drawRoundRect(box, 6 * d, 6 * d, paint)
            pic?.let {
                val s = maxOf(2 * hw / picSize.first, 2 * hh / picSize.second)
                it.setLocalMatrix(Matrix().apply { setScale(s, s); postTranslate(cx - picSize.first * s / 2, cy - picSize.second * s / 2) })
                box.set(cx - hw, cy - hh, cx + hw, cy + hh)
                paint.shader = it; paint.alpha = a
                canvas.drawRoundRect(box, 3.5f * d, 3.5f * d, paint)
            }
        }

        companion object { const val CX = 204f; const val CY = 292f }      // the middle of the TV, in dp
    }

    /** A colour to pick, like a small lit lamp. Without a [preset] it's the way into the colour wheel. */
    private class Swatch(c: Context, val preset: LightsMode.Preset?) : View(c) {
        var onFocus: () -> Unit = {}
        private var chosen = false
        private var own = 0
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        init { isFocusable = true; isClickable = true }

        fun chosen(on: Boolean, colour: Int) { if (on != chosen || colour != own) { chosen = on; own = colour; invalidate() } }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            Motion.spring(this, if (gainFocus) 1.22f else 1f)
            invalidate(); onFocus()
        }

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val cx = width / 2f; val cy = height / 2f; val r = 14f * d
            if (preset != null) {
                val base = LightsActivity.soft(preset.hue, preset.strength)
                val hsv = FloatArray(3); Color.colorToHSV(base, hsv)
                val top = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.72f, 1f)); val low = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], 0.84f))
                fill.shader = RadialGradient(cx - r * 0.3f, cy - r * 0.45f, r * 1.7f, top, low, Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, r, fill)
            } else {
                ring.shader = SweepGradient(cx, cy, IntArray(13) { Color.HSVToColor(floatArrayOf(it * 30f % 360, 0.62f, 0.95f)) }, null)
                ring.strokeWidth = 4.5f * d
                canvas.drawCircle(cx, cy, r - 2.25f * d, ring)
                ring.shader = null
                if (chosen) { fill.shader = null; fill.color = own; canvas.drawCircle(cx, cy, r - 7f * d, fill) }
            }
            if (isFocused || chosen) {
                ring.strokeWidth = (if (isFocused) 2.2f else 1.5f) * d
                ring.color = if (isFocused) Color.WHITE else 0xB3FFFFFF.toInt()
                canvas.drawCircle(cx, cy, r + 3.4f * d, ring)
            }
        }
    }

    /**
     * The colour wheel: every colour round the edge, fading to white in the middle. The arrows move the marker anywhere
     * on it (held, it speeds up); OK or Back when it's right.
     */
    private class Wheel(c: Context) : View(c) {
        var hue = 0
        var strength = 60
        var open = false
        var onPick: (Int, Int) -> Unit = { _, _ -> }
        var onDone: () -> Unit = {}
        /** Back was used to put it away: its key-up mustn't also close the page. */
        var closedByBack = false
        private var disc: Paint? = null
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        init { isFocusable = true; contentDescription = "Colour wheel, the arrows move it" }

        private fun radius() = min(width, height) / 2f - dp(context, 12f)

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            // Drawn once: hue round the circle, strength out from the white centre.
            val r = radius().coerceAtLeast(1f)
            val across = IntArray(25) { Color.HSVToColor(floatArrayOf(it * 15f % 360, 0.86f, 0.97f)) }
            disc = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                shader = android.graphics.ComposeShader(SweepGradient(w / 2f, h / 2f, across, null),
                    RadialGradient(w / 2f, h / 2f, r, 0xFFFFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP), android.graphics.PorterDuff.Mode.SRC_OVER)
            }
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f; val cy = height / 2f; val r = radius()
            disc?.let { canvas.drawCircle(cx, cy, r, it) }
            val a = Math.toRadians(hue.toDouble()); val d = r * strength / 100f
            val dx = cx + d * cos(a).toFloat(); val dy = cy + d * sin(a).toFloat()
            dot.color = 0x40000000
            canvas.drawCircle(dx, dy + dp(context, 1f), dp(context, 13f).toFloat(), dot)
            dot.color = Color.WHITE
            canvas.drawCircle(dx, dy, dp(context, 12f).toFloat(), dot)
            dot.color = LightsActivity.soft(hue, strength)
            canvas.drawCircle(dx, dy, dp(context, 9f).toFloat(), dot)
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            if (!open) return super.onKeyDown(keyCode, event)
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (event.repeatCount == 0) onDone()
                return true
            }
            // The arrows move the marker like a pointer - faster the longer they're held.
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

    /** A row with a name, a bar and a number: ◀ ▶ changes it in steps of 5. */
    private class Slider(c: Context, private val label: String, start: Int, private val min: Int = 0, private val onChange: (Int) -> Unit) : LinearLayout(c) {
        private var value = start
        private val number = GlassUi.rowText(c, "", 14f, R.font.inter_medium, GlassUi.secondaryText()).apply { gravity = Gravity.END }
        private val bar = Track(c)
        init {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(c, 16f), 0, dp(c, 16f), 0)
            background = GlassUi.rowBackground(c)
            isFocusable = true
            addView(GlassUi.rowText(c, label, 15f, R.font.inter_semibold, GlassUi.primaryText()), LayoutParams(dp(c, 104f), -2))
            addView(bar, LayoutParams(0, dp(c, 24f), 1f))
            addView(number, LayoutParams(dp(c, 58f), -2))
            GlassUi.focusLift(this, 1.02f)
            set(start)
        }
        fun set(v: Int) {
            value = v.coerceIn(min, 100)
            number.text = "$value%"; bar.value = value
            contentDescription = "$label $value%"
        }
        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            val d = when (keyCode) { KeyEvent.KEYCODE_DPAD_LEFT -> -5; KeyEvent.KEYCODE_DPAD_RIGHT -> 5; else -> return super.onKeyDown(keyCode, event) }
            set(value + d); onChange(value)
            return true
        }

        /** The bar itself, with a small arrow at each end while its row is highlighted. */
        private class Track(c: Context) : View(c) {
            var value = 0
                set(v) { if (v != field) { field = v; invalidate() } }
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            init { isDuplicateParentStateEnabled = true }
            override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
            override fun onDraw(canvas: Canvas) {
                val d = resources.displayMetrics.density
                val on = drawableState.contains(android.R.attr.state_focused)
                val ink = if (on) GlassUi.INK else GlassUi.WHITE
                val y = height / 2f; val x0 = 14 * d; val x1 = width - 14 * d
                p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = 5 * d
                p.color = (ink and 0xFFFFFF) or 0x2E000000
                canvas.drawLine(x0, y, x1, y, p)
                p.color = ink
                if (value > 0) canvas.drawLine(x0, y, x0 + (x1 - x0) * value / 100f, y, p)
                if (!on) return
                p.strokeWidth = 1.8f * d
                for ((x, w) in listOf(2.5f * d to 1, width - 2.5f * d to -1)) {
                    canvas.drawLine(x + w * 3.2f * d, y - 3.8f * d, x, y, p); canvas.drawLine(x, y, x + w * 3.2f * d, y + 3.8f * d, p)
                }
            }
        }
    }
}
