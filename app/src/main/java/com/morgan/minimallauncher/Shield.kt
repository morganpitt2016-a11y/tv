package com.morgan.minimallauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Spoiler Shield: when a match is being recorded, every TV in the family stops showing its score - no pop-ups, no
 * result cards - until someone has watched the recording (or three days pass).
 *
 * Shields are shared through the away relay (each TV adds the ones it records and picks up everyone else's).
 */
object Shield {
    data class Entry(val id: String, val title: String, val terms: List<String>, val until: Long)

    private const val KEY = "shields"
    private val SPORT = Regex("(?i)rugby|football|premier league|match of the day|cricket|f1|grand prix|boxing|darts|snooker|tennis|golf|six nations|world cup|champions league|fa cup|super league|nfl|nba")

    fun list(c: Context): List<Entry> = try {
        val a = JSONArray(Prefs.string(c, KEY) ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Entry(o.getString("id"), o.optString("title"), o.optJSONArray("terms")?.let { t -> (0 until t.length()).map { t.getString(it) } }.orEmpty(), o.optLong("until"))
        }.filter { it.until > System.currentTimeMillis() }
    } catch (e: Exception) { emptyList() }

    private fun save(c: Context, l: List<Entry>) = Prefs.setString(c, KEY, JSONArray().apply {
        l.forEach { put(JSONObject().put("id", it.id).put("title", it.title).put("terms", JSONArray(it.terms)).put("until", it.until)) }
    }.toString())

    /** The teams in a programme title: "Six Nations: England v France" -> England, France. */
    fun teams(title: String): List<String> {
        val t = title.substringAfterLast(':').replace(Regex("(?i)\\b(live|highlights|rugby|football)\\b"), " ")
        val parts = t.split(Regex("(?i)\\s+(v|vs|versus)\\.?\\s+"))
        if (parts.size != 2) return emptyList()
        return parts.map { it.replace(Regex("[^A-Za-z .'&-]"), " ").trim() }.filter { it.length >= 3 }
    }

    /** A recording of a match is coming: shield its score here, and on the family's other TVs. */
    fun protect(c: Context, title: String, stop: Long) {
        if (!SPORT.containsMatchIn(title) && teams(title).isEmpty()) return
        val terms = teams(title).ifEmpty { return }
        val e = Entry("${title.lowercase().replace(Regex("[^a-z0-9]+"), "-").take(60)}-${stop / 60_000}", title, terms, stop + 3 * 86_400_000L)
        add(c, e)
        AwayRemote.shareShield(c, e)
    }

    fun add(c: Context, e: Entry) { save(c, list(c).filter { it.id != e.id } + e) }

    /** Watched it: the score can be shown again (everywhere). */
    fun release(c: Context, title: String) {
        val gone = list(c).filter { it.title.equals(title, true) }
        if (gone.isEmpty()) return
        save(c, list(c) - gone.toSet())
        gone.forEach { AwayRemote.shareShield(c, it.copy(until = System.currentTimeMillis())) }
    }

    /** Is this match (by its title, e.g. "England v France") shielded? */
    fun hidesTitle(c: Context, title: String): Boolean {
        val l = list(c); if (l.isEmpty()) return false
        val t = " " + full(title) + " "
        return l.any { e -> e.terms.isNotEmpty() && e.terms.all { t.contains(" " + full(it) + " ") } }
    }

    /** Is the match between these two shielded? */
    fun hidesMatch(c: Context, home: String, away: String) = list(c).any { covers(it.terms, home, away) }

    private val SHORT = mapOf("man utd" to "manchester united", "man united" to "manchester united", "man city" to "manchester city", "spurs" to "tottenham hotspur",
        "wolves" to "wolverhampton wanderers", "nottm forest" to "nottingham forest", "notts forest" to "nottingham forest", "sheff utd" to "sheffield united",
        "sheff wed" to "sheffield wednesday", "west brom" to "west bromwich albion", "psg" to "paris saint germain", "qpr" to "queens park rangers")

    /** Plain words, with the usual shortenings written out. */
    private fun full(s: String): String {
        var t = " " + s.lowercase().replace("&", " and ").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim() + " "
        for ((a, b) in SHORT) t = t.replace(" $a ", " $b ")
        return t.trim()
    }

    /** "Leeds" is "Leeds United", but "Manchester United" is not "Manchester City". */
    internal fun sameTeam(a: String, b: String): Boolean {
        val x = full(a); val y = full(b)
        return x.isNotEmpty() && y.isNotEmpty() && (" $x ".contains(" $y ") || " $y ".contains(" $x "))
    }

    private val COMMON = setOf("united", "city", "town", "real", "rovers", "county", "athletic", "albion", "wanderers", "sporting", "club", "hove", "and",
        "manchester", "sheffield", "bristol", "west", "north", "south", "east", "new", "rugby", "football", "saint", "women", "hotspur")

    /** Does this programme's title or story name that team, in full or by a word that's theirs alone ("Tottenham", "Leeds")? */
    internal fun names(programme: String, team: String): Boolean {
        val p = " " + full(programme) + " "; val t = full(team)
        return t.isNotEmpty() && (p.contains(" $t ") || t.split(" ").any { it.length > 2 && it !in COMMON && p.contains(" $it ") })
    }

    /** Both sides have to be the ones recorded: one of them playing somebody else is another match. */
    internal fun covers(terms: List<String>, home: String, away: String): Boolean = when (terms.size) {
        0 -> false
        1 -> sameTeam(terms[0], home) || sameTeam(terms[0], away)
        else -> (sameTeam(terms[0], home) && sameTeam(terms[1], away)) || (sameTeam(terms[0], away) && sameTeam(terms[1], home))
    }

    /** Should this score card stay hidden? */
    fun hides(c: Context, card: LiveScores.Card) = hidesMatch(c, card.home, card.away)
}
