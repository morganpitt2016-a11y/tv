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

internal fun WatchActivity.firstContentRow(): View? = (0 until rows.childCount).map { rows.getChildAt(it) }
    .firstOrNull { it.visibility == View.VISIBLE && (it.isFocusable || (it as? ViewGroup)?.getFocusables(View.FOCUS_DOWN)?.isNotEmpty() == true) }

/** Into the rows (they get the whole screen) or back up to the big picture. */
internal fun WatchActivity.setHeroCollapsed(collapse: Boolean) {
    if (collapse == heroCollapsed || detail != null) return
    heroCollapsed = collapse
    if (collapse) stopTrailer()
    layoutPage()
}

internal fun WatchActivity.openGuide() = startActivity(Intent(this, LiveGuideActivity::class.java))

/** The Search tab: last results, or a hint to press OK. */
internal fun WatchActivity.showSearchTab() {
    val q = lastSearch
    showSearchBar(focus = false)
    searchKeys?.letters()
    if (q != null) { search(q, focusResults = false); return }
    tab = "search"
    searchHome()
    showPlainHero("SEARCH", "Find anything", "")
    VoiceEngine.warm(this)                     // so Speak has nothing to wait for
}

/** Moving to another page: its own film straight away. */
internal fun WatchActivity.showTabHero(id: String) {
    pendingHero?.let { handler.removeCallbacks(it) }; pendingHero = null
    if (detail == null && id in STAGE_TABS) showStage()      // the other pages set their own words and picture
}

/** A row of films has arrived: the page's big picture takes them, if it hasn't any yet. Home waits for its Top 10. */
internal fun WatchActivity.offerTabHero(page: LinearLayout, titles: List<WatchCatalog.Title>, key: String) {
    val id = tabViews.entries.firstOrNull { it.value.first === page }?.key ?: return
    if (id == "home" && key != "top10" && !Kids.isOn(this)) return
    offerStage(id, titles)
}

/** Rest on a film you turned to for 3 seconds and its trailer plays quietly behind the words. */
internal fun WatchActivity.queueTrailer(t: WatchCatalog.Title?) {
    handler.removeCallbacks(trailerJob)
    if (t?.id != trailerFor) stopTrailer()
    trailerTitle = t
    // Not on a small box (Fire TV Stick Lite): a trailer playing in a web page behind the page makes everything stutter.
    if (t != null && Prefs.bool(this, "hero_trailers", true) && !Kids.isOn(this) && !Device.lite(this)) handler.postDelayed(trailerJob, 3000)
}

internal fun WatchActivity.startTrailer() {
    val t = trailerTitle ?: return
    if (detail != null || isFinishing || t.id.startsWith("dodgy:")) return
    WatchCatalog.detail(this, t) { d ->
        WatchCatalog.trailer(this, t, d) { id -> if (id != null && trailerTitle?.id == t.id && detail == null && !heroCollapsed && popMenu == null && !isFinishing) showTrailer(t, id) }
    }
}

private fun WatchActivity.showTrailer(t: WatchCatalog.Title, id: String) {
    trailerFor = t.id
    val w = trailerView ?: android.webkit.WebView(this).apply {
        isFocusable = false; isFocusableInTouchMode = false
        setBackgroundColor(0xFF000000.toInt())
        settings.javaScriptEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.domStorageEnabled = true
        trailerView = this
        trailerHost.addView(this, FrameLayout.LayoutParams(-1, -1))
    }
        val html = """<html><body style="margin:0;background:#000;overflow:hidden">
            <iframe width="100%" height="100%" frameborder="0" allow="autoplay; encrypted-media"
            src="https://www.youtube-nocookie.com/embed/$id?autoplay=1&mute=1&controls=0&rel=0&iv_load_policy=3&modestbranding=1&disablekb=1&fs=0&playsinline=1&start=8&loop=1&playlist=$id"></iframe>
            </body></html>"""
    w.loadDataWithBaseURL("https://www.youtube-nocookie.com", html, "text/html", "utf-8", null)
    // Fade in once the video has had a moment to start, so there's no black flash.
    trailerHost.animate().cancel()
    trailerHost.animate().alpha(1f).setStartDelay(1800).setDuration(900).start()
}

internal fun WatchActivity.stopTrailer() {
    handler.removeCallbacks(trailerJob)
    trailerFor = null
    if (!trailerHostReady) return
    trailerHost.animate().cancel()
    trailerHost.animate().alpha(0f).setStartDelay(0).setDuration(250).withEndAction { trailerView?.loadUrl("about:blank") }.start()
}

internal fun WatchActivity.showTitleHero(t: WatchCatalog.Title, now: Boolean = false) = setHero(now) {
    // Resting on a show: fetch its episodes now, so its page opens straight away when OK is pressed.
    if (t.type == "SHOW" && Xtream.isSetUp(this) && prefetchFor != t.id) { prefetchFor = t.id; Xtream.prefetchSeries(applicationContext, t.name, t.year) }
    if (onStage) return@setHero                  // the tiles carry their own words; the big picture has its own film
    val on = t.offers.filter { it.provider.installed != null }.map { it.provider.displayName }.distinct()
    eyebrow.text = ""
    heroTitle.text = t.name.replace(YEAR_TAG, "")
    heroMeta.text = AvBadges.withBadges(this, android.text.SpannableStringBuilder(if (t.type == "SHOW") "Series  ·  " else "Film  ·  ").append(metaLine(t, null)), t.name)
    heroText.text = t.description
    heroWhere.text = when {
        on.isNotEmpty() -> "On " + on.joinToString(", ")
        t.offers.isNotEmpty() -> "On ${t.offers.first().provider.displayName} (not installed)"
        else -> ""
    }
    setHeroImage(t.backdrop ?: t.poster)
}

internal fun WatchActivity.showProgrammeHero(ch: LiveGuide.Channel, p: LiveGuide.Programme) = setHero(false) {
    if (onStage) return@setHero
    eyebrow.text = ""
    heroTitle.text = p.title
    heroMeta.text = listOf(ch.name, timeRange(p), p.episode).filter { it.isNotBlank() }.joinToString("  ·  ")
    heroText.text = p.desc
    heroWhere.text = if (LiveGuide.hasTiviMate(this) && p.isOn()) "Press OK to watch on Dodgy Box · hold OK for more" else if (LiveGuide.hasTiviMate(this)) "Hold OK for options" else ""
    setHeroImage(p.image)
}

internal fun WatchActivity.showPlainHero(top: String, title: String, text: String) = setHero(true) {
    if (onStage) return@setHero
    eyebrow.text = ""
    heroTitle.text = title
    heroMeta.text = if (top == "RECORDING") "Recording" else if (top == "DOWNLOADED") "Downloaded" else ""
    heroText.text = text
    heroWhere.text = ""
}

/** Debounced, so whizzing along a row doesn't flicker through every title. */
internal fun WatchActivity.setHero(now: Boolean, update: () -> Unit) {
    pendingHero?.let { handler.removeCallbacks(it) }
    val r = Runnable { if (detail == null || now) update() }
    pendingHero = r
    if (now) r.run() else handler.postDelayed(r, 260)
}

internal fun WatchActivity.setHeroImage(picture: String?, fallback: String? = null) {
    // Search stays plain black behind the letters, whatever you're on.
    val url = if (tab == "search" && detail == null && collectionFrom == null) null else picture
    if (url == heroUrl) return
    if (onStage && detail == null) return           // the big picture there belongs to its own film
    heroUrl = url
    val incoming = if (heroShowingA) heroB else heroA
    val outgoing = if (heroShowingA) heroA else heroB
    heroShowingA = !heroShowingA
    if (url == null) { outgoing.animate().alpha(0f).setDuration(500).start(); return }
    val lite = Device.lite(this)
    // A small box: a smaller picture (it's softened behind the text anyway) and a plain fade, no zoom.
    ImageLoader.load(incoming, url, if (lite) 960 else ImageLoader.HERO, fade = false) { bmp ->
        // The wide artwork failed to load: the poster instead, rather than a black page.
        if (bmp == null && heroUrl == url && fallback != null && fallback != url) { heroUrl = null; setHeroImage(fallback); return@load }
        if (bmp == null || heroUrl != url) return@load
        incoming.bringToFront(); trailerHost.bringToFront()
        incoming.alpha = 0f
        incoming.scaleX = if (lite) 1f else 1.05f; incoming.scaleY = incoming.scaleX
        incoming.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(if (lite) 300L else Motion.HERO).setInterpolator(Motion.enter).start()
        outgoing.animate().alpha(0f).setDuration(Motion.HERO).setInterpolator(Motion.standard).start()
    }
}
