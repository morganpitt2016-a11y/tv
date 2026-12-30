package com.morgan.minimallauncher

import android.content.Context
import android.text.format.DateFormat
import java.util.Date

// What can take the big picture on the Watch page: a film or show, what's on a channel right now, or a match.

/** One of the big picture's buttons. */
internal class Press(val label: String, val icon: Int = 0, val tint: Int = 0, val go: () -> Unit)

/** One turn on the big picture. [film]: a catalogue film, which brings its own buttons; everything else names them here. */
internal class Slide(
    val key: String, val name: String, val film: WatchCatalog.Title? = null, val facts: CharSequence = "", val about: String = "",
    /** After this it's old news (the programme has finished). */
    val until: Long = Long.MAX_VALUE,
    val play: Press? = null, val more: Press? = null, val round: Press? = null, val info: Press? = null,
    val ready: () -> HeroArt.Art?, val fetch: (Context) -> Unit = {}, val make: (Context) -> HeroArt.Art?,
) {
    constructor(t: WatchCatalog.Title) : this(t.id, t.name, t, about = t.description,
        ready = { t.backdrop?.let { HeroArt.ready(it, watch = true) } },
        fetch = { c -> t.backdrop?.let { HeroArt.prefetch(c, it, t.imdbId) } },
        make = { c -> t.backdrop?.let { HeroArt.make(c, it, t.imdbId, watch = true) } })
}

/** While a page is still finding out what's on (or there's nothing): its name, what it's for and its main button. */
internal const val WAITING = "waiting"
internal fun waitingSlide(name: String, about: String, play: Press, round: Press? = null) =
    Slide(WAITING, name, about = about, play = play, round = round, ready = { HeroArt.ready(HeroArt.PLAIN, watch = true) }, make = { HeroArt.plain(it) })

/** This page's slides, keeping the turn you were looking at. */
internal fun WatchActivity.setSlides(id: String, list: List<Slide>) {
    if (list.isEmpty()) return
    val at = stageFilms[id]?.getOrNull(stageAt[id] ?: 0)?.key
    stageFilms[id] = list
    stageAt[id] = list.indexOfFirst { it.key == at }.coerceAtLeast(0)
    if (tab == id) showStage()
}

/** Nothing to show after a moment: the page says what it is, with its button ready to press. */
internal fun WatchActivity.waitFor(id: String, token: Int, slide: () -> Slide) {
    val host = rows
    handler.postDelayed({ if (!isDestroyed && containerToken[host] == token && stageFilms[id].isNullOrEmpty()) setSlides(id, listOf(slide())) }, 900)
}

// ---------- What's on a channel now ----------

/** A programme that's on now, and how to watch it. [live]: the channel on Dodgy Box. */
internal class Airing(val channel: LiveGuide.Channel, val p: LiveGuide.Programme, val live: Xtream.Live?) {
    val name = LibraryRecordings.cleanTitle(p.title)
    val on = channelName(channel.name)
}

internal fun channelName(n: String) = LiveGuide.pretty(n).replace(Regex("(?i)\\s+\\b(uhd|fhd|hd|4k)\\b"), "").trim()

/** "Call the Midwife: Sisters in Arms" is the show Call the Midwife. */
internal fun showName(title: String) = title.substringBefore(": ").trim()

/** Worth the whole screen: not the news, the weather or a shopping channel. */
private val PLAIN_TV = Regex("(?i)\\b(news|weather|teleshopping|programmes resume|close|shopping|newsround|bulletin|to be announced)\\b")
internal fun worthStage(title: String) = title.isNotBlank() && !PLAIN_TV.containsMatchIn(title)

internal fun WatchActivity.clock(ms: Long): String = DateFormat.getTimeFormat(this).format(Date(ms))

internal fun WatchActivity.isFilm(p: LiveGuide.Programme) = longOne(p) && soundsLikeFilm(p.desc)

/** Long enough for a film, and not the news or a match. */
internal fun WatchActivity.longOne(p: LiveGuide.Programme) =
    p.stop - p.start >= 80 * 60_000L && !NOT_FILM.containsMatchIn(p.title) && !SPORT.containsMatchIn(p.title)

/** The guide gives a film's year, or calls it one; a two-hour Vera gets neither. */
private val FILM_WORDS = Regex("(?i)\\b(film|movie|western|remake|sequel|prequel|blockbuster|biopic|rom-?com)\\b")
internal fun soundsLikeFilm(desc: String) = yearIn(desc) != null || FILM_WORDS.containsMatchIn(desc.take(400))

/** The year a guide description gives ("(1963) Allied prisoners..."), if it does. */
internal fun yearIn(desc: String) = Regex("\\b(19[3-9]\\d|20[0-4]\\d)\\b").find(desc.take(400))?.value?.toIntOrNull()

/** The film a programme is, when that's certain: the same name, and the same year if the guide says one. */
internal fun WatchActivity.filmOf(p: LiveGuide.Programme, done: (WatchCatalog.Title?) -> Unit) {
    val year = yearIn(p.desc)
    val title = LibraryRecordings.cleanTitle(p.title)
    resumeTitle(if (year != null) "$title ($year)" else title, "film") { t ->
        done(t?.takeIf { it.backdrop != null && (year == null || kotlin.math.abs(it.year - year) <= 1) })
    }
}

/** The big picture on Live TV: what's on the main channels, films first. */
internal fun WatchActivity.airingSlides(token: Int, all: List<Airing>) {
    val host = rows
    val pick = all.filter { worthStage(it.name) }.distinctBy { it.name.lowercase() }.sortedByDescending { isFilm(it.p) }.take(STAGE_COUNT)
    if (pick.isEmpty()) return
    val found = HashMap<Airing, WatchCatalog.Title?>()
    var sent = false
    fun send() {
        if (sent || isDestroyed || containerToken[host] != token) return
        sent = true
        // The ones with official wide pictures lead.
        setSlides("live", pick.sortedByDescending { found[it] != null }.map { airingSlide(it, found[it]) })
    }
    var left = pick.size
    for (a in pick) {
        val done = { t: WatchCatalog.Title? -> found[a] = t; if (--left == 0) send() }
        val show = showName(a.name)
        when {
            isFilm(a.p) -> filmOf(a.p, done)
            // One-word names belong to too many different shows to be sure.
            show.contains(' ') && !SPORT.containsMatchIn(a.name) -> resumeTitle(show, "episode") { t -> done(t?.takeIf { it.backdrop != null }) }
            else -> done(null)
        }
    }
    handler.postDelayed({ send() }, 3_000)
}

private fun WatchActivity.airingSlide(a: Airing, t: WatchCatalog.Title?): Slide {
    val key = "air|${a.channel.id}|${a.p.start}"
    val live = a.live
    val picture = t?.backdrop
    return Slide(key, a.name, facts = "${a.on} · Until ${clock(a.p.stop)}", about = a.p.desc, until = a.p.stop,
        play = Press("Watch Live", R.drawable.ic_lucide_play) { if (live != null) playLive(live) else playOrAsk(a.channel, a.p) },
        more = if (live != null) Press("TV Guide") { openGuide() } else null,
        round = if (live != null) Press("Record", R.drawable.ic_record, 0xFFFF453A.toInt()) { recordProgramme(this, live, a.channel, a.p, series = false) } else null,
        info = Press("More about this", R.drawable.ic_lucide_info) { airingInfo(a) },
        ready = { HeroArt.ready(picture ?: a.p.image ?: HeroArt.PLAIN, watch = true) },
        make = { c -> (if (picture != null) HeroArt.make(c, picture, t.imdbId, watch = true) else null) ?: a.p.image?.let { HeroArt.fromPoster(c, it) } ?: HeroArt.plain(c) })
}

/** All about a programme that's on now, and everything you can do with it. */
internal fun WatchActivity.airingInfo(a: Airing) {
    val live = a.live ?: return programmeDialog(a.channel, a.p)
    val d = GlassDialog(this).title(a.name)
        .message("${a.on} · ${timeRange(a.p)}" + (if (a.p.episode.isNotBlank()) " · ${a.p.episode}" else "") + (if (a.p.desc.isNotBlank()) "\n\n" + a.p.desc.take(300) else ""))
        .button("Watch Live", GlassDialog.Style.BOLD) { playLive(live) }
    if (System.currentTimeMillis() - a.p.start > 2 * 60_000L) d.button("Start from the Beginning") {
        GlassUi.toast(this, "Starting ${a.name} from the beginning (if Dodgy Box keeps catch-up for this channel)…")
        PlayerActivity.play(this, Xtream.archiveUrl(applicationContext, live.id, a.p.start, ((a.p.stop - a.p.start) / 60_000L).toInt().coerceAtLeast(10)), a.name, live = false,
            subtitle = "${a.on} · from the start", eyebrow = "START OVER")
    }
    d.button("Record") { recordProgramme(this, live, a.channel, a.p, series = false) }
        .button("Record Series") { recordProgramme(this, live, a.channel, a.p, series = true) }
        .button("Cancel").show()
}

// ---------- A match ----------

internal fun WatchActivity.matchSlide(m: Sport.Match, ch: LiveGuide.Channel?): Slide {
    val hide = Sport.spoilersHidden(this) || Shield.hidesTitle(this, m.title)
    val teams = m.teamGame && m.home.isNotBlank() && m.away.isNotBlank()
    val name = when {
        !teams -> m.title
        m.live && !hide -> "${m.home} ${m.homeScore}–${m.awayScore} ${m.away}"
        else -> "${m.home} v ${m.away}"
    }
    val comp = Sport.GROUPS.flatMap { it.second }.firstOrNull { it.path == m.follow.path }?.name?.substringBefore(" (")?.substringBefore(" -") ?: m.follow.name
    val tables = Press("Tables & Fixtures") { openTables(m.follow.path) }
    val box = m.live && Xtream.isSetUp(this)
    val main = when {
        m.live && (ch != null || box) -> Press("Watch Live", R.drawable.ic_lucide_play) { openMatch(m, ch) }
        ch == null -> null
        else -> Press("Remind Me", R.drawable.ic_lucide_bell) { openMatch(m, ch) }
    }
    val key = "match|${m.id}"
    return Slide(key, name, facts = (if (m.live) listOf("Live", m.detail.takeIf { !hide }.orEmpty(), comp) else listOf(kickOff(m.start), comp)).filter { it.isNotBlank() }.joinToString(" · "),
        about = if (box) "On now. Watch Live opens it on Dodgy Box." else if (ch != null) "On ${channelName(ch.name)}" else "Not on your channels yet. It may appear in the guide closer to the day.",
        until = m.start + 6 * 3_600_000L,
        play = main ?: tables, more = if (main != null) tables else null,
        round = Press("Your teams and scores", R.drawable.ic_lucide_settings) { sportOptions() },
        ready = { HeroArt.ready(key, watch = true) },
        make = { c -> HeroArt.match(c, key, if (teams) m.homeLogo ?: m.follow.logo else m.follow.logo, if (teams) m.awayLogo else null,
            LiveScores.colourOf(m.homeColor, m.homeAbbr, m.homeAlt), LiveScores.colourOf(m.awayColor, m.awayAbbr, m.awayAlt)) })
}

/** "Today, 20:15", "Tomorrow, 15:00", "Wednesday, 20:15" or "Sat 9 Jan, 15:00". */
internal fun kickOff(at: Long, now: Long = System.currentTimeMillis()): String {
    val zone = java.util.TimeZone.getDefault()
    fun day(t: Long) = Math.floorDiv(t + zone.getOffset(t), 86_400_000L)
    fun put(f: String) = java.text.SimpleDateFormat(f, java.util.Locale.UK).format(Date(at))
    return when (day(at) - day(now)) {
        0L -> "Today"
        1L -> "Tomorrow"
        -1L -> "Yesterday"
        in 2L..6L -> put("EEEE")
        else -> put("EEE d MMM")
    } + ", " + put("HH:mm")
}
