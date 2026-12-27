package com.morgan.minimallauncher

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.morgan.minimallauncher.GlassUi.dp

// Part of the Watch screen: the glass pop-ups - the menu when you hold OK on a title, and the side menu.

/** A glass list item: icon and words, white with dark text when highlighted (tvOS). */
private fun WatchActivity.menuItem(label: String, icon: Int?, onClick: () -> Unit): View {
    val c = this
    val row = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = GlassUi.rowBackground(c, 14f)
        setPadding(dp(c, 16f), 0, dp(c, 16f), 0)
        isFocusable = true; isClickable = true
        contentDescription = label
        setOnClickListener { onClick() }
    }
    if (icon != null) row.addView(ImageView(c).apply {
        setImageResource(icon); imageTintList = GlassUi.primaryText(); isDuplicateParentStateEnabled = true
    }, LinearLayout.LayoutParams(dp(c, 18f), dp(c, 18f)).apply { marginEnd = dp(c, 14f) })
    row.addView(GlassUi.rowText(c, label, 15f, R.font.inter_semibold, GlassUi.primaryText()), LinearLayout.LayoutParams(0, -2, 1f))
    GlassUi.focusLift(row, 1.03f)
    return row
}

private fun WatchActivity.glassBox(radius: Float) = LayerDrawable(arrayOf(
    GradientDrawable().apply { cornerRadius = dp(this@glassBox, radius).toFloat(); setColor(0xCC1C1C1E.toInt()) },
    GlassUi.panel(this, radius, 0x1C)))

/** Closes whichever glass pop-up is open. */
internal fun WatchActivity.closePopMenu(): Boolean {
    val m = popMenu ?: return false
    popMenu = null
    m.animate().alpha(0f).setDuration(160).withEndAction { root.removeView(m) }.start()
    if (m.tag == "sidebar") { menuGlass = null; layoutPage(300) }       // first, so there's something there to highlight
    popReturn?.takeIf { it.isAttachedToWindow }?.requestFocus()
    popReturn = null
    return true
}

/** Whether this is somewhere inside [parent]. */
internal fun View.isIn(parent: View): Boolean {
    var p: android.view.ViewParent? = this.parent
    while (p != null) { if (p === parent) return true; p = p.parent }
    return false
}

/** Keys while a pop-up is open: Back (or Right on the sidebar) closes it; Left/Right can't wander off behind it. */
internal fun WatchActivity.popMenuKey(event: KeyEvent): Boolean? {
    val m = popMenu ?: return null
    if (event.keyCode == KeyEvent.KEYCODE_BACK || (m.tag == "sidebar" && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
        if (event.action == KeyEvent.ACTION_DOWN) closePopMenu(); return true
    }
    if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true
    // The highlight has to be in the menu (OK must never press something behind it).
    if (currentFocus?.isIn(m) != true) { if (event.action == KeyEvent.ACTION_DOWN) holdInMenu(m); return true }
    // Up and Down stop at the ends instead of slipping out to the page behind.
    if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
        // (Moved here, not by Android: it would also weigh up the cards hidden behind the menu.)
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val f = currentFocus ?: return true
        val next = android.view.FocusFinder.getInstance().findNextFocus(m, f, if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) View.FOCUS_UP else View.FOCUS_DOWN)
        next?.requestFocus()
        return true
    }
    return null
}

/** Hold OK on a title: Play / Go to Film / My List / More Ways to Watch, beside the card (Apple TV app). */
internal fun WatchActivity.titleMenu(t: WatchCatalog.Title, anchor: View) {
    if (popMenu != null || detail != null) return
    val c = this
    val overlay = FrameLayout(c).apply { setBackgroundColor(0x40000000); alpha = 0f; isClickable = true; tag = "menu" }
    val menu = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = glassBox(20f)
        setPadding(dp(c, 8f), dp(c, 8f), dp(c, 8f), dp(c, 8f))
    }
    val dodgy = Xtream.isSetUp(c) && !Xtream.isExpired(c)
    val items = listOf(
        menuItem("Play", R.drawable.ic_lucide_play) { closePopMenu(); if (dodgy) watchOnDodgyBox(t) else moreWays(t) },
        menuItem(if (t.type == "SHOW") "Go to Show" else "Go to Film", R.drawable.ic_lucide_more) { closePopMenu(); openDetail(t, anchor) },
        menuItem(if (WatchCatalog.inMyList(c, t)) "Remove from My List" else "Add to My List", R.drawable.ic_lucide_heart) {
            val added = WatchCatalog.toggleMyList(c, t); closePopMenu()
            if (stage.film?.id == t.id) showInList(stage, added)
            GlassUi.toast(this, if (added) "Added to My List" else "Removed from My List")
        },
        menuItem("More Ways to Watch", R.drawable.ic_lucide_monitor) { closePopMenu(); moreWays(t) },
    )
    items.forEach { menu.addView(it, LinearLayout.LayoutParams(-1, dp(c, 48f)).apply { topMargin = dp(c, 2f) }) }
    // Beside the card, on whichever side has room.
    val a = IntArray(2); anchor.getLocationInWindow(a)
    val r = IntArray(2); root.getLocationInWindow(r)
    val w = dp(c, 270f)
    val x = (a[0] - r[0] + anchor.width + dp(c, 16f)).let { if (it + w > root.width - dp(c, 24f)) a[0] - r[0] - w - dp(c, 16f) else it }.coerceAtLeast(dp(c, 24f))
    val y = (a[1] - r[1]).coerceIn(dp(c, 24f), (root.height - dp(c, 240f)).coerceAtLeast(dp(c, 24f)))
    overlay.addView(menu, FrameLayout.LayoutParams(w, -2).apply { leftMargin = x; topMargin = y })
    popReturn = anchor
    popMenu = overlay
    root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    menu.scaleX = 0.92f; menu.scaleY = 0.92f
    overlay.animate().alpha(1f).setDuration(180).start()
    menu.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(Motion.enter).start()
    items.first().requestFocus()
}

internal class Section(val id: String, val label: String, val icon: Int)

internal val SECTIONS = listOf(
    Section("search", "Search", R.drawable.ic_lucide_search), Section("home", "Home", R.drawable.ic_lucide_home),
    Section("films", "Films", R.drawable.ic_lucide_film), Section("shows", "Shows", R.drawable.ic_lucide_tv),
    Section("live", "Live TV", R.drawable.ic_lucide_radio), Section("sport", "Sport", R.drawable.ic_lucide_trophy),
    Section("list", "My Stuff", R.drawable.ic_lucide_heart))

/** One line of the side menu: a round picture and a name, white with dark words when you're on it. */
private fun WatchActivity.sideItem(label: String, here: Boolean, onClick: () -> Unit, picture: (ImageView) -> Unit): View {
    val c = this
    val line = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = GlassUi.rowBackground(c, 7.5f, if (here) 0x24FFFFFF else 0x00FFFFFF)
        setPadding(dp(c, 6f), 0, dp(c, 10f), 0)
        isFocusable = true; isClickable = true
        contentDescription = label
        setOnClickListener { onClick() }
    }
    line.addView(ImageView(c).apply { isDuplicateParentStateEnabled = true; picture(this) }, LinearLayout.LayoutParams(dp(c, 20f), dp(c, 20f)).apply { marginEnd = dp(c, 8f) })
    line.addView(GlassUi.rowText(c, label, 12f, R.font.inter_medium, GlassUi.primaryText(idle = 0xE6FFFFFF.toInt())), LinearLayout.LayoutParams(0, -2, 1f))
    GlassUi.focusLift(line, 1.02f)
    return line
}

private fun WatchActivity.disc(v: ImageView, icon: Int, colour: Int? = null) {
    val p = dp(this, 5f); v.setPadding(p, p, p, p)
    v.setImageResource(icon)
    v.imageTintList = if (colour == null) GlassUi.primaryText() else android.content.res.ColorStateList.valueOf(-1)
    v.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(colour ?: 0x21FFFFFF) }
    // On the white highlight the disc needs to be a grey one.
    if (colour == null) v.background = android.graphics.drawable.StateListDrawable().apply {
        fun oval(col: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(col) }
        addState(intArrayOf(android.R.attr.state_focused), oval(0x14000000)); addState(intArrayOf(), oval(0x21FFFFFF))
    }
}

/** The side menu, Apple TV style: who's watching, the sections, then your apps. The page steps aside for it. */
internal fun WatchActivity.openSidebar() {
    if (popMenu != null || detail != null) return
    val c = this
    stopTrailer()
    val overlay = FrameLayout(c).apply { isClickable = true; tag = "sidebar"; clipChildren = false }
    // Real glass where there's a big picture behind it; darker where there isn't.
    val blur = stage.art?.blur?.takeIf { onStage }
    val solid = GlassUi.solidPanels(c)
    val glass = GlassDrawable(dp(c, 19f).toFloat(), if (solid) 0xFF1C1D21.toInt() else if (blur != null) 0xA818191D.toInt() else 0xF01C1D21.toInt(), resources.displayMetrics.density)
    val panel = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; background = glass; clipChildren = false; clipToPadding = false
        setPadding(dp(c, 5f), dp(c, 10f), dp(c, 5f), dp(c, 9f))
    }
    menuGlass = glass
    glass.setPlace(dp(c, 16f).toFloat(), dp(c, 16f).toFloat(), root.width.toFloat(), root.height.toFloat())
    blur?.let { glass.show(it, 0) }

    fun add(v: View, h: Float = 28f, top: Float = 0f) = panel.addView(v, LinearLayout.LayoutParams(-1, dp(c, h)).apply { topMargin = dp(c, top) })
    fun leave(then: () -> Unit): () -> Unit = { popReturn = null; closePopMenu(); then() }

    // Who's watching (OK to change), and the time.
    val who = ProfileManager.getActiveProfile(c)
    val face = (sideItem(who, false, leave { pill.requestFocus(); startActivity(android.content.Intent(c, WhoActivity::class.java)) }) { it.setImageBitmap(Avatars.render(c, who, dp(c, 24f))) } as LinearLayout)
    face.getChildAt(0).layoutParams = LinearLayout.LayoutParams(dp(c, 23f), dp(c, 23f)).apply { marginEnd = dp(c, 7f); marginStart = -dp(c, 1.5f) }
    face.addView(GlassUi.rowText(c, android.text.format.DateFormat.getTimeFormat(c).format(java.util.Date()), 10.5f, R.font.inter_medium, GlassUi.primaryText(0x99000000.toInt(), 0x80FFFFFF.toInt())))
    add(face, 30f)

    var current: View? = null
    for ((i, s) in SECTIONS.withIndex()) {
        val here = s.id == (if (tab == "collection") collectionFrom else tab)
        val item = sideItem(s.label, here, leave {
            when {
                s.id == "live" -> { pill.requestFocus(); openGuide() }
                s.id == "search" -> askSearch()
                s.id == tab -> topFocus()
                else -> showTab(s.id, focusContent = true)
            }
        }) { disc(it, s.icon) }
        add(item, top = if (i == 0) 9f else 0f)
        if (here) current = item
    }
    val apps = if (Kids.isOn(c)) emptyList() else appSpots().filter { it.installed && it.kind != "live" }
    if (apps.isNotEmpty()) {
        panel.addView(GlassUi.text(c, "Channels & Apps", 10f, R.font.inter_semibold, 0x80FFFFFF.toInt()), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 7f); topMargin = dp(c, 11f); bottomMargin = dp(c, 5f) })
        for (a in apps) add(sideItem(a.name, false, leave { pill.requestFocus(); openSpot(a) }) { v ->
            val own = a.pkg?.let { BrandTiles.round(it, dp(c, 40f)) }
            when {
                a.kind == "dodgy" -> disc(v, R.drawable.ic_lucide_monitor, 0xFFF07818.toInt())
                own != null -> v.setImageBitmap(own)
                else -> {
                    v.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) }
                    v.clipToOutline = true; v.scaleType = ImageView.ScaleType.CENTER_CROP
                    ImageLoader.load(v, a.provider?.icon, ImageLoader.ICON)
                }
            }
        })
    }
    // With many apps it scrolls inside the glass.
    val sv = android.widget.ScrollView(c).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; clipChildren = false; addView(panel) }
    overlay.addView(sv, FrameLayout.LayoutParams(dp(c, 154f), -2, Gravity.START or Gravity.TOP).apply { setMargins(dp(c, 16f), dp(c, 16f), 0, dp(c, 16f)) })
    popReturn = currentFocus
    popMenu = overlay
    root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    sv.alpha = 0f; sv.translationX = -dp(c, 40f).toFloat()
    sv.animate().alpha(1f).translationX(0f).setDuration(300).setInterpolator(Motion.enter).start()
    (current ?: panel.getChildAt(2))?.requestFocus()
    layoutPage(300)
}
