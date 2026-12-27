package com.morgan.minimallauncher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.animation.ValueAnimator
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.morgan.minimallauncher.GlassUi.dp
import java.util.Date

// Part of the Watch screen (WatchActivity), kept in its own file to keep each piece small.

/** The horizontal list inside a row (if it is one). */
internal fun WatchActivity.rowList(v: View): RecyclerView? = (v as? ViewGroup)?.let { g -> (0 until g.childCount).map { g.getChildAt(it) }.firstOrNull { it is RecyclerView } as? RecyclerView }

internal fun WatchActivity.railItems(): List<Pair<String, String>> =
    listOf("trend" to "Trending", "new" to "New", "best" to "Best Rated", "pop" to "Everything") + railGenres.map { "g_${it.first}" to it.second }

/** Opens the rail; picking a category jumps to its row. */
internal fun WatchActivity.openRail() {
    if (rail != null) return
    railReturn = currentFocus
    val c = this
    val panel = FrameLayout(c).apply { alpha = 0f; translationX = -dp(c, 40f).toFloat(); clipChildren = false }
    val blur = stage.art?.blur?.takeIf { onStage }
    val glass = GlassDrawable(dp(c, 19f).toFloat(), if (GlassUi.solidPanels(c)) 0xFF1C1D21.toInt() else if (blur != null) 0xA818191D.toInt() else 0xF01C1D21.toInt(), resources.displayMetrics.density)
    glass.setPlace(dp(c, 16f).toFloat(), dp(c, 16f).toFloat(), root.width.toFloat(), root.height.toFloat())
    blur?.let { glass.show(it, 0) }
    val list = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(c, 5f), dp(c, 12f), dp(c, 5f), dp(c, 9f)); clipChildren = false; clipToPadding = false }
    list.addView(GlassUi.text(c, if (tab == "films") "Films" else "Shows", 17f, R.font.inter_semibold), LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(c, 9f); marginStart = dp(c, 11f) })
    // The category whose row you're on is marked.
    val here = rowOf(currentFocus ?: nav)?.tag as? String
    var focusMe: View? = null
    for ((key, label) in railItems()) {
        val item = GlassUi.rowText(c, label, 12f, R.font.inter_medium, GlassUi.primaryText(idle = 0xE6FFFFFF.toInt())).apply {
            isDuplicateParentStateEnabled = false
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(c, 11f), 0, dp(c, 10f), 0)
            background = GlassUi.rowBackground(c, 7.5f, if (key == here) 0x24FFFFFF else 0x00FFFFFF)
            isFocusable = true; isClickable = true
            setOnClickListener { closeRail(); jumpToRow(key) }
        }
        GlassUi.focusLift(item, 1.02f)
        list.addView(item, LinearLayout.LayoutParams(-1, dp(c, 28f)))
        if (key == here) focusMe = item
    }
    val sv = ScrollView(c).apply { background = glass; isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(c, 19f).toFloat()) } }
        addView(list) }
    panel.addView(sv, FrameLayout.LayoutParams(dp(c, 154f), -2))
    root.addView(panel, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.TOP).apply { setMargins(dp(c, 16f), dp(c, 16f), 0, dp(c, 16f)) })
    rail = panel
    panel.animate().alpha(1f).translationX(0f).setDuration(300).setInterpolator(Motion.enter).start()
    layoutPage(300)
    (focusMe ?: list.getChildAt(1))?.let { f -> f.post { f.requestFocus() } }
}

internal fun WatchActivity.closeRail() {
    val r = rail ?: return
    rail = null
    r.animate().alpha(0f).translationX(-dp(this, 40f).toFloat()).setDuration(180).withEndAction { root.removeView(r) }.start()
    layoutPage(300)
}

/** Scroll to a category's row and put the highlight on its first title (it loads if it hasn't yet). */
internal fun WatchActivity.jumpToRow(key: String) {
    // Rows further down are only built as you reach them: build up to this one first.
    var guard = 0
    while (findRow(key) == null && moreRowsFor[rows] != null && guard++ < 20) moreRowsFor[rows]?.invoke()
    val r = findRow(key)
    if (r == null) {
        // Not on the page (e.g. empty): show that category's whole collection instead.
        val g = key.removePrefix("g_")
        val name = railGenres.firstOrNull { it.first == g }?.second ?: return
        openCollection("$name ${if (tab == "films") "Films" else "Series"}", catalogue(shorts(), types = listOf(if (tab == "films") "MOVIE" else "SHOW"), genre = g))
        return
    }
    setHeroCollapsed(true)
    scroll.smoothScrollTo(0, r.top)
    r.post { ((r as? ViewGroup)?.getFocusables(View.FOCUS_DOWN)?.firstOrNull() ?: r).requestFocus() }
}
