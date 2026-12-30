package com.morgan.minimallauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.res.ResourcesCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The TV guide: channels down the left, time across the top, a block for each programme.
 * Drawn in one go (so it stays smooth with hundreds of programmes) and steered with the remote:
 * left/right between programmes, up/down between channels.
 */
class EpgView(context: Context) : View(context) {

    class Row(val ch: Xtream.Live, var guide: LiveGuide.Channel?) { var fromProvider = false }

    var accent: Int = 0xFFFF453A.toInt()
    var onSelect: ((Row, LiveGuide.Programme?) -> Unit)? = null
    var onPlay: ((Row) -> Unit)? = null
    var onProgramme: ((Row, LiveGuide.Programme) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private var visibleRows = 7
    private val rowH = 50 * d
    private val headH = 30 * d
    private val chW = 200 * d
    private val pxPerMin = 4.4f * d
    private val gap = 3 * d

    private var rows: List<Row> = emptyList()
    private var selRow = 0
    private var selTime = System.currentTimeMillis()
    private var scrollX = 0f             // px from winStart at the left edge of the grid
    private var firstRow = 0f            // which channel is at the top (animated)
    private var winStart = floorHalfHour(System.currentTimeMillis())

    private val font = ResourcesCompat.getFont(context, R.font.inter_medium) ?: Typeface.DEFAULT
    private val fontBold = ResourcesCompat.getFont(context, R.font.inter_semibold) ?: Typeface.DEFAULT_BOLD
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clock = SimpleDateFormat("HH:mm", Locale.UK)

    init {
        isFocusable = true
        isFocusableInTouchMode = false
        background = null
    }

    private val dayName = SimpleDateFormat("EEEE", Locale.UK)
    private fun dayOf(t: Long, now: Long): String {
        fun day(x: Long) = java.util.Calendar.getInstance().apply { timeInMillis = x }.let { it.get(java.util.Calendar.YEAR) * 1000 + it.get(java.util.Calendar.DAY_OF_YEAR) }
        return if (day(t) == day(now)) "Today" else if (day(t) == day(now + 24 * 3600_000L)) "Tomorrow" else dayName.format(Date(t))
    }

    private fun floorHalfHour(t: Long) = t - t % 1_800_000L

    fun setRows(list: List<Row>) {
        rows = list
        selRow = 0; firstRow = 0f
        winStart = floorHalfHour(System.currentTimeMillis())
        selTime = System.currentTimeMillis()
        scrollX = 0f
        asked.clear()
        invalidate()
        notifySelect()
        post { ensureGuides() }
    }

    override fun onMeasure(w: Int, h: Int) {
        if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) {
            visibleRows = ((MeasureSpec.getSize(h) - headH) / rowH).toInt().coerceAtLeast(3)
            setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
        } else setMeasuredDimension(MeasureSpec.getSize(w), (headH + rowH * visibleRows).toInt())
    }

    /** Move the highlight to a given channel (used when the category changes or the guide opens on a channel). */
    fun selectChannel(id: Int) { rows.indexOfFirst { it.ch.id == id }.takeIf { it >= 0 }?.let { selRow = it; reveal(); notifySelect(); invalidate() } }

    /** Asked to load listings for a channel that is about to be on screen; calls back (any thread) with them. */
    var fetcher: ((Row, (LiveGuide.Channel?) -> Unit) -> Unit)? = null
    private val asked = HashSet<Int>()

    private fun ensureGuides() {
        val f = fetcher ?: return
        val from = firstRow.toInt().coerceAtLeast(0)
        for (i in from until minOf(rows.size, from + visibleRows + 6)) {
            val r = rows[i]
            if (!asked.add(r.ch.id)) continue
            f(r) { g ->
                if (g != null) post {
                    r.guide = g.copy(logo = r.guide?.logo ?: LiveGuide.channelFor(r.ch.name)?.logo ?: g.logo); r.fromProvider = true      // the provider's own logo links are often dead
                    if (rows.getOrNull(selRow) === r) notifySelect()
                    invalidate()
                }
            }
        }
    }

    var onLeftEdge: (() -> Unit)? = null
    var onRecord: ((Row, LiveGuide.Programme?) -> Unit)? = null

    // ---- selection ----

    private fun progAt(r: Row, t: Long) = r.guide?.programmes?.firstOrNull { t >= it.start && t < it.stop }

    private fun notifySelect() {
        val r = rows.getOrNull(selRow) ?: return
        onSelect?.invoke(r, progAt(r, selTime))
    }

    private fun animateTo(x: Float, y: Float) {
        val sx = scrollX; val sy = firstRow
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240; interpolator = DecelerateInterpolator(2f)
            addUpdateListener { f -> val v = f.animatedValue as Float; scrollX = sx + (x - sx) * v; firstRow = sy + (y - sy) * v; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { ensureGuides() } })
            start()
        }
    }

    private fun reveal() {
        val r = rows.getOrNull(selRow) ?: return
        val pr = progAt(r, selTime)
        val left = ((pr?.start ?: selTime) - winStart) / 60_000f * pxPerMin
        val right = ((pr?.stop ?: (selTime + 1_800_000L)) - winStart) / 60_000f * pxPerMin
        val gridW = width - chW
        var tx = scrollX
        if (left < tx) tx = left.coerceAtLeast(0f) else if (right > tx + gridW) tx = right - gridW
        var ty = firstRow
        if (selRow < ty) ty = selRow.toFloat() else if (selRow > ty + visibleRows - 1) ty = (selRow - visibleRows + 1).toFloat()
        animateTo(tx.coerceAtLeast(0f), ty.coerceIn(0f, (rows.size - visibleRows).coerceAtLeast(0).toFloat()))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val r = rows.getOrNull(selRow) ?: return super.onKeyDown(keyCode, event)
        val progs = r.guide?.programmes.orEmpty()
        val cur = progAt(r, selTime)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val next = progs.filter { it.start > (cur?.start ?: selTime) }.minByOrNull { it.start } ?: return true
                selTime = next.start
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                val prev = progs.filter { it.start < (cur?.start ?: selTime) && it.stop > System.currentTimeMillis() - 1_800_000L }.maxByOrNull { it.start }
                if (prev == null) { onLeftEdge?.invoke(); return true }
                selTime = prev.start.coerceAtLeast(winStart)
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (selRow >= rows.size - 1) return false; selRow++ }
            KeyEvent.KEYCODE_DPAD_UP -> { if (selRow <= 0) return false; selRow-- }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { selRow = minOf(rows.size - 1, selRow + visibleRows - 1) }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { selRow = maxOf(0, selRow - (visibleRows - 1)) }
            KeyEvent.KEYCODE_MEDIA_RECORD, KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> { onRecord?.invoke(r, cur); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                // Acted on when released, so holding OK can open the record menu instead.
                if (event.repeatCount == 0) { event.startTracking(); longPressed = false }
                return true
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        // Keep the same moment in time when moving between channels.
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) selTime = selTime.coerceAtLeast(winStart)
        reveal(); notifySelect(); invalidate()
        return true
    }

    private var longPressed = false

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER) return super.onKeyLongPress(keyCode, event)
        val r = rows.getOrNull(selRow) ?: return true
        longPressed = true
        onRecord?.invoke(r, progAt(r, selTime) ?: r.guide?.now())
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER) return super.onKeyUp(keyCode, event)
        if (longPressed || event.isCanceled) { longPressed = false; return true }
        val r = rows.getOrNull(selRow) ?: return true
        val cur = progAt(r, selTime)
        if (cur == null || cur.isOn(System.currentTimeMillis())) onPlay?.invoke(r) else onProgramme?.invoke(r, cur)
        return true
    }

    override fun onFocusChanged(gained: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gained, direction, previouslyFocusedRect)
        invalidate()
    }

    // ---- drawing ----

    private fun timeX(t: Long) = chW + (t - winStart) / 60_000f * pxPerMin - scrollX

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val now = System.currentTimeMillis()
        val focused = isFocused
        // The red "now" line, drawn first so it runs behind the programme names (and under the selected programme).
        val nowX = timeX(now)
        if (nowX > chW && nowX < w) {
            p.style = Paint.Style.FILL; p.color = 0x66FF453A
            c.drawRect(nowX - 0.75f * d, headH, nowX + 0.75f * d, height.toFloat(), p)
        }

        // Programmes (clipped to the grid)
        c.save()
        c.clipRect(chW, headH, w, height.toFloat())
        val top = firstRow.toInt().coerceAtLeast(0)
        for (i in top until minOf(rows.size, top + visibleRows + 2)) {
            val y = headH + (i - firstRow) * rowH
            val row = rows[i]
            val progs = row.guide?.programmes.orEmpty().filter { it.stop > winStart }
            if (progs.isEmpty()) drawCell(c, chW + gap, y, w, rowH, "${LiveGuide.pretty(row.ch.name)} · Live", i == selRow, true, focused, null)
            for (pr in progs) {
                val x1 = timeX(maxOf(pr.start, winStart)); val x2 = timeX(pr.stop)
                if (x2 < chW || x1 > w) continue
                val selected = i == selRow && selTime >= pr.start && selTime < pr.stop
                drawCell(c, maxOf(x1, chW) + gap, y, x2, rowH, pr.title, selected, pr.isOn(now), focused, clock.format(Date(pr.start)), recorded(row, pr))
            }
        }
        c.restore()

        // Channel column (over the programmes): name on the left, number at the right edge.
        c.save()
        c.clipRect(0f, headH, chW, height.toFloat())
        p.style = Paint.Style.FILL
        for (i in top until minOf(rows.size, top + visibleRows + 2)) {
            val y = headH + (i - firstRow) * rowH
            val sel = i == selRow
            val mid = y + rowH / 2
            // The channel you're on: a soft patch (the white highlight is for the programme).
            rect.set(0f, y + 3 * d, chW - 3 * d, y + rowH - 3 * d)
            p.color = if (sel) 0x33FFFFFF else 0x0FFFFFFF
            c.drawRoundRect(rect, 9 * d, 9 * d, p)
            var x = 12 * d
            (rows[i].guide?.logo ?: rows[i].ch.icon)?.let { url ->
                val logo = logo(url)
                if (logo != null) { val s = minOf(LOGO_W * d / logo.width, LOGO_H * d / logo.height, 1f); val lw = logo.width * s; val lh = logo.height * s
                    rect.set(x + (LOGO_W * d - lw) / 2, mid - lh / 2, x + (LOGO_W * d + lw) / 2, mid + lh / 2); c.drawBitmap(logo, null, rect, art) }
                x += (LOGO_W + 11) * d
            }
            text.typeface = font; text.textSize = 11 * d
            val num = rows[i].ch.num.toString()
            val numW = text.measureText(num)
            text.color = 0x80FFFFFF.toInt()
            c.drawText(num, chW - numW - 14 * d, mid + 4 * d, text)
            text.typeface = if (sel) fontBold else font; text.textSize = 12.5f * d; text.color = if (sel) -1 else 0xCCFFFFFF.toInt()
            c.drawText(ellipsize(LiveGuide.pretty(rows[i].ch.name), chW - numW - 22 * d - x, text), x, mid + 4.5f * d, text)
        }
        c.restore()

        // Time header
        text.typeface = fontBold; text.textSize = 12 * d; text.color = 0xB3FFFFFF.toInt()
        c.drawText(dayOf((winStart + ((scrollX / pxPerMin) * 60_000L).toLong()), now), 12 * d, headH * 0.68f, text)
        c.save(); c.clipRect(chW, 0f, w, headH)
        var t = winStart
        while (timeX(t) < w) {
            val x = timeX(t)
            if (x >= chW - 4 * d) {
                text.typeface = font; text.color = 0xB3FFFFFF.toInt()
                c.drawText(clock.format(Date(t)), x + gap + 4 * d, headH * 0.68f, text)
            }
            t += 1_800_000L
        }
        c.restore()
        // "Now" marker
        val nx = timeX(now)
        if (nx > chW && nx < w) {
            // The dot on the time bar (the line itself is behind the programmes, above).
            p.style = Paint.Style.FILL
            p.color = 0xFFFF453A.toInt(); c.drawCircle(nx, headH - 3 * d, 4 * d, p)
        }
        // Keep it moving with the clock. (One redraw waiting, not one more for every frame drawn.)
        removeCallbacks(redraw); postDelayed(redraw, 30_000L)
    }

    private val redraw = Runnable { invalidate() }
    private val rect = RectF()

    /** Programmes set to record (or recording now) get a red dot, like Sky's. */
    var recorded: (Row, LiveGuide.Programme) -> Boolean = { _, _ -> false }

    private fun drawCell(c: Canvas, x1: Float, y: Float, x2: Float, h: Float, rawTitle: String, selected: Boolean, live: Boolean, focused: Boolean, starts: String?, rec: Boolean = false) {
        val title = rawTitle
        val left = x1; val right = x2 - gap
        if (right - left < 6 * d) return
        rect.set(left, y + 3 * d, right, y + h - 3 * d)
        p.style = Paint.Style.FILL
        p.color = when { selected && focused -> 0xF7FFFFFF.toInt(); selected -> 0x59FFFFFF; live -> 0x2EFFFFFF; else -> 0x14FFFFFF }
        c.drawRoundRect(rect, 9 * d, 9 * d, p)
        text.typeface = if (selected || live) fontBold else font
        text.textSize = 12.5f * d
        text.color = if (selected && focused) GlassUi.INK else if (live || selected) 0xFFFFFFFF.toInt() else 0xCCFFFFFF.toInt()
        val pad = (if (rect.width() > 64 * d) 14 else 8) * d
        val dot = if (rec && rect.width() > 40 * d) { p.color = 0xFFFF453A.toInt(); c.drawCircle(rect.left + pad + 3.5f * d, rect.centerY() - (if (rect.width() > 64 * d) 7f else 0f) * d, 3.5f * d, p); 12 * d } else 0f
        // Its name, with when it starts underneath.
        val under = starts != null && rect.width() > 64 * d
        if (rect.width() > 40 * d) c.drawText(ellipsize(title, rect.width() - (if (rect.width() > 64 * d) 28 else 16) * d - dot, text), rect.left + pad + dot, rect.centerY() + (if (under) -2.5f else 4.5f) * d, text)
        if (under) {
            text.typeface = font; text.textSize = 10.5f * d
            text.color = if (selected && focused) 0x99000000.toInt() else 0x8CFFFFFF.toInt()
            c.drawText(starts!!, rect.left + pad, rect.centerY() + 12.5f * d, text)
        }
    }

    // The channels' logos, trimmed to size once and kept.
    private val art = Paint(Paint.FILTER_BITMAP_FLAG)
    private val logos = HashMap<String, android.graphics.Bitmap?>()
    private fun logo(url: String): android.graphics.Bitmap? {
        if (logos.containsKey(url)) return logos[url]
        logos[url] = null
        val app = context.applicationContext
        LOADER.execute {
            val b = try { TileArt.open(app, url, 200)?.let { HeroArt.trimmed(it, LOGO_W * d, LOGO_H * d) ?: it } } catch (e: Throwable) { null }
            if (b != null) post { logos[url] = b; invalidate() }
        }
        return null
    }

    private companion object {
        const val LOGO_W = 42f
        const val LOGO_H = 20f
        val LOADER: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newFixedThreadPool(2)
    }

    private fun ellipsize(s: String, maxW: Float, paint: Paint): String {
        if (maxW <= 0) return ""
        if (paint.measureText(s) <= maxW) return s
        val n = paint.breakText(s, true, maxW - paint.measureText("…"), null)
        return if (n <= 0) "" else s.substring(0, n).trimEnd() + "…"
    }
}
