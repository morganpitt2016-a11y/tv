package com.morgan.minimallauncher

import com.morgan.minimallauncher.WatchActivity.Row
import com.morgan.minimallauncher.WatchActivity.Holder
import com.morgan.minimallauncher.WatchActivity.CardAdapter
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

// ---------- Dodgy Box library (everything here really plays) ----------

internal fun WatchActivity.libTitle(name: String, type: String, image: String?) = WatchCatalog.Title(
    "dodgy:$type:${TextMatch.vodKey(name)}", type, Xtream.clean(name),
    Regex("\\b(19|20)\\d{2}\\b").find(name)?.value?.toIntOrNull() ?: 0, image, image, "", null, emptyList(), emptyList())

/**
 * The Dodgy Box film or show behind each details page opened from the library, so Play plays exactly that one
 * (not a search by name), plus its details and "More Like This".
 */
internal object LibraryPick {
    class Pick(val vod: Xtream.Vod?, val series: Xtream.Series?) { @Volatile var detail: WatchCatalog.Detail? = null }
    private val picks = java.util.concurrent.ConcurrentHashMap<String, Pick>()
    fun remember(id: String, v: Xtream.Vod?, s: Xtream.Series?) = picks.getOrPut(id) { Pick(v, s) }
    fun of(id: String): Pick? = picks[id]
}

internal fun WatchActivity.openLibraryFilm(v: Xtream.Vod) = openLibraryPage(v, null)
internal fun WatchActivity.openLibrarySeries(s: Xtream.Series) = openLibraryPage(null, s)

/** A film or show from Dodgy Box: its own page first (picture, story, cast, more like it), with Play on it. */
internal fun WatchActivity.openLibraryPage(v: Xtream.Vod?, s: Xtream.Series?) {
    if (Xtream.isExpired(this)) { Xtream.showExpired(this); return }
    val base = if (v != null) libTitle(v.name, "MOVIE", v.icon).copy(id = "dodgy:MOVIE:#${v.id}")
               else libTitle(s!!.name, "SHOW", s.cover).copy(id = "dodgy:SHOW:#${s.id}")
    val pick = LibraryPick.remember(base.id, v, s)
    val from = currentFocus
    val dismiss = showFinding(base)
    val app = applicationContext
    Bg.run {
        val info = try { Xtream.info(app, v?.id, s?.id) } catch (e: Exception) { null }
        // More like it: others from the same Dodgy Box shelf, a different handful for each title.
        val similar = try {
            val rnd = java.util.Random(base.id.hashCode().toLong())
            if (v != null) Xtream.vod(app).filter { it.category == v.category && it.id != v.id }.shuffled(rnd).take(16)
                .map { o -> libTitle(o.name, "MOVIE", o.icon).copy(id = "dodgy:MOVIE:#${o.id}").also { LibraryPick.remember(it.id, o, null) } }
            else Xtream.series(app).filter { it.category == s!!.category && it.id != s.id }.shuffled(rnd).take(16)
                .map { o -> libTitle(o.name, "SHOW", o.cover).copy(id = "dodgy:SHOW:#${o.id}").also { LibraryPick.remember(it.id, null, o) } }
        } catch (e: Exception) { emptyList() }
        pick.detail = WatchCatalog.Detail(runtime = info?.minutes ?: 0, age = info?.age.orEmpty(), seasons = 0,
            cast = info?.cast.orEmpty(), directors = info?.directors.orEmpty(), trailer = info?.trailer, similar = similar)
        runOnUiThread {
            if (!dismiss() || isDestroyed) return@runOnUiThread
            val t = if (info == null) base else base.copy(
                year = base.year.takeIf { it > 0 } ?: info.year,
                backdrop = info.backdrop ?: base.backdrop,
                description = info.plot,
                imdb = info.rating,
                genres = info.genres,
            )
            openDetail(t, from)
        }
    }
}

internal fun WatchActivity.bindVod(h: Holder, v: Xtream.Vod) {
    val name = Xtream.clean(v.name)
    h.label.text = name
    h.root.contentDescription = name
    if (h is TileHolder) { h.tile.waiting = name; dressLibrary(h, name, v.icon, "film") } else ImageLoader.load(h.image, v.icon)
    h.root.setOnClickListener { openLibraryFilm(v) }
    h.root.setOnLongClickListener {
        val t = resumeTitles[name]
        GlassDialog(this).title(name).picture(Film(name, t?.backdrop, v.icon ?: t?.poster, t?.imdbId))
            .button("Watch", GlassDialog.Style.BOLD) { openLibraryFilm(v) }
            .button("Download for Later") { GlassUi.toast(this, Downloads.start(this, Xtream.vodUrl(applicationContext, v), name, image = v.icon)) }
            .button("Cancel").show()
        true
    }
    val rest: () -> Unit = { showPlainHero("DODGY BOX  ·  FILM", name, "OK to watch  ·  hold OK to download for later"); setHeroImage(resumeTitles[name]?.backdrop ?: v.icon) }
    if (h is TileHolder) tileFocus(h, rest) else focusEffect(h.root, rest)
}

internal fun WatchActivity.bindSeries(h: Holder, s: Xtream.Series) {
    val name = Xtream.clean(s.name)
    h.label.text = name
    h.root.contentDescription = name
    if (h is TileHolder) { h.tile.waiting = name; dressLibrary(h, name, s.cover, "episode") } else ImageLoader.load(h.image, s.cover)
    h.root.setOnClickListener { openLibrarySeries(s) }
    val rest: () -> Unit = {
        showPlainHero("DODGY BOX  ·  SERIES", name, "Press OK for the episodes."); setHeroImage(resumeTitles[name]?.backdrop ?: s.cover)
        // Ready for OK, once you've stopped on it (asking for every one passed over sent Dodgy Box a burst of requests).
        val app = applicationContext
        h.root.postDelayed({ if (h.root.isFocused && !isDestroyed) Bg.run { Xtream.episodes(app, s) } }, 600)
    }
    if (h is TileHolder) tileFocus(h, rest) else focusEffect(h.root, rest)
}

/** On a Kids profile: only what's in children's categories (call off the main thread). */
internal fun WatchActivity.kidsFilms(l: List<Xtream.Vod>): List<Xtream.Vod> {
    if (!Kids.isOn(this)) return l
    val names = Xtream.vodCategories(applicationContext)
    return l.filter { Kids.isKidsCategory(names[it.category].orEmpty()) }
}

internal fun WatchActivity.kidsSeries(l: List<Xtream.Series>): List<Xtream.Series> {
    if (!Kids.isOn(this)) return l
    val names = Xtream.seriesCategories(applicationContext)
    return l.filter { Kids.isKidsCategory(names[it.category].orEmpty()) }
}

/** A row of Dodgy Box films or series: wide tiles with official art, or ([posters]) its own covers on its own big page. */
internal fun <T> WatchActivity.libRow(key: String, title: String, items: List<T>, posters: Boolean = false, bind: (Holder, T) -> Unit): Row {
    val r = row(key, title, height = if (posters) 196f else TILE_ROW)
    r.list.adapter = CardAdapter(items, { p -> if (posters) posterCard(p) else filmTile(p) }, bind = bind)
    return r
}

/** "New on Dodgy Box" rows for the Home tab (loaded in the background, then slotted in). */
internal fun WatchActivity.dodgyHomeRows(token: Int) {
    if (!Xtream.isSetUp(this) || Xtream.isExpired(this)) return
    val host = rows
    val app = applicationContext
    Bg.run {
        val films = kidsFilms(try { Xtream.newestFilms(app, if (Kids.isOn(app)) 600 else 30) } catch (e: Exception) { emptyList() }).take(30)
        val shows = kidsSeries(try { Xtream.newestSeries(app, if (Kids.isOn(app)) 600 else 30) } catch (e: Exception) { emptyList() }).take(30)
        runOnUiThread {
            if (containerToken[host] != token || isDestroyed) return@runOnUiThread
            // Just under Your Apps.
            var at = (0 until host.childCount).indexOfFirst { host.getChildAt(it).tag == "apps" }.let { if (it < 0) host.childCount else it + 1 }
            if (films.isNotEmpty()) host.addView(libRow("dodgy_films", "New Films on Dodgy Box", films) { h, v -> bindVod(h, v) }.view, at++)
            if (shows.isNotEmpty()) host.addView(libRow("dodgy_series", "New Series on Dodgy Box", shows) { h, v -> bindSeries(h, v) }.view, at++)
        }
        // War Films: modern missions and true stories like 12 Strong, The Covenant and 13 Hours - only ones Dodgy Box has.
        if (Kids.isOn(app)) return@run
        val war = try { warFilms(app) } catch (e: Exception) { emptyList() }
        runOnUiThread {
            if (containerToken[host] != token || isDestroyed || war.isEmpty()) return@runOnUiThread
            val after = (0 until host.childCount).indexOfFirst { host.getChildAt(it).tag == "dodgy_series" || host.getChildAt(it).tag == "dodgy_films" }
            val at = if (after >= 0) (after until host.childCount).last { val t = host.getChildAt(it).tag; t == "dodgy_series" || t == "dodgy_films" } + 1
                     else (0 until host.childCount).indexOfFirst { host.getChildAt(it).tag == "apps" }.let { if (it < 0) host.childCount else it + 1 }
            host.addView(libRow("war_films", "War Films", war) { h, v -> bindVod(h, v) }.view, at)
        }
    }
}

/** Films in the spirit of 12 Strong, The Covenant and 13 Hours: modern war, special forces, true stories. */
private val WAR_PICKS = listOf(
    "12 Strong" to 2018, "The Covenant" to 2023, "Guy Ritchie's The Covenant" to 2023, "13 Hours: The Secret Soldiers of Benghazi" to 2016, "Lone Survivor" to 2013,
    "American Sniper" to 2014, "Black Hawk Down" to 2001, "The Outpost" to 2020, "Warfare" to 2025, "Kandahar" to 2023,
    "Hacksaw Ridge" to 2016, "Zero Dark Thirty" to 2012, "The Hurt Locker" to 2008, "Act of Valor" to 2012, "Sand Castle" to 2017,
    "Land of Bad" to 2024, "Danger Close" to 2019, "Mosul" to 2019, "Kajaki" to 2014, "Tears of the Sun" to 2003,
    "Behind Enemy Lines" to 2001, "Green Zone" to 2010, "The Kingdom" to 2007, "Body of Lies" to 2008, "Jarhead" to 2005,
    "We Were Soldiers" to 2002, "Fury" to 2014, "Greyhound" to 2020, "Devotion" to 2022, "The Last Full Measure" to 2019,
    "Megan Leavey" to 2017, "Thank You for Your Service" to 2017, "Rescue Dawn" to 2006, "The Wall" to 2017, "Ambush" to 2023,
    "Saving Private Ryan" to 1998, "1917" to 2019, "Dunkirk" to 2017, "Rules of Engagement" to 2000, "Three Kings" to 1999,
    "Restrepo" to 2010, "War Machine" to 2017, "The Kill Team" to 2019, "Operation Mincemeat" to 2021, "Hyena Road" to 2015,
)

/** The War Films row: the picks Dodgy Box has (ones you haven't seen first), then its own war shelf. Off the main thread. */
internal fun warFilms(c: Context): List<Xtream.Vod> {
    val picks = WAR_PICKS.mapNotNull { (name, year) -> (Xtream.findVod(c, name, year) ?: name.takeIf { ':' in it }?.let { Xtream.findVod(c, it.substringBefore(':'), year) }) }
    val seen = picks.filter { WatchHistory.playedFilm(c, Xtream.clean(it.name)) || WatchHistory.playedFilm(c, it.name) }
    val shelf = try {
        val cats = Xtream.vodCategories(c).filterValues { n -> Regex("\\b(war|military|army)\\b", RegexOption.IGNORE_CASE).containsMatchIn(n) }.keys
        if (cats.isEmpty()) emptyList() else Xtream.vod(c).filter { it.category in cats }.shuffled(java.util.Random(7)).take(30)
    } catch (e: Exception) { emptyList() }
    return ((picks - seen.toSet()) + seen + shelf).distinctBy { it.id }.take(50)
}

/** Dodgy Box's own page, like a streaming app: Films / Series, new first, then every category. */
internal fun WatchActivity.openDodgyBoxPage(type: String = providerType) {
    if (Xtream.isExpired(this)) { Xtream.showExpired(this); return }
    enterCollection(); collectionName = "Dodgy Box"
    providerType = type
    freshRows()
    scroll.scrollTo(0, 0)
    val token = newBuild()
    showPlainHero("", "Dodgy Box", "Everything on your Dodgy Box - it all plays right here.")
    val heads = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false; tag = "heads" }
    var selected: View? = null
    for ((id, label) in listOf("MOVIE" to "Films", "SHOW" to "Series", "LIVE" to "Live TV")) {
        val b = pillButton(label, primary = id == type) {
            if (id == "LIVE") startActivity(Intent(this, LiveGuideActivity::class.java))
            else if (id != providerType) openDodgyBoxPage(id)
        }
        heads.addView(b, LinearLayout.LayoutParams(-2, dp(this, 38f)).apply { marginEnd = dp(this@openDodgyBoxPage, 12f) })
        if (id == type) selected = b
    }
    rows.addView(heads, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(this@openDodgyBoxPage, SIDE); topMargin = dp(this@openDodgyBoxPage, 8f) })
    selected?.requestFocus()
    // Continue Watching from Dodgy Box, of this kind.
    ResumeStore.forTab(this, if (type == "MOVIE") "films" else "shows").takeIf { it.isNotEmpty() }?.let { items ->
        rows.addView(resumeRow("resume_db", "Continue Watching", items).view)
    }
    val loading = GlassUi.text(this, "Loading Dodgy Box…", 13f, R.font.inter_medium, 0x99FFFFFF.toInt())
    rows.addView(loading, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(this@openDodgyBoxPage, SIDE); topMargin = dp(this@openDodgyBoxPage, 14f) })
    val host = rows
    val app = applicationContext
    Bg.run {
        val newest: List<Any>; val groups: List<Pair<String, List<Any>>>
        try {
            val kids = Kids.isOn(app)
            if (type == "MOVIE") { newest = kidsFilms(Xtream.newestFilms(app, if (kids) 600 else 40)).take(40); groups = Xtream.filmsByCategory(app).filter { !kids || Kids.isKidsCategory(it.first) } }
            else { newest = kidsSeries(Xtream.newestSeries(app, if (kids) 600 else 40)).take(40); groups = Xtream.seriesByCategory(app).filter { !kids || Kids.isKidsCategory(it.first) } }
        } catch (e: Exception) {
            runOnUiThread { if (containerToken[host] == token) loading.text = "Couldn’t reach Dodgy Box - check the internet and VPN" }
            return@run
        }
        runOnUiThread {
            if (containerToken[host] != token || isDestroyed) return@runOnUiThread
            host.removeView(loading)
            val what = if (type == "MOVIE") "Films" else "Series"
            fun add(key: String, title: String, list: List<Any>) {
                val r = libRow(key, title, list.take(60), posters = true) { h, x -> if (x is Xtream.Vod) bindVod(h, x) else if (x is Xtream.Series) bindSeries(h, x) }
                host.addView(r.view)
            }
            if (newest.isNotEmpty()) add("db_new", "New $what", newest)
            // The rest fill in a few at a time so the page stays smooth.
            var i = 0
            fun more() {
                if (containerToken[host] != token || isDestroyed) return
                val end = minOf(i + 4, groups.size)
                while (i < end) { val (name, list) = groups[i]; add("db_c$i", "${name}  ·  ${list.size}", list); i++ }
                if (i < groups.size) handler.postDelayed({ more() }, 120)
            }
            more()
            if (newest.isEmpty() && groups.isEmpty()) host.addView(GlassUi.text(this, "Nothing here yet.", 13f, R.font.inter_medium, 0x99FFFFFF.toInt()),
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(this@openDodgyBoxPage, SIDE) })
        }
    }
}

/** Search results from the Dodgy Box library (shown first, because they play straight away). */
internal fun WatchActivity.dodgySearchRows(token: Int, query: String) {
    if (!Xtream.isSetUp(this)) return
    val host = rows
    val app = applicationContext
    Bg.run {
        val found = try { Xtream.searchLibrary(app, query) } catch (e: Exception) { emptyList<Xtream.Vod>() to emptyList() }
        val films = kidsFilms(found.first); val shows = kidsSeries(found.second)
        runOnUiThread {
            if (containerToken[host] != token || isDestroyed) return@runOnUiThread
            var at = 0
            // A show you named exactly ("the office") comes before films that only share a word with it.
            val q = TextMatch.vodKey(query).removePrefix("the ").trim()
            fun exact(n: String) = TextMatch.vodKey(n).removePrefix("the ").trim() == q
            fun has(n: String) = " ${TextMatch.vodKey(n)} ".contains(" $q ")
            // And if you asked for a subject ("fishing") with more shows about it than films, the shows come first.
            val showsFirst = films.none { exact(it.name) } && (shows.any { exact(it.name) } || shows.count { has(it.name) } > films.count { has(it.name) })
            if (showsFirst) host.addView(libRow("s_series", "Series on Dodgy Box", shows) { h, v -> bindSeries(h, v) }.view, at++)
            if (films.isNotEmpty()) host.addView(libRow("s_films", "Films on Dodgy Box", films) { h, v -> bindVod(h, v) }.view, at++)
            if (!showsFirst && shows.isNotEmpty()) host.addView(libRow("s_series", "Series on Dodgy Box", shows) { h, v -> bindSeries(h, v) }.view, at)
            if (films.isNotEmpty() || shows.isNotEmpty()) focusContentIfIdle()
        }
    }
}

/**
 * A service's own page: Films / Series at the top, then everything it has of that
 * type - all of it, then by category. Rows keep loading as you move along them.
 */
internal fun WatchActivity.openProviderPage(p: WatchCatalog.Provider, type: String = providerType) {
    Diag.send(this, "watch", "See More opened ${p.displayName} (${p.short}) ${type.lowercase()}s")
    enterCollection(); collectionName = p.displayName
    providerType = type
    freshRows()
    scroll.scrollTo(0, 0)
    val token = newBuild()
    showPlainHero("", p.displayName,
        "Everything on ${p.displayName}" + if (p.installed == null) ". Choose a title to get the app." else ", by category.")
    // Films | Series
    val heads = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false; tag = "heads" }
    var selected: View? = null
    for ((id, label) in listOf("MOVIE" to "Films", "SHOW" to "Series")) {
        val b = pillButton(label, primary = id == type) { if (id != providerType) openProviderPage(p, id) }
        heads.addView(b, LinearLayout.LayoutParams(-2, dp(this, 38f)).apply { marginEnd = dp(this@openProviderPage, 12f) })
        if (id == type) selected = b
    }
    rows.addView(heads, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(this@openProviderPage, SIDE); topMargin = dp(this@openProviderPage, 8f) })
    selected?.requestFocus()
    val what = if (type == "MOVIE") "Films" else "Series"
    pagedRow(token, "all", "All $what", listOf(p.short), listOf(type), emptyList())
    for ((code, name) in allGenres) pagedRow(token, "g_$code", name, listOf(p.short), listOf(type), listOf(code))
}

/** A row of a whole library that fetches the next 100 as you near its end. */
internal fun WatchActivity.pagedRow(token: Int, key: String, title: String, packages: List<String>, types: List<String>, genres: List<String>) {
    val r = row(key, title)
    val items = mutableListOf<WatchCatalog.Title>()
    val adapter = CardAdapter(items.toList(), { p -> filmTile(p) }) { h, t -> bindFilm(h as TileHolder, t) }
    r.list.adapter = SkeletonAdapter(TileArt.W, TileArt.H)
    val host = rows
    host.addView(r.view)
    var cursor: String? = null
    var loading = false
    var finished = false
    var fails = 0
    fun load() {
        if (loading || finished) return
        loading = true
        WatchCatalog.page(this, packages, types, genres, after = cursor) { list, next, total ->
            loading = false
            if (containerToken[host] != token || isDestroyed) return@page
            if (list == null) {
                // No answer: try again shortly. One failure used to end the row (or lose it) for good.
                fails++
                if (key == "all") Diag.send(this, "watch", "See More page: a row failed to load ($fails)")
                if (fails >= 3 && items.isEmpty()) { host.removeView(r.view); finished = true }
                else if (fails <= 3) { loading = true; r.list.postDelayed({ loading = false; if (containerToken[host] == token && !isDestroyed) load() }, 3_000L * fails) }
                return@page
            }
            fails = 0
            if (list.isEmpty() && items.isEmpty()) { host.removeView(r.view); finished = true; return@page }
            val first = items.isEmpty()
            items += list
            if (first) { r.list.adapter = adapter; adapter.update(items.toList()) } else adapter.append(list)
            // The page opens on its most popular film's picture.
            if (first && key == "all" && heroUrl == null && detail == null) setHeroImage(list.firstNotNullOfOrNull { it.backdrop })
            cursor = next
            if (next == null) finished = true
            // Show how much there is: "Comedy · 412".
            ((r.view.getChildAt(0) as? LinearLayout)?.let { hdr -> (0 until hdr.childCount).map { hdr.getChildAt(it) }.lastOrNull { it is TextView } } as? TextView)
                ?.text = if (total > 0) "$title  ·  $total" else title
        }
    }
    r.list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
            val last = (rv.layoutManager as? LinearLayoutManager)?.findLastVisibleItemPosition() ?: return
            if (last >= items.size - 12) load()
        }
    })
    load()
}

internal fun WatchActivity.buildCategory(token: Int, type: String) {
    val what = if (type == "MOVIE") "Films" else "Series"
    val all = categoryLoads(type) + listOfNotNull(if (Xtream.isSetUp(this)) Triple("soon", "Not on Dodgy Box Yet · Remind Me", comingSoon(type)) else null)
    val host = rows
    fun add(from: Int, to: Int) {
        if (containerToken[host] != token || isDestroyed) return
        val saved = rows; rows = host           // rows may point at another tab by now
        for (i in from until minOf(to, all.size)) {
            val (key, title, load) = all[i]
            val more: () -> Unit = if (key == "stoner") {
                { openStoner(type) }
            } else if (key.startsWith("g")) {
                { openCollection("$title $what", catalogue(shorts(), types = listOf(type), genre = key.substringAfter("_"))) }
            } else {
                { openCollection("All $what", catalogue(shorts(), types = listOf(type), sort = if (key == "trend") "TRENDING" else "POPULAR")) }
            }
            titleRow(token, key, title, quietFail = key.startsWith("g"), more = more, load = load)
        }
        rows = saved
        // The rest wait until you scroll near them - building every row at once made the page stutter.
        if (to < all.size) moreRowsFor[host] = { moreRowsFor.remove(host); add(to, to + 3) } else moreRowsFor.remove(host)
    }
    add(0, 5)                                    // the first screenful straight away
}

/** Popular new titles that aren't on Dodgy Box yet - OK on one, then Remind Me. */
internal fun WatchActivity.comingSoon(type: String): TitleLoader = { done ->
    val app = applicationContext
    val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
    WatchCatalog.titles(this, packages = shorts(), types = listOf(type), first = 40) { l ->
        val fresh = l?.filter { it.year >= year - 1 }.orEmpty()
        Bg.run {
            val missing = fresh.filterNot { DodgyAlerts.available(app, it.name, it.year, it.type) }.take(15)
            runOnUiThread { if (!isDestroyed) done(missing) }
        }
    }
}

/** Quietly load the other tabs (and their first pictures) so switching is instant. */
internal fun WatchActivity.prefetch() {
    val warm: (List<WatchCatalog.Title>?) -> Unit = { list -> list?.take(8)?.forEach { t -> (HeroArt.artUrl(t.imdbId, small = true) ?: t.poster)?.let { ImageLoader.prefetch(this, it) } } }
    // Just the first few rows of Films and Shows (the rest load as you scroll there) - fetching
    // every row at once fought with scrolling for the first few seconds.
    for (type in listOf("MOVIE", "SHOW")) categoryLoads(type).take(4).forEach { (_, _, load) -> load(warm) }
    LiveGuide.load(this) {}
}
