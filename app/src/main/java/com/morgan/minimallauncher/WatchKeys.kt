package com.morgan.minimallauncher

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.morgan.minimallauncher.GlassUi.dp

/**
 * Apple TV's keyboard: one line of letters. Speak at the left, then figures, space, the letters and delete (hold it to
 * clear everything). The letter you're on lifts into a white tile.
 */
internal class SearchKeys(c: Context, private val type: (String) -> Unit, private val delete: () -> Unit, private val clear: () -> Unit, speak: () -> Unit) : LinearLayout(c) {
    private companion object {
        const val LETTERS = "abcdefghijklmnopqrstuvwxyz"
        const val FIGURES = "1234567890-'&.,:!?/@#+()%*"
    }
    private val chars = ArrayList<TextView>()
    private lateinit var swap: TextView
    private var figures = false
    /** Where the highlight was, or goes first: the letter a. */
    private var at = 3

    init {
        gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false
        background = GradientDrawable().apply { cornerRadius = dp(c, 23f).toFloat(); setColor(0x1AFFFFFF); setStroke(maxOf(1, dp(c, 0.75f)), 0x1FFFFFFF) }
        setPadding(dp(c, 8f), 0, dp(c, 8f), 0)
        add(picture(R.drawable.ic_lucide_mic, "Speak"), 40f) { speak() }
        swap = word("123")
        add(swap, 42f) { setFigures(!figures) }
        add(word("space"), 58f) { type(" ") }
        for (ch in LETTERS) { val v = GlassUi.text(c, ch.toString(), 18f, R.font.inter_medium, IDLE); chars += v; add(v, 0f) { type(v.text.toString()) } }
        add(picture(R.drawable.ic_lucide_delete, "Delete"), 42f) { delete() }
        getChildAt(childCount - 1).setOnLongClickListener { clear(); true }
    }

    private fun word(s: String) = GlassUi.text(context, s, 12.5f, R.font.inter_semibold, IDLE)
    private fun picture(res: Int, name: String) = ImageView(context).apply {
        setImageDrawable(ContextCompat.getDrawable(context, res)?.mutate()); imageTintList = ColorStateList.valueOf(IDLE)
        val p = dp(context, 9f); setPadding(p, p, p, p); contentDescription = name
    }

    private fun add(v: View, width: Float, press: () -> Unit) {
        (v as? TextView)?.gravity = Gravity.CENTER
        v.isFocusable = true; v.isClickable = true
        v.setOnClickListener { press() }
        val tile = GradientDrawable().apply { cornerRadius = dp(context, 9f).toFloat(); setColor(0) }
        v.background = tile
        v.setOnFocusChangeListener { _, has ->
            if (has) at = indexOfChild(v)
            tile.setColor(if (has) 0xF7FFFFFF.toInt() else 0)
            val ink = if (has) GlassUi.INK else IDLE
            if (v is TextView) v.setTextColor(ink) else (v as ImageView).imageTintList = ColorStateList.valueOf(ink)
            v.elevation = 0f; v.translationZ = if (has) 1f else 0f          // over its neighbours while it's bigger
            Motion.spring(v, if (has) 1.24f else 1f)
        }
        v.outlineProvider = null
        val h = dp(context, 34f)
        addView(v, if (width > 0f) LayoutParams(dp(context, width), h) else LayoutParams(0, h, 1f))
    }

    private fun setFigures(on: Boolean) {
        figures = on
        swap.text = if (on) "abc" else "123"
        val from = if (on) FIGURES else LETTERS
        chars.forEachIndexed { i, v -> v.text = from[i].toString() }
    }

    /** Coming to the page afresh: back to the letters. */
    fun letters() { if (figures) setFigures(false); at = 3 }

    fun focusKeys() = getChildAt(at.coerceIn(0, childCount - 1)).requestFocus()

    /** Left or right one key. False at the left end; the right end goes round to the letters again. */
    fun move(by: Int): Boolean {
        val i = indexOfChild(findFocus() ?: return false) + by
        if (i < 0) return false
        getChildAt(if (i >= childCount) 3 else i).requestFocus()
        return true
    }

    /** A real keyboard, or the phone's remote. */
    fun typed(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_DEL) { delete(); return true }
        val u = e.unicodeChar
        if (u < 32 || e.isCtrlPressed || e.isAltPressed) return false
        type(u.toChar().toString()); return true
    }
}

private const val IDLE = 0xD9FFFFFF.toInt()
