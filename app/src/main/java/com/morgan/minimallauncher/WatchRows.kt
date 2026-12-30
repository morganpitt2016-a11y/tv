package com.morgan.minimallauncher

import com.morgan.minimallauncher.WatchActivity.Row
import com.morgan.minimallauncher.WatchActivity.Holder
import com.morgan.minimallauncher.WatchActivity.CardAdapter
import com.morgan.minimallauncher.WatchActivity.EdgeStopRecyclerView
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

internal fun WatchActivity.row(key: String, title: String, height: Float = TILE_ROW, icon: String? = null): Row {
    val c = this
    val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; tag = key }
    if (title.isNotEmpty()) {
        val header = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        if (icon != null) {
            val iv = ImageView(c).apply {
                background = GradientDrawable().apply { cornerRadius = dp(c, 5f).toFloat(); setColor(0x33FFFFFF) }
                clipToOutline = true; outlineProvider = ViewOutlineProvider.BACKGROUND
            }
            ImageLoader.load(iv, icon, ImageLoader.ICON)
            header.addView(iv, LinearLayout.LayoutParams(dp(c, 20f), dp(c, 20f)).apply { marginEnd = dp(c, 9f) })
        }
        header.addView(GlassUi.text(c, title, 15f, R.font.inter_semibold, 0xB8FFFFFF.toInt()))
        box.addView(header, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, SIDE); topMargin = dp(c, 10f) })
    }
    val list = EdgeStopRecyclerView(c).apply {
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
        setHasFixedSize(true)
        setItemViewCacheSize(6)
        (layoutManager as? LinearLayoutManager)?.initialPrefetchItemCount = 6
    }
    box.addView(list, LinearLayout.LayoutParams(-1, dp(c, height)))
    return Row(box, list)
}

/** A row of titles that loads itself; disappears if empty. */
internal fun WatchActivity.titleRow(
    token: Int, key: String, title: String, icon: String? = null, ranked: Boolean = false, quietFail: Boolean = false,
    more: (() -> Unit)? = null,
    load: ((List<WatchCatalog.Title>?) -> Unit) -> Unit,
): Row {
    val r = row(key, title, icon = icon, height = if (ranked) RANK_ROW else TILE_ROW)
    val moreCard: ((ViewGroup) -> Holder)? = if (more != null) { p -> seeMoreTile(p) } else null
    val adapter = CardAdapter(emptyList<WatchCatalog.Title>(), { p -> filmTile(p, ranked) }, more, moreCard) { h, t -> bindFilm(h as TileHolder, t) }
    r.list.adapter = SkeletonAdapter(TileArt.W, TileArt.H)            // soft placeholders until the titles arrive
    val host = rows
    host.addView(r.view)
    // A collection page puts the highlight on the first title of its top row, even if a lower row arrives sooner.
    fun landFirst(waited: Boolean = false) {
        if (!focusFirstLoaded || containerToken[host] != token || isDestroyed) return
        val lists = (0 until host.childCount).mapNotNull { i -> (host.getChildAt(i) as? ViewGroup)?.let { v -> (0 until v.childCount).map { v.getChildAt(it) }.firstOrNull { it is RecyclerView } as? RecyclerView } }
        val list = (if (waited) lists.firstOrNull { it.adapter is CardAdapter<*> } else lists.firstOrNull()?.takeIf { it.adapter is CardAdapter<*> }) ?: return
        focusFirstLoaded = false
        list.post { if (popMenu == null && detail == null) list.getChildAt(0)?.requestFocus() }
    }
    load { raw ->
        if (containerToken[host] != token || isDestroyed) return@load
        val liked = raw?.filterNot { Ratings.disliked(this, it.name) }   // "Not for me" titles stay hidden
        // Each title once per page: a row only shows what earlier rows haven't (and goes if little is left).
        val titles = if (liked == null || ranked || key == "results" || key == "loved" || key == "because" || key == "soon") liked
            else liked.partition { it.id !in shownTitles }.let { (fresh, seen) -> if (fresh.size >= 12) fresh else fresh + seen.take(12 - fresh.size) }
        titles?.forEach { shownTitles.add(it.id) }
        when {
            titles.isNullOrEmpty() && (quietFail || titles != null) -> host.removeView(r.view)
            titles == null -> { r.list.adapter = adapter; r.view.addView(GlassUi.text(this, "Couldn’t load - check the internet connection", 12f, R.font.inter_regular, 0x99FFFFFF.toInt()),
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(this@titleRow, SIDE) }) }
            else -> {
                r.list.adapter = adapter
                adapter.update(titles)
                if (key != "soon") offerTabHero(host, titles, key)
            }
        }
        landFirst()
        if (focusFirstLoaded) host.postDelayed({ landFirst(waited = true) }, 2_500)
    }
    return r
}

internal fun WatchActivity.staticTitleRow(key: String, title: String, titles: List<WatchCatalog.Title>): Row {
    val r = row(key, title)
    r.list.adapter = CardAdapter(titles, { p -> filmTile(p) }) { h, t -> bindFilm(h as TileHolder, t) }
    return r
}

// ---------- Continue Watching ----------

/** How far you got: "S2 E4 · 12 min left". */
internal fun resumeLine(item: ResumeStore.Item): String {
    val left = if (item.durSec > 0) ((item.durSec - item.posSec) / 60).coerceAtLeast(1) else 0
    return when {
        item.kind == "live" -> "Live"
        item.kind == "episode" && item.posSec == 0 -> "Up next · S${item.season} E${item.episode}"
        item.kind == "episode" -> "S${item.season} E${item.episode} · $left min left"
        else -> "$left min left"
    }
}

/** Something you're part way through: its art and logo, how far you got, and what's left. */
internal fun WatchActivity.bindResume(h: TileHolder, item: ResumeStore.Item) {
    val name = item.series ?: item.title
    h.label.text = name.replace(YEAR_TAG, "")
    h.about.text = resumeLine(item)
    val part = if (item.kind == "live" || item.durSec <= 0) -1f else item.posSec.toFloat() / item.durSec
    h.tile.progress = if (part > 0f) part else -1f
    h.tile.badge = if (item.kind == "episode" && item.posSec == 0) "New Episode" else null
    h.root.contentDescription = "Continue ${item.title}"
    dressResume(this, h, item) { !isDestroyed }
    h.root.setOnClickListener { openResume(item) }
    // Hold OK: take it off the row (or start it again).
    h.root.setOnLongClickListener { resumeOptions(item); true }
    tileFocus(h) { showResumeHero(item, h.about.text.toString()) }
}

/** The picture and logo on a Continue Watching card, here and in the player: found once, then remembered. */
internal fun dressResume(c: Context, h: TileHolder, item: ResumeStore.Item, alive: () -> Boolean) {
    if (item.kind == "live") { TileArt.load(h.tile, Film(item.title, item.image, null, null)); return }
    val name = item.series ?: item.title
    val mine = h.root.contentDescription
    // The show's wide artwork (the box's own picture is often a tall cover).
    val saved = Prefs.string(c, "rart_$name")
    val imdb = Prefs.string(c, "rid_$name")
    fun dress(t: WatchCatalog.Title?) = TileArt.load(h.tile, Film(name, t?.backdrop ?: saved, item.image ?: t?.poster, t?.imdbId ?: imdb), raised = item.posSec > 0 && item.durSec > 0)
    if (resumeTitles.containsKey(name)) { dress(resumeTitles[name]); return }
    // Known from last time: its picture straight away, without asking again first.
    if (imdb != null) dress(null) else { h.tile.want = "find|$name"; h.tile.show(null, false) }
    findResumeTitle(c, name, item.kind) { t ->
        if (!alive()) return@findResumeTitle
        t?.imdbId?.let { if (it != imdb) Prefs.setString(c, "rid_$name", it) }
        (t?.backdrop ?: t?.poster)?.let { if (it != saved) Prefs.setString(c, "rart_$name", it) }
        if (h.root.contentDescription == mine) dress(t)
    }
}

/** A row of what you're part way through. */
internal fun WatchActivity.resumeRow(key: String, title: String, items: List<ResumeStore.Item>): Row {
    val r = row(key, title)
    r.list.adapter = CardAdapter(items, { p -> filmTile(p, always = true) }) { h, item -> bindResume(h as TileHolder, item) }
    return r
}

/** The film or show behind a Continue Watching card (for its artwork and story), looked up once. */
internal val resumeTitles = HashMap<String, WatchCatalog.Title?>()
internal fun WatchActivity.resumeTitle(name: String, kind: String, done: (WatchCatalog.Title?) -> Unit) =
    findResumeTitle(this, name, kind) { if (!isDestroyed) done(it) }

/** The same, for the home screen's big picture too. */
internal fun findResumeTitle(c: android.content.Context, name: String, kind: String, done: (WatchCatalog.Title?) -> Unit) {
    if (resumeTitles.containsKey(name)) return done(resumeTitles[name])
    // "A Christmas Carol (1951)": search the plain name, and prefer that year when there are several.
    val year = Regex("\\b(19|20)\\d{2}\\b").find(name)?.value?.toIntOrNull() ?: 0
    val key = TiviTuner.vodKey(name).replace(Regex(" (19|20)\\d{2}$"), "")
    WatchCatalog.titles(c, search = key, first = 8, types = listOf(if (kind == "episode") "SHOW" else "MOVIE")) { l ->
        val same = l.orEmpty().filter { TiviTuner.vodKey(it.name) == key }
        val t = same.firstOrNull { year > 0 && Math.abs(it.year - year) <= 1 && (it.backdrop ?: it.poster) != null }
            ?: same.firstOrNull { (it.backdrop ?: it.poster) != null } ?: same.firstOrNull()
        if (l != null) resumeTitles[name] = t
        done(t)
    }
}

internal fun WatchActivity.showResumeHero(item: ResumeStore.Item, line: String) {
    val name = item.series ?: item.title
    val t = resumeTitles[name]
    if (item.kind != "live" && AvBadges.get(this, name) == null)
        AvBadges.fetch(this, name, t?.year ?: 0, item.series != null) { if (heroTitle.text.toString() == name.replace(YEAR_TAG, "")) heroMeta.text = AvBadges.withBadges(this, line, name) }
    setHero(false) {
        if (onStage) return@setHero
        eyebrow.text = ""
        heroTitle.text = name.replace(YEAR_TAG, "")
        heroMeta.text = if (item.kind == "live") line else AvBadges.withBadges(this, line, name)
        heroText.text = t?.description.orEmpty()
        heroWhere.text = "Press OK to carry on"
        setHeroImage(t?.backdrop ?: Prefs.string(this, "rart_$name") ?: item.image ?: t?.poster)
    }
}

internal fun WatchActivity.resumeOptions(item: ResumeStore.Item) {
    val rowName = if (item.kind == "live") "Recently Watched" else "Continue Watching"
    val d = GlassDialog(this).title(item.title)
    if (item.kind != "live") {
        val name = item.series ?: item.title
        val t = resumeTitles[name]
        d.picture(Film(name, t?.backdrop ?: Prefs.string(this, "rart_$name"), item.image ?: t?.poster, t?.imdbId ?: Prefs.string(this, "rid_$name")),
            if (item.durSec > 0 && item.posSec > 0) item.posSec / item.durSec.toFloat() else -1f)
        d.message((if (item.kind == "episode") "Season ${item.season}, Episode ${item.episode}  ·  " else "") + if (item.posSec > 0) GlassDialog.soFar(item.posSec, item.durSec) else "Not started")
    }
    if (item.kind != "live" && item.posSec > 0) d.button("Resume", GlassDialog.Style.BOLD) { openResume(item) }
    if (item.kind != "live" && item.posSec > 0) d.button("Start from Beginning") {
        Prefs.setInt(this, WatchHistory.posKey(this, item.url), 0)
        openResume(item.copy(posSec = 0))
    }
    // An episode: its show's page (every season and episode), not just the one you were up to.
    item.series?.takeIf { item.kind == "episode" && it.isNotBlank() }?.let { show ->
        d.button("Go to Show") {
            startActivity(Intent(this, EpisodesActivity::class.java)
                .putExtra(EpisodesActivity.EXTRA_NAME, show)
                .putExtra(EpisodesActivity.EXTRA_IMAGE, Prefs.string(this, "rart_$show") ?: item.image))
        }
    }
    d.button("Remove from $rowName", GlassDialog.Style.DESTRUCTIVE) {
        ResumeStore.remove(this, item.key)
        if (item.kind != "live") Prefs.setInt(this, WatchHistory.posKey(this, item.url), 0)
        refreshResumeRow()
        GlassUi.toast(this, "Removed from $rowName")
    }
    d.button("Cancel").show()
}

internal fun WatchActivity.openResume(it: ResumeStore.Item) {
    val app = applicationContext
    when (it.kind) {
        "live" -> PlayerActivity.play(this, Xtream.liveUrl(app, it.liveId), it.title, live = true, eyebrow = "LIVE",
            alt = Xtream.liveUrl(app, it.liveId, hls = true), liveId = it.liveId)
        "film" -> PlayerActivity.play(this, Xtream.current(app, it.url), it.title, live = false, eyebrow = "FILM", image = it.image)
        else -> {
            val name = it.series ?: it.title
            // Rebuild the episode list so the next episode can follow on.
            Bg.run {
                val eps = try { Xtream.seriesEpisodes(app, name, 0)?.second } catch (e: Exception) { null }.orEmpty()
                val ep = eps.firstOrNull { e -> e.season == it.season && e.number == it.episode }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    if (ep != null) { lastEpisodes = eps; playEpisodeNamed(name, it.image, ep) }
                    else PlayerActivity.play(this, it.url, name, live = false, subtitle = "Season ${it.season}, Episode ${it.episode}", eyebrow = "SERIES",
                        series = name, image = it.image, season = it.season, episode = it.episode)
                }
            }
        }
    }
}

/** The row at the top of Home, Films, Shows and Live TV: click to carry on where you left off. */
internal fun WatchActivity.refreshResumeRow() {
    val old = findRow("resume")
    val items = if (tab == "home") ResumeStore.forTab(this, tab) else emptyList()
    val was = old?.getTag(R.id.card_info) as? List<*>
    if (old != null && was == items) return                      // nothing's changed: leave it be
    // On one of its cards: stay on that film, which has probably moved to the front by now.
    val line = (old as? ViewGroup)?.let { r -> (0 until r.childCount).map { r.getChildAt(it) }.firstOrNull { it is RecyclerView } as? RecyclerView }
    val spot = line?.focusedChild?.let { line.getChildAdapterPosition(it) } ?: -1
    old?.let { rows.removeView(it) }
    if (items.isEmpty()) return
    val r = resumeRow("resume", "Continue Watching", items)
    r.view.setTag(R.id.card_info, items)
    rows.addView(r.view, 0)
    if (spot < 0) return
    val key = (was?.getOrNull(spot) as? ResumeStore.Item)?.key
    val at = items.indexOfFirst { it.key == key }.takeIf { it >= 0 } ?: spot.coerceAtMost(items.size - 1)
    r.list.scrollToPosition(at)
    fun land(tries: Int) {
        if (isDestroyed || !r.view.isAttachedToWindow || detail != null || popMenu != null) return
        val card = r.list.findViewHolderForAdapterPosition(at)?.itemView
        if (card != null) card.requestFocus() else if (tries > 0) r.list.postDelayed({ land(tries - 1) }, 30)
    }
    r.list.post { land(10) }
}

internal fun WatchActivity.findRow(key: String): View? = (0 until rows.childCount).map { rows.getChildAt(it) }.firstOrNull { it.tag == key }

internal fun WatchActivity.rowOf(v: View): View? {
    var p: Any? = v.parent
    var last: View = v
    while (p is View) {
        if (p === rows) return last
        last = p
        p = p.parent
    }
    return null
}

internal fun WatchActivity.firstItem(): View? {
    for (i in 0 until rows.childCount) {
        val r = rows.getChildAt(i) as? ViewGroup ?: continue
        if (r.getTag(R.id.blur_radius) == "guide") return r.getChildAt(1)
        val list = (0 until r.childCount).map { r.getChildAt(it) }.firstOrNull { it is RecyclerView } as? RecyclerView ?: continue
        list.getChildAt(0)?.let { return it }
    }
    return null
}
