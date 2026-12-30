package com.morgan.minimallauncher

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Which of Dodgy Box's channels has a match on now. The free guide has no Sky Sports or TNT Sports, so the only
 * place it knew of was often the radio. This asks those channels themselves what they're showing: their titles
 * just say "Live Premier League", with the teams in the description.
 */
object MatchFinder {
    private const val MIN = 60_000L
    private val GROUP = Regex("(?i)\\b(sky ?sports?|tnt|sports?|epl|football|rugby)\\b")
    private val STATION = Regex("(?i)\\b(sky ?sp(orts?)?|tnt sports?|premier sports?|eurosport|dazn|viaplay)\\b")
    private val ABOUT_IT = Regex("(?i)\\b(highlights|preview|review|stories|soccer special|goal rush|replay|classics?)\\b")
    private val VERSUS = Regex("(?i)\\bvs?\\b")
    /** A channel that shows matches, going by its name. */
    internal fun isSport(channel: String) = STATION.containsMatchIn(channel) || GROUP.containsMatchIn(channel)
    /** "Leeds v Everton": the listing says which match it is. */
    internal fun namesAMatch(listing: String) = VERSUS.containsMatchIn(listing)

    /** Asked in this order, so the likeliest answer first. */
    private val ORDER = listOf("premier league", "main event", "football", "tnt sports 1", "tnt sports 2", "tnt sports 3", "tnt sports 4", "action", "arena", "mix")

    private val found = ConcurrentHashMap<String, Pair<Long, List<Xtream.Live>>>()
    /** One search at a time, however often the button is pressed. */
    var busy: Boolean
        get() = android.os.SystemClock.uptimeMillis() < busyUntil
        set(on) { busyUntil = if (on) android.os.SystemClock.uptimeMillis() + 45_000L else 0L }          // never stuck on
    @Volatile private var busyUntil = 0L

    /** Is this programme that match, live (not the highlights, or a round-up of the scores)? */
    internal fun shows(p: LiveGuide.Programme, m: Sport.Match, now: Long): Boolean {
        val overIt = p.start <= m.start + 45 * MIN && p.stop >= m.start + 10 * MIN
        if (!overIt && !(m.live && p.isOn(now))) return false
        if (ABOUT_IT.containsMatchIn(p.title)) return false
        val words = p.title + " " + p.desc.take(300)
        return if (m.teamGame) LiveScores.isOn(words, m.home, m.away) else Sport.sameEvent(words, m)
    }

    /** The best of the channels showing it: on since before kick-off, and about this match alone. */
    internal fun pick(m: Sport.Match, listings: List<Pair<String, LiveGuide.Channel?>>, now: Long): String? = listings
        .mapNotNull { (station, g) -> g?.programmes?.firstOrNull { shows(it, m, now) }?.let { station to it } }
        .minWithOrNull(compareBy({ if (sure(it.second, m)) 0 else 1 }, { VERSUS.findAll(it.second.title + " " + it.second.desc.take(300)).count() }, { rank(it.first) }))?.first

    private fun sure(p: LiveGuide.Programme, m: Sport.Match) = p.start <= m.start + 45 * MIN

    internal fun rank(station: String): Int = when {
        station.contains("plus") || station.contains("event ") -> 90
        else -> ORDER.indexOfFirst { station.contains(it) }.let { if (it < 0) 50 else it }
    }

    private fun sportChannels(c: Context): List<Xtream.Live> = Xtream.liveCategories(c)
        .filterValues { GROUP.containsMatchIn(it) && !it.contains("radio", true) }.keys
        .flatMap { try { Xtream.liveInCategory(c, it) } catch (e: Exception) { emptyList() } }.distinctBy { it.id }

    /** Each station's copies, sharpest first; the likeliest station first. */
    private fun stations(all: List<Xtream.Live>): List<Pair<String, List<Xtream.Live>>> = all.filter { STATION.containsMatchIn(it.name) }
        .groupBy { Xtream.stationKey(it.name) }.toList().sortedBy { rank(it.first) }.map { (k, l) -> k to Xtream.sharpestFirst(l) }

    fun known(m: Sport.Match): List<Xtream.Live>? = found[m.id]?.takeIf { System.currentTimeMillis() - it.first < 20 * MIN }?.second

    /** Every copy of the channel showing [m], sharpest first; empty when no channel says so. Takes seconds: off the main thread. */
    fun find(c: Context, m: Sport.Match): List<Xtream.Live> {
        known(m)?.let { return it }
        val all = sportChannels(c)
        val ask = stations(all).take(30)
        val answers = LinkedBlockingQueue<Pair<String, LiveGuide.Channel?>>()
        for ((key, copies) in ask) ProviderEpg.fetch(c, copies.first()) { answers.add(key to it) }
        val got = ArrayList<Pair<String, LiveGuide.Channel?>>()
        val until = System.currentTimeMillis() + 15_000L
        while (got.size < ask.size) {
            val a = answers.poll((until - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS) ?: break
            got += a
            // Named on its own, on since kick-off: no need to hear from the rest.
            if (a.second?.programmes?.any { shows(it, m, System.currentTimeMillis()) && sure(it, m) && VERSUS.findAll(it.title + " " + it.desc.take(300)).count() <= 1 } == true) break
        }
        val station = pick(m, got, System.currentTimeMillis())
        val copies = ask.firstOrNull { it.first == station }?.second
            // A channel put up for this match alone, with the teams in its name.
            ?: Xtream.sharpestFirst(all.filter { m.teamGame && LiveScores.isOn(it.name, m.home, m.away) })
        if (copies.isNotEmpty()) found[m.id] = System.currentTimeMillis() to copies
        return copies
    }

    /** The one to open: from Dodgy Box's own listings, else wherever the guide has it. */
    fun channel(c: Context, m: Sport.Match, guide: LiveGuide.Channel?): Xtream.Live? =
        (try { find(c, m).firstOrNull() } catch (e: Exception) { null }) ?: guide?.let { Sport.liveFor(c, it) }

    /** Nobody says where it is: the channels it's likeliest to be on. */
    fun likely(c: Context): List<Xtream.Live> = try { stations(sportChannels(c)).take(7).map { it.second.first() } } catch (e: Exception) { emptyList() }

    /** Found before you ask, for a match that's on as the Sport page opens. */
    fun warm(c: Context, m: Sport.Match) {
        val app = c.applicationContext
        if (known(m) != null || !Xtream.isSetUp(app)) return
        Thread({ try { find(app, m) } catch (_: Exception) {} }, "match-finder").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }
}
