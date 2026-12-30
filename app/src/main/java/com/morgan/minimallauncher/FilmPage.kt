package com.morgan.minimallauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.morgan.minimallauncher.GlassUi.dp

// What a film's page and a show's episodes page share, so they look like one thing: the words down the left with the
// real logo, the buttons, a line of the cast's faces and a line of tiles.

/** How much of a film's page the rows at the bottom show before you go down to them. */
internal const val PEEK = 156f

/** The words and buttons at the bottom left of a film's or show's own page. */
internal class FilmHead(private val c: Context, screen: Int) {
    private val logo = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true; visibility = View.GONE }
    private val name = GlassUi.text(c, "", 34f, R.font.inter_semibold).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; letterSpacing = -0.02f; alpha = 0f }
    val facts = GlassUi.text(c, "", 12.5f, R.font.inter_semibold).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val story = GlassUi.text(c, "", 12.5f, R.font.inter_regular, 0xDBFFFFFF.toInt()).apply {
        maxLines = 5; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(dp(c, 2f).toFloat(), 1f)
    }
    val buttons = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }

    /** Stands on the bottom of the space above the rows, so the buttons never move when the logo or the story arrives. */
    val view = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; clipChildren = false; clipToPadding = false
        minimumHeight = screen - dp(c, PEEK)
        setPadding(dp(c, SIDE), dp(c, 40f), dp(c, SIDE), dp(c, 14f))
        for (v in listOf(facts, story)) v.setShadowLayer(dp(c, 4f).toFloat(), 0f, dp(c, 0.5f).toFloat(), 0xB3000000.toInt())
        name.setShadowLayer(dp(c, 8f).toFloat(), 0f, dp(c, 1f).toFloat(), 0x80000000.toInt())
        addView(logo, LinearLayout.LayoutParams(-2, -2))
        addView(name, LinearLayout.LayoutParams(dp(c, 440f), -2))
        addView(facts, LinearLayout.LayoutParams(dp(c, 640f), -2).apply { topMargin = dp(c, 16f) })
        addView(story, LinearLayout.LayoutParams(dp(c, 400f), -2).apply { topMargin = dp(c, 8f) })
        addView(buttons, LinearLayout.LayoutParams(-2, dp(c, 38f)).apply { topMargin = dp(c, 18f) })
    }

    fun title(s: String) { name.text = s }

    fun story(s: String) { story.text = s; story.visibility = if (s.isBlank()) View.GONE else View.VISIBLE }

    /** Its real logo, or its name written out when it hasn't got one. */
    fun logo(b: Bitmap?) {
        if (b != null) {
            logo.setImageBitmap(b); logo.visibility = View.VISIBLE; name.visibility = View.GONE
            logo.alpha = 0f; logo.animate().alpha(1f).setDuration(320).start()
        } else if (logo.visibility != View.VISIBLE) name.animate().alpha(1f).setDuration(260).start()
    }

    private fun place(v: View, w: Int, h: Float) {
        buttons.addView(v, LinearLayout.LayoutParams(w, dp(c, h)).apply { if (buttons.childCount > 0) marginStart = dp(c, 11f) })
        GlassUi.focusLift(v, 1.06f)
    }

    /** A button with words on it. */
    fun pill(label: String, icon: Int = 0, main: Boolean = false, click: () -> Unit): Pill {
        val box = LinearLayout(c).apply {
            gravity = Gravity.CENTER; isFocusable = true; isClickable = true
            background = GlassUi.rowBackground(c, 18f, if (main) 0x52FFFFFF else 0xB3141417.toInt())
            setPadding(dp(c, 19f), 0, dp(c, if (icon != 0) 22f else 19f), 0)
            contentDescription = label
            setOnClickListener { click() }
        }
        if (icon != 0) box.addView(ImageView(c).apply { setImageResource(icon); imageTintList = GlassUi.primaryText(); isDuplicateParentStateEnabled = true },
            LinearLayout.LayoutParams(dp(c, 15f), dp(c, 15f)).apply { marginEnd = dp(c, 6f) })
        val words = GlassUi.rowText(c, label, 14f, R.font.inter_semibold, GlassUi.primaryText())
        box.addView(words)
        place(box, -2, 36f)
        return Pill(box, words)
    }

    /** A round button with just a picture. */
    fun round(icon: Int, label: String, click: () -> Unit): ImageView {
        val v = ImageView(c).apply {
            setImageResource(icon); imageTintList = GlassUi.primaryText(); scaleType = ImageView.ScaleType.FIT_CENTER
            val p = dp(c, 9.5f); setPadding(p, p, p, p)
            background = GlassUi.rowBackground(c, 17f, 0xB3141417.toInt())
            isFocusable = true; isClickable = true; contentDescription = label
            setOnClickListener { click() }
        }
        place(v, dp(c, 34f), 34f)
        return v
    }

    class Pill(val view: LinearLayout, private val words: TextView) {
        var label: String
            get() = words.text.toString()
            set(v) { words.text = v; view.contentDescription = v }
    }
}

/** The round button for My List: a plus, or a tick once it's in there. */
internal fun ImageView.inList(on: Boolean) {
    setImageResource(if (on) R.drawable.ic_lucide_check else R.drawable.ic_lucide_plus)
    contentDescription = if (on) "Remove from My List" else "Add to My List"
}

// ---------- The rows ----------

/** A row's name and its sideways list, the same everywhere. */
internal fun tileRow(c: Context, key: String, title: String, height: Float = TILE_ROW): Pair<LinearLayout, RecyclerView> {
    val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; tag = key }
    if (title.isNotEmpty()) box.addView(GlassUi.text(c, title, 15f, R.font.inter_semibold, 0xB8FFFFFF.toInt()),
        LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, SIDE); topMargin = dp(c, 10f) })
    val list = WatchActivity.EdgeStopRecyclerView(c).apply {
        layoutManager = object : LinearLayoutManager(c, HORIZONTAL, false) {
            override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
                val dx = child.left - dp(c, SIDE)
                if (dx != 0) parent.smoothScrollBy(dx, 0, DecelerateInterpolator(2f))
                return true
            }
        }
        clipChildren = false; clipToPadding = false
        setPadding(dp(c, SIDE), dp(c, 12f), dp(c, SIDE), dp(c, 8f))
        itemAnimator = null
        overScrollMode = View.OVER_SCROLL_NEVER
        setHasFixedSize(true)
        setItemViewCacheSize(6)
    }
    box.addView(list, LinearLayout.LayoutParams(-1, dp(c, height)))
    return box to list
}

/** The first tile in a row that's fully on screen, for the highlight to land on. */
internal fun firstTile(list: RecyclerView): View? {
    val lm = list.layoutManager as? LinearLayoutManager ?: return list.getChildAt(0)
    val at = lm.findFirstCompletelyVisibleItemPosition().takeIf { it >= 0 } ?: lm.findFirstVisibleItemPosition()
    return (lm.findViewByPosition(at) ?: list.getChildAt(0))?.takeIf { it.isFocusable }
}

/** The cast's faces are this wide. */
private const val FACE = 66f
internal const val CAST_ROW = 146f

/** The people in it: a round photo, their name and who they play. */
internal class CastAdapter(private val people: List<WatchCatalog.Person>, private val open: ((WatchCatalog.Person) -> Unit)?) : RecyclerView.Adapter<CastAdapter.Face>() {
    class Face(val root: FrameLayout, val tile: TileView, val name: TextView, val part: TextView) : RecyclerView.ViewHolder(root)

    override fun getItemCount() = people.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Face {
        val c = parent.context
        val root = FrameLayout(c).apply {
            layoutParams = RecyclerView.LayoutParams(dp(c, 98f), -1).apply { marginEnd = dp(c, 12f) }
            clipChildren = false; clipToPadding = false; isFocusable = true; isClickable = true
        }
        val tile = TileView(c, FACE / 2)
        root.addView(tile, FrameLayout.LayoutParams(dp(c, FACE), dp(c, FACE), Gravity.CENTER_HORIZONTAL or Gravity.TOP))
        root.setTag(R.id.focus_ring_target, tile)
        fun line(size: Float, font: Int, colour: Int, top: Float) = GlassUi.text(c, "", size, font, colour).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER
            root.addView(this, FrameLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, FACE + top) })
        }
        return Face(root, tile, line(12f, R.font.inter_semibold, 0xE6FFFFFF.toInt(), 9f), line(12f, R.font.inter_medium, 0x8CFFFFFF.toInt(), 25f))
    }

    override fun onBindViewHolder(h: Face, position: Int) {
        val p = people[position]
        h.name.text = p.name
        h.part.text = p.part
        h.root.contentDescription = if (p.part.isBlank()) p.name else "${p.name}, ${p.part}"
        TileArt.face(h.tile, p, FACE)
        h.root.setOnClickListener { open?.invoke(p) }
        h.root.setOnFocusChangeListener { _, has ->
            h.tile.lift(has, 1.12f)
            for (v in listOf(h.name, h.part)) v.animate().translationY(if (has) dp(v.context, 3f).toFloat() else 0f)
            h.name.setTextColor(if (has) -1 else 0xE6FFFFFF.toInt())
        }
    }
}
