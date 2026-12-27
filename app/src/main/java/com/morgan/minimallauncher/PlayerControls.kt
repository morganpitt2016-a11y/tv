package com.morgan.minimallauncher

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.media3.common.Player
import androidx.recyclerview.widget.RecyclerView
import com.morgan.minimallauncher.GlassUi.dp
import java.util.Locale

// The player's controls for a film or an episode, along the bottom like Apple TV's: its name, round buttons, one slim
// line for where you are, and Info / Episodes / Actors / Continue Watching underneath.

/** "13 Hours (2016)": the year Dodgy Box puts on the end. */
internal val YEAR_TAG = Regex("\\s*[(\\[](19|20)\\d\\d[)\\]]\\s*$")

/** How far one press moves along the line; holding the button goes faster and faster. */
internal fun scrubStep(repeat: Int, durationMs: Long): Long = when {
    repeat < 5 -> 10_000L
    repeat < 20 -> (durationMs / 360).coerceIn(10_000L, 30_000L)
    else -> (durationMs / 150).coerceIn(10_000L, 60_000L)
}

/** 1:00:29, or 4:05 under an hour. */
internal fun playClock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** When it finishes, if you watch it through from here. */
internal fun endsAt(leftMs: Long, speed: Float, now: Long): String =
    "Ends at " + java.text.SimpleDateFormat("HH:mm", Locale.UK).format(java.util.Date(now + (leftMs / speed.coerceAtLeast(0.25f)).toLong()))

internal class PlayerControls(private val c: Activity, host: FrameLayout, private val film: Playing) {
    /** What it needs from the player. */
    interface Playing {
        fun now(): Player?
        /** Its name, and the line under it (which episode). */
        fun words(): Pair<String, String>
        fun tabs(): List<Pair<String, String>>
        /** Puts a tab's contents in [into]. */
        fun fill(tab: String, into: FrameLayout)
        fun scrubStart(pos: Long)
        fun scrubMove(pos: Long)
        fun scrubStop(pos: Long, cancelled: Boolean)
        /** They've come up (or gone); [lift]: how much of the bottom of the screen they take. */
        fun shown(on: Boolean, lift: Int)
    }

    /** One line of a button's little menu. [head]: just a heading. */
    class Row(val label: String, val value: String = "", val on: Boolean = false, val head: Boolean = false, val go: () -> Unit = {})

    var shown = false; private set
    val bar = SlimBar(c)
    private val handler = Handler(Looper.getMainLooper())
    private val name = GlassUi.text(c, "", 22f, R.font.inter_semibold).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; letterSpacing = -0.01f }
    private val line = GlassUi.text(c, "", 12.5f, R.font.inter_medium, 0xCCFFFFFF.toInt()).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val buttons = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
    private val head = LinearLayout(c).apply { gravity = Gravity.BOTTOM; clipChildren = false; clipToPadding = false }
    private val paused = ImageView(c).apply { setImageResource(R.drawable.ic_lucide_pause); visibility = View.GONE }
    private val at = GlassUi.text(c, "", 12.5f, R.font.inter_medium).apply { fontFeatureSettings = "tnum" }
    private val ends = GlassUi.text(c, "", 12.5f, R.font.inter_medium, 0xA6FFFFFF.toInt()).apply { fontFeatureSettings = "tnum" }
    private val left = GlassUi.text(c, "", 12.5f, R.font.inter_medium).apply { fontFeatureSettings = "tnum" }
    private val tabRow = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
    private val body = FrameLayout(c).apply { clipChildren = false; clipToPadding = false; visibility = View.INVISIBLE; alpha = 0f }
    private val shade = View(c).apply {
        background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xEB000000.toInt(), 0xD1000000.toInt(), 0x80000000.toInt(), 0))
    }
    private val column = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private val root = FrameLayout(c).apply { visibility = View.GONE; alpha = 0f; clipChildren = false; clipToPadding = false }
    private val tabs = LinkedHashMap<String, TextView>()
    private var tab = ""
    private var open = false
    private val drop = dp(c, PANEL + 6f)
    private var swallow = 0

    init {
        val side = dp(c, SIDE)
        fun soft(vararg v: TextView) { for (t in v) t.setShadowLayer(dp(c, 4f).toFloat(), 0f, dp(c, 0.5f).toFloat(), 0x99000000.toInt()) }
        soft(name, line, at, ends, left)
        val words = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; addView(name); addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 3f) }) }
        head.addView(words, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(c, 24f) })
        head.addView(buttons)
        val times = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        times.addView(paused, LinearLayout.LayoutParams(dp(c, 11f), dp(c, 11f)).apply { marginEnd = dp(c, 6f) })
        times.addView(at)
        times.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        times.addView(ends)
        times.addView(left, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 14f) })
        fun row(v: View, h: Int, top: Float) = column.addView(v, LinearLayout.LayoutParams(-1, h).apply { marginStart = side; marginEnd = side; topMargin = dp(c, top) })
        row(head, -2, 0f); row(bar, dp(c, 20f), 7f); row(times, dp(c, 16f), 0f); row(tabRow, dp(c, 31f), 9f)
        column.addView(body, LinearLayout.LayoutParams(-1, dp(c, PANEL)).apply { topMargin = dp(c, 6f) })
        root.addView(shade, FrameLayout.LayoutParams(-1, dp(c, 440f), Gravity.BOTTOM))
        root.addView(column, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(c, 14f) })
        host.addView(root, FrameLayout.LayoutParams(-1, -1))
        if (android.os.Build.VERSION.SDK_INT >= 26) bar.defaultFocusHighlightEnabled = false
    }

    /** A round button at the right, with a little menu of choices that opens above it. */
    fun button(icon: Int, label: String, rows: () -> List<Row>) {
        val v = ImageView(c).apply {
            setImageResource(icon); imageTintList = GlassUi.primaryText(); scaleType = ImageView.ScaleType.FIT_CENTER
            val p = dp(c, 9f); setPadding(p, p, p, p)
            background = GlassUi.rowBackground(c, 17f, 0x8C2A2B30.toInt())
            isFocusable = true; isClickable = true; contentDescription = label; tag = label
        }
        v.setOnClickListener { menu(v, rows) }
        GlassUi.focusLift(v, 1.08f)
        buttons.addView(v, LinearLayout.LayoutParams(dp(c, 34f), dp(c, 34f)).apply { if (buttons.childCount > 0) marginStart = dp(c, 13f) })
    }

    // ---------- Coming and going ----------

    /** Up they come. [button]: with the highlight on this button (otherwise on the line). [menu]: and its menu open. */
    fun show(button: String? = null, menu: Boolean = false) {
        val (n, l) = film.words()
        name.text = n; line.text = l; line.visibility = if (l.isBlank()) View.GONE else View.VISIBLE
        val want = film.tabs()
        if (want.map { it.first } != tabs.keys.toList()) makeTabs(want)
        if (!shown) {
            shown = true
            open = false; tab = tabs.keys.firstOrNull().orEmpty(); paint()
            body.removeAllViews(); body.visibility = View.INVISIBLE; body.alpha = 0f
            column.animate().cancel(); shade.animate().cancel()
            column.translationY = drop.toFloat(); shade.translationY = drop.toFloat()
            root.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            root.visibility = View.VISIBLE
            root.animate().cancel(); root.animate().alpha(1f).setDuration(200).start()
            film.shown(true, dp(c, 118f))
        }
        tick.run()
        val b = button?.let { buttons.findViewWithTag<View>(it) }
        // The first time it comes up it hasn't been laid out yet: the highlight waits for that.
        root.post { if (shown) { (b ?: bar).requestFocus(); if (menu && b != null) b.performClick() } }
        stay()
    }

    fun hide() {
        if (!shown) return
        commit()
        closeMenu(false)
        shown = false; open = false
        handler.removeCallbacks(bye); handler.removeCallbacks(tick)
        root.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        root.clearFocus()
        root.animate().cancel()
        root.animate().alpha(0f).setDuration(180).withEndAction { if (!shown) { root.visibility = View.GONE; body.removeAllViews() } }.start()
        film.shown(false, 0)
    }

    private val bye: Runnable = Runnable { if (bar.scrub >= 0) stay() else hide() }

    /** They go by themselves after a few seconds without a press (longer when there's something to read). */
    private fun stay() {
        handler.removeCallbacks(bye)
        handler.postDelayed(bye, when { menu != null || open -> 20_000L; film.now()?.playWhenReady == true -> 4_000L; else -> 7_000L })
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            val p = film.now()
            if (p != null) {
                val dur = p.duration.coerceAtLeast(0)
                bar.set(p.currentPosition, p.bufferedPosition, dur)
                val pos = if (bar.scrub >= 0) bar.scrub else p.currentPosition
                at.text = playClock(pos)
                left.text = if (dur > 0) "-" + playClock(dur - pos) else ""
                ends.text = if (dur > 0) endsAt(dur - pos, p.playbackParameters.speed, System.currentTimeMillis()) else ""
                paused.visibility = if (!p.playWhenReady && bar.scrub < 0) View.VISIBLE else View.GONE
            }
            if (shown) handler.postDelayed(this, 500)
        }
    }

    // ---------- Along the line ----------

    private val land = Runnable { commit() }

    private fun nudge(way: Int, repeat: Int) {
        val p = film.now() ?: return
        if (p.duration <= 0) return
        if (bar.scrub < 0) {
            bar.scrub = p.currentPosition
            head.animate().alpha(0f).setDuration(120).start()
            film.scrubStart(bar.scrub)
        }
        bar.scrub = (bar.scrub + way * scrubStep(repeat, p.duration)).coerceIn(0L, (p.duration - 1_000L).coerceAtLeast(0L))
        film.scrubMove(bar.scrub)
        tick.run()
        // Left alone for a moment: that's where you wanted to be.
        handler.removeCallbacks(land); handler.postDelayed(land, 1_100)
    }

    private fun commit(cancel: Boolean = false) {
        handler.removeCallbacks(land)
        val to = bar.scrub
        if (to < 0) return
        bar.scrub = -1L
        head.animate().alpha(1f).setDuration(160).start()
        film.scrubStop(to, cancel)
        if (!cancel) bar.set(to, to, bar.duration)
    }

    // ---------- The tabs ----------

    private fun makeTabs(list: List<Pair<String, String>>) {
        tabRow.removeAllViews(); tabs.clear()
        for ((id, label) in list) {
            val t = GlassUi.text(c, label, 14f, R.font.inter_semibold).apply {
                setTextColor(GlassUi.primaryText()); gravity = Gravity.CENTER; maxLines = 1
                setPadding(dp(c, 15f), 0, dp(c, 15f), 0)
                isFocusable = true; isClickable = true; contentDescription = label
                setOnClickListener { goTab(id); enter() }
            }
            tabs[id] = t
            tabRow.addView(t, LinearLayout.LayoutParams(-2, -1).apply { marginStart = if (tabRow.childCount == 0) -dp(c, 15f) else dp(c, 4f) })
        }
        paint()
    }

    private fun paint() { for ((id, t) in tabs) t.background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(c, 15.5f).toFloat(); setColor(0xF7FFFFFF.toInt()) })
        if (open && id == tab) addState(intArrayOf(), GlassUi.chosen(c, 15.5f))
    } }

    /** The highlight goes to this tab, and what's in it comes up underneath. */
    private fun goTab(id: String) {
        val t = tabs[id] ?: return
        val same = open && tab == id
        tab = id
        if (!open) {
            open = true
            body.visibility = View.VISIBLE
            body.animate().alpha(1f).setDuration(240).start()
            for (v in listOf(column, shade)) v.animate().translationY(0f).setDuration(280).setInterpolator(Motion.enter).start()
            film.shown(true, dp(c, 118f) + drop)
        }
        paint()
        t.requestFocus()
        if (!same) refill(id)
    }

    /** Shuts what's under the tabs again, back up on the line. */
    private fun shut() {
        if (!open) return
        open = false
        paint()
        body.animate().alpha(0f).setDuration(160).withEndAction { if (!open) { body.visibility = View.INVISIBLE; body.removeAllViews() } }.start()
        for (v in listOf(column, shade)) v.animate().translationY(drop.toFloat()).setDuration(240).setInterpolator(Motion.enter).start()
        film.shown(true, dp(c, 118f))
    }

    /** Draws a tab again (its list has arrived), if you're still on it. */
    fun refill(id: String) {
        if (!open || tab != id) return
        val inside = body.hasFocus()
        if (inside) tabs[id]?.requestFocus()
        body.removeAllViews()
        film.fill(id, body)
        if (inside) body.post { enter() }
    }

    /** Down from the tabs, to the first thing in there (or where a list was left). */
    private fun enter() {
        val list = list()
        if (list != null) { (list.getTag(R.id.blur_anim) as? Int)?.let { list.setTag(R.id.blur_anim, null); list.findViewHolderForAdapterPosition(it)?.itemView?.requestFocus()?.let { ok -> if (ok) return } }; firstTile(list)?.requestFocus() }
        else body.getFocusables(View.FOCUS_DOWN).firstOrNull { it !== body }?.requestFocus()
    }

    private fun list(): RecyclerView? = body.getChildAt(0) as? RecyclerView

    // ---------- The little menus ----------

    private var menu: ScrollView? = null
    private var menuFrom: View? = null

    private fun menu(from: View, rows: () -> List<Row>) {
        closeMenu(false)
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; val p = dp(c, 6f); setPadding(p, p, p, p) }
        val scroll = ScrollView(c).apply { background = GlassUi.sheet(c, 18f); isVerticalScrollBarEnabled = false; isFocusable = false; clipToOutline = true; addView(box) }
        menu = scroll; menuFrom = from
        val spot = IntArray(2); from.getLocationInWindow(spot)
        val room = spot[1] - dp(c, 34f)
        fun fill(focus: Int?) {
            val list = rows()
            box.removeAllViews()
            var chosen: View? = null; var first: View? = null
            val able = ArrayList<View>()
            for (r in list) {
                if (r.head) { box.addView(GlassUi.text(c, r.label, 11.5f, R.font.inter_semibold, 0x8CFFFFFF.toInt()).apply { setPadding(dp(c, 14f), dp(c, 9f), dp(c, 14f), dp(c, 5f)) }); continue }
                val v = LinearLayout(c).apply {
                    gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true
                    background = GlassUi.rowBackground(c, 12f); setPadding(dp(c, 14f), 0, dp(c, 12f), 0)
                    contentDescription = r.label + (if (r.value.isNotEmpty()) ", ${r.value}" else "") + if (r.on) ", on" else ""
                }
                v.addView(GlassUi.rowText(c, r.label, 13.5f, R.font.inter_medium, GlassUi.primaryText()), LinearLayout.LayoutParams(0, -2, 1f))
                if (r.value.isNotEmpty()) v.addView(GlassUi.rowText(c, r.value, 12f, R.font.inter_medium, GlassUi.secondaryText()), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 10f) })
                if (r.on) v.addView(ImageView(c).apply { setImageResource(R.drawable.ic_lucide_check); imageTintList = GlassUi.primaryText(); isDuplicateParentStateEnabled = true },
                    LinearLayout.LayoutParams(dp(c, 14f), dp(c, 14f)).apply { marginStart = dp(c, 10f) })
                val i = able.size
                v.setOnClickListener { r.go(); if (menu === scroll) fill(i) }
                able += v
                if (first == null) first = v
                if (r.on && chosen == null) chosen = v
                box.addView(v, LinearLayout.LayoutParams(-1, dp(c, 34f)))
            }
            box.measure(View.MeasureSpec.makeMeasureSpec(dp(c, MENU), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            scroll.layoutParams?.let { it.height = minOf(box.measuredHeight, room); scroll.requestLayout() }
            val to = focus?.let { able.getOrNull(it) ?: able.lastOrNull() } ?: chosen ?: first
            if (focus != null) to?.requestFocus() else scroll.post { to?.requestFocus() }
        }
        root.addView(scroll, FrameLayout.LayoutParams(dp(c, MENU), 1, Gravity.TOP or Gravity.START))
        fill(null)
        (scroll.layoutParams as FrameLayout.LayoutParams).apply {
            leftMargin = (spot[0] + from.width - width).coerceAtLeast(dp(c, SIDE)); topMargin = spot[1] - height - dp(c, 10f)
        }
        scroll.alpha = 0f; scroll.scaleX = 0.94f; scroll.scaleY = 0.94f
        scroll.pivotX = dp(c, MENU - 17f).toFloat(); scroll.pivotY = scroll.layoutParams.height.toFloat()
        scroll.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(Motion.enter).start()
        stay()
    }

    fun closeMenu(back: Boolean = true) {
        val m = menu ?: return
        menu = null
        if (back) menuFrom?.requestFocus()
        root.removeView(m)
    }

    // ---------- The remote ----------

    /** True if that press has been dealt with. */
    fun key(e: KeyEvent): Boolean {
        val k = e.keyCode
        if (e.action == KeyEvent.ACTION_UP) {
            if (k == swallow) { swallow = 0; return true }
            return k == KeyEvent.KEYCODE_BACK
        }
        if (e.action != KeyEvent.ACTION_DOWN) return false
        stay()
        val f = c.currentFocus
        if (k == KeyEvent.KEYCODE_BACK) {
            if (e.repeatCount == 0) when { menu != null -> closeMenu(); bar.scrub >= 0 -> commit(cancel = true); else -> hide() }
            return true
        }
        val ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
        val side = when (k) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
        val up = k == KeyEvent.KEYCODE_DPAD_UP; val down = k == KeyEvent.KEYCODE_DPAD_DOWN
        if (!ok && side == 0 && !up && !down) return false
        fun step(row: ViewGroup): Boolean { row.getChildAt(row.indexOfChild(f) + side)?.requestFocus(); return true }
        fun within(box: ViewGroup, way: Int): Boolean = FocusFinder.getInstance().findNextFocus(box, f, way)?.let { it.requestFocus(); true } ?: false
        menu?.let { m ->
            if (ok) return false
            if (side == 0 && f != null) within(m, if (up) View.FOCUS_UP else View.FOCUS_DOWN)
            return true
        }
        return when {
            f === bar -> {
                when {
                    side != 0 -> nudge(side, e.repeatCount)
                    ok -> if (e.repeatCount == 0) { swallow = k; if (bar.scrub >= 0) commit() else film.now()?.let { it.playWhenReady = !it.playWhenReady; tick.run(); stay() } }
                    up -> { commit(); buttons.getChildAt(0)?.requestFocus() }
                    else -> { commit(); goTab(tab) }
                }
                true
            }
            f == null -> { bar.requestFocus(); true }
            f.parent === buttons -> when { ok -> false; side != 0 -> step(buttons); down -> bar.requestFocus(); else -> true }
            f.parent === tabRow -> when {
                ok -> false
                side != 0 -> { tabs.keys.toList().getOrNull(tabRow.indexOfChild(f) + side)?.let { goTab(it) }; true }
                up -> { shut(); bar.requestFocus(); true }
                else -> { enter(); true }
            }
            body.hasFocus() -> when {
                ok -> false
                list() != null -> if (side != 0) false else { if (up) tabs[tab]?.requestFocus(); true }
                side != 0 -> { within(body, if (side < 0) View.FOCUS_LEFT else View.FOCUS_RIGHT); true }
                down -> { within(body, View.FOCUS_DOWN); true }
                else -> { if (!within(body, View.FOCUS_UP)) tabs[tab]?.requestFocus(); true }
            }
            else -> { bar.requestFocus(); true }
        }
    }

    companion object {
        /** How tall what's under the tabs is. */
        const val PANEL = 150f
        private const val MENU = 262f
    }
}

/** Where you are, as one slim rounded line; thicker, with a knob, when you're on it. */
internal class SlimBar(c: Context) : View(c) {
    var duration = 0L; private set
    private var position = 0L
    private var buffered = 0L
    /** Where you're skipping to, or -1. */
    var scrub = -1L; set(v) { field = v; invalidate() }
    private val d = c.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var grow = 0f
    private var anim: ValueAnimator? = null

    init { isFocusable = true; contentDescription = "Where you are in it. Left and right to skip along, OK to pause." }

    fun set(pos: Long, buf: Long, dur: Long) { position = pos; buffered = buf; duration = dur; invalidate() }

    /** Where the knob is, across the bar. */
    fun xOf(ms: Long) = if (duration > 0) width * (ms.toFloat() / duration).coerceIn(0f, 1f) else 0f

    override fun onFocusChanged(gain: Boolean, direction: Int, from: android.graphics.Rect?) {
        super.onFocusChanged(gain, direction, from)
        anim?.cancel()
        anim = ValueAnimator.ofFloat(grow, if (gain) 1f else 0f).apply { duration = 160; addUpdateListener { grow = it.animatedValue as Float; invalidate() }; start() }
    }

    override fun onDraw(canvas: Canvas) {
        val h = (4.5f + 2f * grow) * d; val top = (height - h) / 2; val r = h / 2
        fun part(to: Float, colour: Int) { paint.color = colour; canvas.drawRoundRect(0f, top, to.coerceIn(h, width.toFloat()), top + h, r, r, paint) }
        part(width.toFloat(), 0x4DFFFFFF)
        if (buffered > position) part(xOf(buffered), 0x33FFFFFF)
        val x = xOf(if (scrub >= 0) scrub else position)
        part(x, -1)
        if (grow > 0f) { paint.color = -1; canvas.drawCircle(x.coerceIn(r, width - r), height / 2f, r + 3.5f * d * grow, paint) }
    }
}

/** Who's in it: their name, their part, and other things you'll know them from. */
internal class ActorCards(private val people: List<WatchCatalog.Person>, private val film: String, private val open: ((WatchCatalog.Person) -> Unit)?) : RecyclerView.Adapter<ActorCards.Card>() {
    class Card(root: LinearLayout, val name: TextView, val part: TextView, val films: List<TileView>) : RecyclerView.ViewHolder(root)

    override fun getItemCount() = people.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Card {
        val c = parent.context
        fun fill(colour: Int, rim: Int) = GradientDrawable().apply { cornerRadius = dp(c, 14f).toFloat(); setColor(colour); if (rim != 0) setStroke(dp(c, 1f), rim) }
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; isFocusable = true; isClickable = true
            layoutParams = RecyclerView.LayoutParams(dp(c, 200f), dp(c, 126f)).apply { marginEnd = dp(c, 18f) }
            setPadding(dp(c, 13f), dp(c, 12f), dp(c, 13f), dp(c, 9f))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), fill(0xF04A4B52.toInt(), 0x66FFFFFF))
                addState(intArrayOf(), fill(0xA82A2B30.toInt(), 0))
            }
        }
        GlassUi.focusLift(root, 1.06f)
        fun words(size: Float, font: Int, colour: Int, top: Float) = GlassUi.text(c, "", size, font, colour).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; root.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, top) })
        }
        val name = words(14f, R.font.inter_semibold, -1, 0f)
        val part = words(11f, R.font.inter_medium, 0xA6FFFFFF.toInt(), 2f)
        val row = LinearLayout(c)
        val films = List(3) { TileView(c, 5f).apply { row.addView(this, LinearLayout.LayoutParams(dp(c, POSTER_W), dp(c, POSTER_H)).apply { marginEnd = dp(c, 8f) }) } }
        root.addView(row, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 9f) })
        return Card(root, name, part, films)
    }

    override fun onBindViewHolder(h: Card, position: Int) {
        val p = people[position]
        h.name.text = p.name; h.part.text = p.part
        h.itemView.contentDescription = if (p.part.isBlank()) p.name else "${p.name}, ${p.part}"
        for (v in h.films) v.visibility = View.INVISIBLE
        h.itemView.setOnClickListener { open?.invoke(p) }
        if (p.id == null) return
        WatchCatalog.titles(h.itemView.context, first = 8, person = p.id) { l ->
            if (h.name.text != p.name) return@titles
            val others = l.orEmpty().filter { it.poster != null && TextMatch.normalise(it.name) != film }.distinctBy { it.name }.take(3)
            h.films.forEachIndexed { i, v -> others.getOrNull(i)?.let { v.visibility = View.VISIBLE; TileArt.poster(v, it.poster!!, POSTER_W, POSTER_H) } }
        }
    }

    companion object { private const val POSTER_W = 42f; private const val POSTER_H = 62f }
}
