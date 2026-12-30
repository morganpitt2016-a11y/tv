package com.morgan.minimallauncher

import com.morgan.minimallauncher.WatchActivity.CardAdapter
import com.morgan.minimallauncher.WatchActivity.RowScroll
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

/**
 * A film's or show's own page, Apple TV style: its picture filling the screen, the real logo, the story and the buttons at
 * the bottom left, then the cast's faces and more like it. [back]: returning to it from a film you opened on it.
 */
internal fun WatchActivity.openDetail(t: WatchCatalog.Title, from: View?, back: Boolean = false) {
    // Subtitles on for this title: their speech engine loads while you read about it, once the page has settled.
    handler.postDelayed({ if (!isDestroyed && detail != null) PlayerActivity.warmSubtitles(this, t.name) }, 1_200)
    // A Dodgy Box title not loaded yet (e.g. from "More Like This"): fetch its details first.
    LibraryPick.of(t.id)?.takeIf { it.detail == null }?.let { p -> return openLibraryPage(p.vod, p.series) }
    // The film's genres, for the lights' pace when it plays.
    if (t.genres.isNotEmpty()) Prefs.setString(this, ResumeStore.keyOf("genres", t.name), t.genres.joinToString(","))
    val c = this
    val show = t.type == "SHOW"
    if (Xtream.isSetUp(this) && show) Xtream.prefetchSeries(applicationContext, t.name, t.year)   // so the episode list is ready when you press Watch
    val before = detailFilm
    if (detail == null) { detailReturn = from; detailTrail.clear() } else if (!back && before != null) detailTrail.add(before)
    detail?.let { root.removeView(it) }
    stopTrailer()
    detailFilm = t
    detailLow = false
    detailRows.clear()

    val page = FrameLayout(c).apply { isClickable = true; alpha = 0f; clipChildren = false }
    val head = FilmHead(c, root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels)
    val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(0, 0, 0, dp(c, 60f)) }
    col.addView(head.view, LinearLayout.LayoutParams(-1, -2))
    val sv = RowScroll(c).apply {
        isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
        clipChildren = false; clipToPadding = false
        addView(col)
        words = head.view
    }
    page.addView(sv, FrameLayout.LayoutParams(-1, -1))
    detail = page
    detailScroll = sv
    root.addView(page, FrameLayout.LayoutParams(-1, -1))
    page.animate().alpha(1f).setDuration(280).start()
    heroUrl = null

    // The year is on the line below: "Union County (2026)" doesn't need it twice.
    head.title(if (t.year > 0) t.name.replace(Regex("\\s*[(\\[](19|20)\\d\\d[)\\]]\\s*$"), "").ifBlank { t.name } else t.name)
    head.story(t.description)
    val main = t.bestOffer ?: t.offers.firstOrNull()
    var known: WatchCatalog.Detail? = null
    fun facts() {
        val line = android.text.SpannableStringBuilder(main?.provider?.takeIf { it.installed != null }?.displayName?.plus("  ·  ").orEmpty()).append(metaLine(t, known))
        head.facts.text = AvBadges.withBadges(this, line, t.name)
    }
    facts()
    // Its real logo comes with its picture; if that's slow, its name shows meanwhile.
    var dressed = false
    showFilmPicture(t) { logo -> dressed = true; if (detail === page) head.logo(logo) }
    handler.postDelayed({ if (!dressed && detail === page) head.logo(null) }, 1_500)
    // The browse screen fades away underneath, so nothing shows through.
    layoutPage(240)

    // Play (through Dodgy Box, or the app that has it), the trailer, every other way to watch, My List.
    fun started() = !show && ResumeStore.all(this).any { it.kind == "film" && it.posSec > 30 && ResumeStore.keyOf("film", it.title) == ResumeStore.keyOf("film", t.name) }
    fun playLabel() = when {
        !plays(t) -> "Ways to Watch"
        show && Xtream.isSetUp(this) && !Xtream.isExpired(this) -> "Episodes"
        started() -> "Resume"
        else -> "Play"
    }
    val play = head.pill(playLabel(), R.drawable.ic_lucide_play, main = true) { playTitle(t) }
    val trailer = head.pill("Trailer") {}
    trailer.view.visibility = View.GONE
    if (plays(t)) head.pill("Ways to Watch") { moreWays(t) }
    lateinit var list: ImageView
    list = head.round(R.drawable.ic_lucide_plus, "Add to My List") {
        val on = WatchCatalog.toggleMyList(c, t)
        list.inList(on)
        GlassUi.toast(this, if (on) "Added to My List" else "Removed from My List")
    }
    list.inList(WatchCatalog.inMyList(c, t))
    if (Xtream.isSetUp(c)) {
        val app = applicationContext
        Bg.run {
            val there = DodgyAlerts.available(app, t.name, t.year, t.type)
            runOnUiThread {
                if (there || isDestroyed || detail !== page) return@runOnUiThread
                lateinit var remind: FilmHead.Pill
                remind = head.pill(if (DodgyAlerts.has(c, t)) "Reminder Set" else "Remind Me", R.drawable.ic_lucide_clock) {
                    remind.label = if (DodgyAlerts.toggle(c, t)) "Reminder Set" else "Remind Me"
                }
            }
        }
    }
    detailPlay = play.view
    detailFresh = { if (detail === page) { play.label = playLabel(); list.inList(WatchCatalog.inMyList(c, t)) } }

    // The cast, then more like it (each appears when it's known).
    fun addRow(key: String, title: String, height: Float, adapter: RecyclerView.Adapter<*>, first: Boolean) {
        if (detail !== page) return
        val (box, line) = tileRow(c, key, title, height)
        line.adapter = adapter
        col.addView(box, if (first) 1 else col.childCount, LinearLayout.LayoutParams(-1, -2))
        detailRows.add(if (first) 0 else detailRows.size, WatchActivity.Row(box, line))
        box.alpha = 0f; box.animate().alpha(1f).setDuration(300).start()
    }
    fun cast(people: List<WatchCatalog.Person>) {
        if (people.isNotEmpty()) addRow("cast", "Cast & Crew", CAST_ROW, CastAdapter(people) { openPerson(it) }, first = true)
    }
    fun alike(all: List<WatchCatalog.Title>) {
        // (A title opened from the Dodgy Box library is on a children's shelf already, and so are its neighbours.)
        val l = if (Kids.isOn(this)) all.filter { x -> LibraryPick.of(x.id) != null || x.genres.any { g -> Kids.isKidsCategory(g) } } else all
        if (l.isNotEmpty()) addRow("more", "More Like This", TILE_ROW, CardAdapter(l, { p -> filmTile(p) }) { h, x -> bindFilm(h as TileHolder, x) }, first = false)
    }

    play.view.requestFocus()
    // 4K / Dolby / 5.1 from the server, if we don't know them yet.
    AvBadges.fetch(this, t.name, t.year, show) { if (detail === page) facts() }
    fun trailerFor(d: WatchCatalog.Detail, of: WatchCatalog.Title) = WatchCatalog.trailer(this, of, d) { id ->
        if (id == null || detail !== page) return@trailer
        trailer.view.visibility = View.VISIBLE
        trailer.view.setOnClickListener { WatchCatalog.playTrailer(this, id) }
    }
    val pick = LibraryPick.of(t.id)
    if (pick == null) WatchCatalog.detail(this, t) { d ->
        if (detail !== page || d == null) return@detail
        known = d; facts()
        trailerFor(d, t)
        cast(d.people)
        alike(d.similar)
    } else {
        // From the Dodgy Box library: its own details, with the official picture, logo and cast photos when the guide knows it.
        val d = pick.detail
        if (d != null) {
            known = d; facts()
            alike(d.similar)
            val names = d.cast.map { WatchCatalog.Person(it, "") } + d.directors.map { WatchCatalog.Person(it, "Director") }
            resumeTitle(t.name, if (show) "episode" else "film") { m ->
                if (detail !== page) return@resumeTitle
                trailerFor(d, m ?: t)
                if (m == null || t.year > 0 && m.year > 0 && Math.abs(m.year - t.year) > 1) return@resumeTitle cast(names)
                showFilmPicture(t.copy(backdrop = m.backdrop ?: t.backdrop, imdbId = m.imdbId).also { detailFilm = it }) { logo -> if (detail === page && logo != null) head.logo(logo) }
                if (t.description.isBlank()) head.story(m.description)
                WatchCatalog.detail(this, m) { o -> if (detail === page) cast(o?.people?.ifEmpty { null } ?: names) }
            }
        }
    }
}

/** The remote's arrows on a film's page: down to the first face or film on screen, back up to the button you'd press. True = dealt with. */
internal fun WatchActivity.detailKey(event: KeyEvent): Boolean {
    if (detail == null || popMenu != null || event.action != KeyEvent.ACTION_DOWN) return false
    val step = when (event.keyCode) { KeyEvent.KEYCODE_DPAD_DOWN -> 1; KeyEvent.KEYCODE_DPAD_UP -> -1; else -> return false }
    val f = currentFocus ?: return false
    val at = detailRows.indexOfFirst { f.isIn(it.view) }
    if (at < 0 && step < 0) return true                  // already at the top
    val next = at + step
    if (next < 0) { detailPlay?.requestFocus(); return true }
    detailRows.getOrNull(next)?.let { r -> firstTile(r.list)?.requestFocus() }
    return true
}

/**
 * Play a film or show from the provider directly (signed in), or through TiviMate's
 * search otherwise. Shows offer their episodes to choose from.
 */
/**
 * While Dodgy Box is searched: a glass card with the title's poster, "Finding ..." and a shimmering
 * placeholder, so it's obvious something is happening. Back stops it, and no other button does anything meanwhile. Returns
 * a function that removes it and says whether it was still wanted (false: Back was pressed, so start nothing).
 */
internal fun WatchActivity.showFinding(t: WatchCatalog.Title): () -> Boolean {
    val c = this
    val overlay = FrameLayout(c).apply { setBackgroundColor(0x99000000.toInt()); isClickable = true; alpha = 0f }
    val card = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GlassUi.sheet(c, 24f)
        setPadding(dp(c, 22f), dp(c, 22f), dp(c, 30f), dp(c, 22f))
    }
    val poster = ImageView(c).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = GradientDrawable().apply { cornerRadius = dp(c, 12f).toFloat(); setColor(0xFF2A2A2F.toInt()) }
        clipToOutline = true; outlineProvider = ViewOutlineProvider.BACKGROUND
    }
    ImageLoader.load(poster, t.poster, ImageLoader.CARD)
    card.addView(poster, LinearLayout.LayoutParams(dp(c, 104f), dp(c, 156f)))
    val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    col.addView(GlassUi.text(c, "Dodgy Box", 12f, R.font.inter_semibold, 0x99FFFFFF.toInt()))
    col.addView(GlassUi.text(c, "Finding ${t.name}", 21f, R.font.inter_semibold).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
        LinearLayout.LayoutParams(dp(c, 360f), -2).apply { topMargin = dp(c, 6f) })
    col.addView(GlassUi.text(c, if (t.type == "SHOW") "Pirating tf out of this series rn…" else "Pirating tf out of this movie rn…", 13f, R.font.inter_medium, 0xB3FFFFFF.toInt()),
        LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 6f) })
    // Placeholder lines that shimmer while it works.
    val bars = listOf(300f, 240f, 270f).map { w ->
        View(c).apply { background = GradientDrawable().apply { cornerRadius = dp(c, 6f).toFloat(); setColor(0x33FFFFFF) } }.also {
            col.addView(it, LinearLayout.LayoutParams(dp(c, w), dp(c, 12f)).apply { topMargin = dp(c, 14f) })
        }
    }
    card.addView(col, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 22f) })
    overlay.addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    overlay.animate().alpha(1f).setDuration(160).start()
    card.scaleX = 0.96f; card.scaleY = 0.96f
    card.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(DecelerateInterpolator(2f)).start()
    val shimmer = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 900; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
        addUpdateListener { a -> val f = a.animatedValue as Float; bars.forEachIndexed { i, b -> b.alpha = 0.35f + 0.65f * ((f + i * 0.25f) % 1f) } }
        start()
    }
    var gone = false
    val close = {
        val was = !gone
        if (was) {
            gone = true
            finding = null
            shimmer.cancel()
            overlay.animate().alpha(0f).setDuration(160).withEndAction { root.removeView(overlay) }.start()
        }
        was
    }
    finding?.invoke()
    finding = close
    return close
}

internal fun WatchActivity.watchOnDodgyBox(t: WatchCatalog.Title) {
    val show = t.type == "SHOW"
    if (!Xtream.isSetUp(this)) {
        val last = if (show) WatchHistory.last(this, t.name) else null
        if (!show && WatchHistory.playedFilm(this, t.name)) {
            // Seen (some of) it before: TiviMate remembers how far, so the choice is just continue or restart.
            GlassDialog(this).title(t.name).picture(Film(t)).message("You've watched part of this before.")
                .button("Continue", GlassDialog.Style.BOLD) { TiviTuner.playVod(this, t.name, t.year, show) }
                .button("Start from Beginning") { TiviTuner.playVod(this, t.name, t.year, show, fromStart = true) }
                .button("Cancel").show()
            return
        }
        if (last == null) { TiviTuner.playVod(this, t.name, t.year, show); return }
        // Watched before: pick up where you were, move on, or start again - TiviMate alone starts at episode one.
        fun go(s: Int, e: Int) { TiviTuner.playVod(this, t.name, t.year, show, episode = s to e) }
        GlassDialog(this).title(t.name).picture(Film(t)).message("You last watched S${last.season} E${last.episode}.")
            .button("Continue S${last.season} E${last.episode}", GlassDialog.Style.BOLD) { go(last.season, last.episode) }
            .button("Next episode · S${last.season} E${last.episode + 1}") { go(last.season, last.episode + 1) }
            .button("Start from Beginning") { go(1, 1) }
            .button("Choose in TiviMate") { TiviTuner.playVod(this, t.name, t.year, show) }
            .button("Cancel").show()
        return
    }
    val app = applicationContext
    // Opened from the Dodgy Box library: play exactly that one.
    LibraryPick.of(t.id)?.let { p ->
        p.vod?.let { return playFilm(t, Xtream.vodUrl(app, it)) }
        p.series?.let { sr ->
            val done = showFinding(t)
            Bg.run {
                val eps = try { Xtream.episodes(app, sr) } catch (e: Exception) { emptyList() }
                runOnUiThread {
                    if (!done() || isDestroyed) return@runOnUiThread
                    if (eps.isEmpty()) GlassUi.toast(this, "${t.name} has no episodes on Dodgy Box right now") else chooseEpisode(t, eps)
                }
            }
            return
        }
    }
    val dismiss = showFinding(t)
    Bg.run {
        var film: Xtream.Vod? = null
        var series: Xtream.Series? = null
        var episodes: List<Xtream.Episode> = emptyList()
        val t0 = Perf.now()
        try {
            if (show) { Xtream.seriesEpisodes(app, t.name, t.year)?.let { (sr, eps) -> series = sr; episodes = eps } }
            else film = Xtream.findVod(app, t.name, t.year)
        } catch (e: Exception) {}
        Perf.note("Dodgy Box: found ${t.name}", t0)
        runOnUiThread {
            if (!dismiss() || isDestroyed) return@runOnUiThread
            val f = film
            when {
                f != null -> playFilm(t, Xtream.vodUrl(app, f))
                series != null && episodes.isNotEmpty() -> chooseEpisode(t, episodes)
                else -> moreWays(t, "${t.name} isn’t on Dodgy Box.")
            }
        }
    }
}

internal fun WatchActivity.playFilm(t: WatchCatalog.Title, url: String) {
    fun go(fromStart: Boolean) {
        if (fromStart) WatchHistory.forget(applicationContext, url)
        PlayerActivity.play(this, url, t.name, live = false, subtitle = t.year.takeIf { it > 0 }?.toString(), eyebrow = "FILM", fromStart = fromStart, image = t.backdrop ?: t.poster)
    }
    val at = WatchHistory.seconds(this, url)
    Xtream.preResolve(url)            // the stream's connection gets ready while you choose
    PlayerActivity.warmSubtitles(this, t.name)
    if (at <= 30) return go(false)
    // Apple TV style: the film's picture, how far in you are, and the two choices (Back closes it).
    val whole = ResumeStore.all(this).firstOrNull { it.url == url }?.durSec ?: 0
    GlassDialog(this).title(t.name).picture(Film(t), if (whole > at) at / whole.toFloat() else -1f).message(GlassDialog.soFar(at, whole))
        .button("Resume", GlassDialog.Style.BOLD) { go(false) }
        .button("Start from Beginning") { go(true) }
        .show()
}

internal fun WatchActivity.playEpisode(t: WatchCatalog.Title, e: Xtream.Episode, fromStart: Boolean = false) =
    playEpisodeNamed(t.name, t.backdrop ?: t.poster, e, fromStart)

internal fun WatchActivity.playEpisodeNamed(name: String, image: String?, e: Xtream.Episode, fromStart: Boolean = false) {
    val app = applicationContext
    val url = Xtream.episodeUrl(app, e)
    if (fromStart) WatchHistory.forget(app, url)
    WatchHistory.record(app, name, e.season, e.number)
    val all = lastEpisodes.takeIf { l -> l.any { it.id == e.id } } ?: listOf(e)
    val rest = all.dropWhile { it.id != e.id }.drop(1).map { Triple(Xtream.episodeUrl(app, it), it.season, it.number) }
    PlayerActivity.play(this, url, name, live = false, subtitle = "Season ${e.season}, Episode ${e.number}", eyebrow = "SERIES",
        fromStart = fromStart, series = name, queue = rest, image = image, season = e.season, episode = e.number)
}

/** A Dodgy Box show: its full-screen page (Play / Resume, seasons, episodes) - like Apple TV. */
internal fun WatchActivity.chooseEpisode(t: WatchCatalog.Title, episodes: List<Xtream.Episode>) {
    lastEpisodes = episodes.sortedWith(compareBy({ it.season }, { it.number }))
    episodeList(t, lastEpisodes)
}

/** The episode chooser: a full page with each episode's picture, name, description and length. */
internal fun WatchActivity.episodeList(t: WatchCatalog.Title, episodes: List<Xtream.Episode>) {
    lastEpisodes = episodes
    startActivity(Intent(this, EpisodesActivity::class.java)
        .putExtra(EpisodesActivity.EXTRA_NAME, t.name).putExtra(EpisodesActivity.EXTRA_IMAGE, t.backdrop ?: t.poster))
}

/** Inside a film's page: glide down to the row you're on, or back up to the buttons. */
internal fun WatchActivity.detailFocusMoved(v: View) {
    val sv = detailScroll ?: return
    val row = detailRows.firstOrNull { v.isIn(it.view) }
    if ((row != null) != detailLow) { detailLow = row != null; layoutPage() }
    sv.smoothScrollTo(0, if (row != null) (row.view.top - dp(this, ROWS_TOP)).coerceAtLeast(0) else 0)
}

internal fun WatchActivity.closeDetail() {
    val page = detail ?: return
    detail = null
    detailScroll = null
    detailFilm = null; detailPlay = null; detailFresh = null
    detailArt = null; detailDusk = null; detailPlain = false; detailLow = false
    detailRows.clear(); detailTrail.clear()
    page.animate().alpha(0f).setDuration(200).withEndAction { root.removeView(page) }.start()
    heroUrl = null
    restorePicture()
    layoutPage(280)
    // Something may have been watched from the page: bring Continue Watching and My List up to date.
    if (rows.childCount > 0) { if (tab == "home") refreshPersonalRows(); refreshResumeRow() }
    detailReturn?.takeIf { it.isAttachedToWindow }?.requestFocus() ?: firstItem()?.requestFocus()
    detailReturn = null
}

internal fun Context.metaLine(t: WatchCatalog.Title, d: WatchCatalog.Detail?, episodes: String? = null): CharSequence {
    val parts = listOfNotNull(
        t.year.takeIf { it > 0 }?.toString(),
        episodes ?: d?.seasons?.takeIf { it > 0 }?.let { if (it == 1) "1 Season" else "$it Seasons" },
        d?.age?.takeIf { it.isNotBlank() }?.let { "\u0000$it" },          // the age rating, in a box like tvOS
        d?.runtime?.takeIf { it > 0 }?.let { if (it >= 60 && t.type == "MOVIE") "${it / 60}h ${it % 60}m" else "$it min" },
        t.imdb?.let { "IMDb %.1f".format(it) },
        t.genres.take(if (episodes == null) 3 else 2).joinToString(", ").ifEmpty { null },
    )
    val b = android.text.SpannableStringBuilder()
    parts.forEachIndexed { i, p ->
        if (i > 0) b.append("  ·  ")
        if (p.startsWith("\u0000")) {
            val start = b.length; b.append(p.substring(1))
            b.setSpan(AvBadges.Box(resources.displayMetrics.density), start, b.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else b.append(p)
    }
    return b
}

/** Every other way to watch: each service that has it (included, rent, buy or not installed), then Google TV. */
internal fun WatchActivity.moreWays(t: WatchCatalog.Title, note: String? = null) {
    val d = GlassDialog(this).title(t.name).picture(Film(t))
    d.message((note?.let { "$it\n\n" } ?: "") + if (t.offers.isEmpty()) "No streaming service has ${t.name} in the UK right now." else "Ways to Watch")
    // What you can watch now comes first: on an app you have and included, then free, then rent or buy, then apps to get.
    val order = listOf("FLATRATE", "FREE", "ADS", "RENT", "BUY")
    val best = t.offers.sortedBy { (if (it.provider.installed == null) 10 else 0) + (order.indexOf(it.kind).takeIf { i -> i >= 0 } ?: 5) }
    for (o in best.distinctBy { WatchCatalog.plainName(it.provider.displayName) }.take(6)) {
        val how = when {
            o.provider.installed == null -> "Get the app"
            o.kind == "FLATRATE" -> "Included"
            o.kind == "FREE" || o.kind == "ADS" -> "Free"
            o.kind == "RENT" -> "Rent"
            o.kind == "BUY" -> "Buy"
            else -> "Available"
        }
        d.button("${o.provider.displayName}  ·  $how") { useOffer(t, o) }
    }
    d.button("Cancel").show()
}

/** Watch / rent / buy, or offer to install the app. */
internal fun WatchActivity.useOffer(t: WatchCatalog.Title, o: WatchCatalog.Offer) {
    if (o.provider.installed != null) { WatchCatalog.open(this, t, o); return }
    GlassDialog(this).title("Get ${o.provider.displayName}")
        .message("${t.name} is on ${o.provider.displayName}, which isn’t installed on this TV yet.")
        .button("Get the App", GlassDialog.Style.BOLD) { WatchCatalog.getApp(this, o.provider) }
        .button("Cancel")
        .show()
}

internal fun WatchActivity.offerChip(t: WatchCatalog.Title, o: WatchCatalog.Offer): View {
    val c = this
    val chip = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = GlassUi.rowBackground(c, 12f, 0x1FFFFFFF)
        setPadding(dp(c, 6f), 0, dp(c, 14f), 0)
        isFocusable = true; isClickable = true
        contentDescription = o.provider.displayName
        setOnClickListener { useOffer(t, o) }
    }
    val icon = ImageView(c).apply {
        background = GradientDrawable().apply { cornerRadius = dp(c, 8f).toFloat(); setColor(0x33FFFFFF) }
        clipToOutline = true
        outlineProvider = ViewOutlineProvider.BACKGROUND
    }
    ImageLoader.load(icon, o.provider.icon, ImageLoader.ICON)
    chip.addView(icon, LinearLayout.LayoutParams(dp(c, 32f), dp(c, 32f)))
    val text = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
    text.addView(GlassUi.rowText(c, o.provider.displayName, 12f, R.font.inter_semibold, GlassUi.primaryText()))
    text.addView(GlassUi.rowText(c, when {
        o.provider.installed == null -> "Not installed"
        o.kind == "FLATRATE" -> "Included"
        o.kind == "FREE" || o.kind == "ADS" -> "Free"
        o.kind == "RENT" -> "Rent"
        o.kind == "BUY" -> "Buy"
        else -> "Available"
    }, 10f, R.font.inter_medium, GlassUi.secondaryText()), lp(1f))
    chip.addView(text, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 9f) })
    GlassUi.focusLift(chip, 1.05f)
    return chip
}

internal fun WatchActivity.pillButton(label: String, primary: Boolean = false, onClick: () -> Unit): View {
    val c = this
    return GlassUi.rowText(c, label, 13.5f, R.font.inter_semibold, GlassUi.primaryText()).apply {
        isDuplicateParentStateEnabled = false
        gravity = Gravity.CENTER
        setPadding(dp(c, 20f), 0, dp(c, 20f), 0)
        background = GlassUi.rowBackground(c, 20f, if (primary) 0x40FFFFFF else 0x1FFFFFFF)
        isFocusable = true; isClickable = true
        setOnClickListener { onClick() }
        GlassUi.focusLift(this, 1.05f)
    }
}
