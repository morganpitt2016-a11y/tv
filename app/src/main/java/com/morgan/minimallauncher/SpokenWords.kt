package com.morgan.minimallauncher

/** What someone said, as they'd have typed it. No Android in here, so it's covered by the unit tests. */
internal object SpokenWords {
    private val lead = Regex("^(please |can you |could you )*(search for|search through|search|look for|find me|find|show me|play|watch|put on)\\s+", RegexOption.IGNORE_CASE)
    private val units = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen",
        "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen").withIndex().associate { it.value to it.index }
    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety").withIndex().associate { it.value to (it.index + 2) * 10 }

    /** "Search for The Covenant." -> "The Covenant" */
    fun tidy(said: String): String {
        val s = said.trim().trimEnd('.', '!', '?', ',', ' ').trim('"', '“', '”')
        return s.replace(lead, "").ifBlank { s }
    }

    // ---------- Titles by their sound ----------

    /** A title in the library and how sure we are that it's the one (1 = sounds the same; more = it's exactly what was said). */
    data class Guess(val title: String, val sure: Float)

    /**
     * How a title sounds, one letter a sound: C = ch, S = sh, 0 = th, N = ng. Spaces, "the" and silent letters go, so
     * "the men's list" and "The Mentalist" come out nearly the same (menslist, mentalist).
     */
    fun sounds(s: String): String {
        val words = s.lowercase().split(' ').map { w -> w.filter { it in 'a'..'z' || it in '0'..'9' } }.filter { it.isNotEmpty() }
        val said = words.filter { it != "the" && it != "a" && it != "an" }.ifEmpty { words }
        val out = StringBuilder()
        fun add(x: Char) {
            val last = if (out.isEmpty()) ' ' else out[out.length - 1]
            if (x == last || (vowel(x) && vowel(last))) return
            out.append(x)
        }
        for (w in said) {
            var i = 0
            fun at(t: String) = w.startsWith(t, i)
            while (i < w.length) {
                val c = w[i]
                val rest = w.length - i
                when {
                    i > 0 && (at("tion") || at("sion") || at("cian")) -> { add('S'); add('n'); i += 4 }
                    at("tch") -> { add('C'); i += 3 }
                    at("sch") -> { add('s'); add('k'); i += 3 }
                    at("ght") -> { add('t'); i += 3 }
                    at("ch") -> { add('C'); i += 2 }
                    at("sh") -> { add('S'); i += 2 }
                    at("ph") -> { add('f'); i += 2 }
                    at("gh") -> { if (i == 0) add('g'); i += 2 }
                    at("th") -> { add('0'); i += 2 }
                    at("ck") -> { add('k'); i += 2 }
                    at("qu") -> { add('k'); add('w'); i += 2 }
                    at("wh") -> { add('w'); i += 2 }
                    at("dg") -> { add('j'); i += 2 }
                    i == 0 && at("wr") -> { add('r'); i += 2 }
                    i == 0 && at("kn") -> { add('n'); i += 2 }
                    rest == 2 && at("ng") -> { add('N'); i += 2 }
                    rest == 2 && at("mb") -> { add('m'); i += 2 }
                    c == 'x' -> { add('k'); add('s'); i++ }
                    c == 'c' -> { add(if (rest > 1 && w[i + 1] in "eiy") 's' else 'k'); i++ }
                    c == 'q' -> { add('k'); i++ }
                    c == 'y' -> { add('i'); i++ }
                    // A silent e: "brake", "wire".
                    c == 'e' && rest == 1 && i > 1 && !vowel(w[i - 1]) && w[i - 1] != 'y' && w.substring(0, i).any { vowel(it) || it == 'y' } -> i++
                    else -> { add(c); i++ }
                }
            }
        }
        return out.toString()
    }

    private fun vowel(c: Char) = c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u'

    /** How easily one sound is taken for another: 0 the same, over 1 nothing alike. */
    private val swap: Array<FloatArray> = Array(128) { a -> FloatArray(128) { b ->
        when { a == b -> 0f; vowel(a.toChar()) && vowel(b.toChar()) -> 0.25f; vowel(a.toChar()) || vowel(b.toChar()) -> 1.2f; else -> 1.1f }
    } }.also { t ->
        for ((like, cost) in listOf("sz" to 0.15f, "td" to 0.2f, "pb" to 0.2f, "kg" to 0.2f, "fv" to 0.2f, "jC" to 0.3f, "mnN" to 0.35f, "SC" to 0.35f,
            "Ss" to 0.4f, "0td" to 0.4f, "jg" to 0.4f, "0fs" to 0.5f, "rl" to 0.6f, "wr" to 0.6f, "bv" to 0.6f, "st" to 0.7f, "pf" to 0.7f, "wl" to 0.7f, "tk" to 0.8f))
            for (a in like) for (b in like) if (a != b) t[a.code][b.code] = minOf(t[a.code][b.code], cost)
    }
    /** What a sound costs when it's missed or made up: vowels and a weak h hardly matter. */
    private val gap = FloatArray(128) { val c = it.toChar(); if (vowel(c)) 0.35f else when (c) { 'h' -> 0.25f; 'w' -> 0.45f; 't', 'd', 'r' -> 0.6f; else -> 0.9f } }
    private fun weight(s: String): Float { var t = 0f; for (c in s) t += if (vowel(c)) 0.45f else 1f; return t }

    private const val LEAST = 0.55f

    /** "Play", as [sounds] has it. */
    private const val PLAY = "pla"
    private const val PLAY_WEIGHT = 2.45f

    /** And "play the", for titles that start that way: "Plater sopranos" is "Play The Sopranos". */
    private const val PLAY_THE = "pla0e"
    private const val PLAY_THE_WEIGHT = 3.9f

    /** How alike two sets of [sounds] are, 0 to 1; 0 as soon as it's plain they're not. [free]: how much of both is only the word "play". */
    fun alike(a: String, b: String, free: Float = 0f): Float {
        val w = (weight(a) + weight(b)) / 2 - free
        if (w <= 0f) return 0f
        val max = w * (1 - LEAST)
        if (kotlin.math.abs(a.length - b.length) * 0.25f > max) return 0f
        var prev = FloatArray(b.length + 1); var cur = FloatArray(b.length + 1)
        for (j in 1..b.length) prev[j] = prev[j - 1] + gap[b[j - 1].code]
        for (i in 1..a.length) {
            val x = a[i - 1].code
            cur[0] = prev[0] + gap[x]
            var least = cur[0]
            for (j in 1..b.length) {
                val y = b[j - 1].code
                cur[j] = minOf(prev[j] + gap[x], cur[j - 1] + gap[y], prev[j - 1] + swap[x][y])
                if (cur[j] < least) least = cur[j]
            }
            if (least > max) return 0f
            val t = prev; prev = cur; cur = t
        }
        return if (prev[b.length] > max) 0f else 1 - prev[b.length] / w
    }

    /**
     * The [n] titles most like what was heard, best first. [titles] are tidied names (TextMatch.vodKey) and [soundsOf]
     * their [sounds], worked out once for the whole library. [run]: no "play" was heard, but it may have been run into the
     * title ("Place low horses" is "Play Slow Horses"), so it's tried that way as well.
     */
    fun rank(heard: String, titles: List<String>, soundsOf: List<String>, n: Int = 4, run: Boolean = false): List<Guess> {
        val said = TextMatch.vodKey(heard).removePrefix("the ").trim()
        if (said.isEmpty()) return emptyList()
        val mine = sounds(said)
        val named = said.length >= 6 || said.contains(' ')
        val best = ArrayList<Guess>()
        for (i in titles.indices) {
            val t = titles[i].removePrefix("the ").trim()
            val sure = when {
                t == said -> 1.1f
                // "Lord of the Rings" for "The Lord of the Rings: The Two Towers": right as far as it goes.
                named && t.length > said.length && t.startsWith(said) && t[said.length] == ' ' -> maxOf(0.9f, alike(mine, soundsOf[i]))
                run -> maxOf(alike(mine, soundsOf[i]), alike(mine, PLAY + soundsOf[i], PLAY_WEIGHT),
                    if (titles[i].startsWith("the ")) alike(mine, PLAY_THE + soundsOf[i], PLAY_THE_WEIGHT) else 0f)
                else -> alike(mine, soundsOf[i])
            }
            if (sure < LEAST || (best.size >= n && sure <= best.last().sure)) continue
            best.add(best.indexOfFirst { it.sure < sure }.let { if (it < 0) best.size else it }, Guess(titles[i], sure))
            if (best.size > n) best.removeAt(n)
        }
        return best
    }

    /**
     * The titles that are spelt just as it was heard, best first: the title itself, then those that start with it. Null when
     * none is exactly that, and their sounds have to be compared (much slower: every title in the library).
     */
    fun spelt(heard: String, titles: Collection<String>, n: Int = 4): List<Guess>? {
        val said = TextMatch.vodKey(heard).removePrefix("the ").trim()
        if (said.isEmpty()) return null
        val exact = titles.filter { it.removePrefix("the ").trim() == said }
        if (exact.isEmpty()) return null
        return (exact.map { Guess(it, 1.1f) } + titles.asSequence().filter { it.removePrefix("the ").trim().startsWith("$said ") }.take(n).map { Guess(it, 0.9f) }).take(n)
    }

    /** Several titles have these words in them and none is just that ("fishing", "lord of the rings"): it's something to look through, not one title. */
    fun several(heard: String, titles: Collection<String>): Boolean {
        val said = TextMatch.vodKey(heard).removePrefix("the ").trim()
        if (said.length < 3) return false
        var n = 0
        for (t in titles) {
            if (t.removePrefix("the ").trim() == said) return false
            val at = t.indexOf(said)
            if (at >= 0 && " $t ".contains(" $said ") && ++n >= 2) return true
        }
        return false
    }

    private val aboutIt = Regex("^(?:(?:some|any|a few|something|anything|shows?|programmes?|programs?|films?|movies?|series|documentar(?:y|ies)) )+(?:about|on|with) (.+)$")
    private val kindOf = Regex("^(?:some |any |a few |more )?(.+?) (?:shows|programmes|programs|tv shows|films|movies|documentaries|videos)$")
    /** "Good films" and "the movies" don't name anything to look for. */
    private val anyKind = setOf("the", "a", "my", "our", "all", "good", "best", "the best", "new", "old", "other", "more", "some", "any", "tv", "what")
    private val lookFor = Regex("^(?:please |can you |could you )*(?:search for|search|look for|find me|show me) (.+)$")

    /** What they want to look through: "some fishing programmes", "something about fishing" and "search for fishing" are all "fishing". Null if it isn't put that way. */
    fun topic(heard: String): String? {
        val s = heard.lowercase().trim().trimEnd('.', '!', '?', ',', ' ')
        val asked = lookFor.find(s)?.groupValues?.get(1)?.trim()
        val rest = asked ?: s
        val t = aboutIt.find(rest)?.groupValues?.get(1) ?: kindOf.find(rest)?.groupValues?.get(1)?.takeIf { it !in anyKind }
        return (t ?: asked?.takeIf { s.contains("search") || s.contains("look for") })?.trim()?.takeIf { it.isNotBlank() }
    }

    /** Clearly the first of these: near enough to what was said, and nothing else is about as near. */
    fun certain(g: List<Guess>, need: Float = SURE): Boolean = g.isNotEmpty() && g[0].sure >= need && (g.size < 2 || g[0].sure - g[1].sure >= 0.08f)

    private const val SURE = 0.8f
    /**
     * How sure to be when no "play" was heard. If it starts like one ("Place low horses", "Played a hurt locker") the usual
     * will do; if not ("They do, sir" was "Play Luther"), more of it was misheard than it looks, so only a near-perfect match.
     */
    fun need(heard: String): Float = if (sounds(TextMatch.vodKey(heard)).startsWith("pl")) SURE else 0.95f

    /** The same words with their numbers as figures ("Twelve Strong" -> "12 Strong"), or null if there are none. */
    fun figures(s: String): String? {
        val words = s.replace(Regex("(?i)\\b(twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)-(?=[a-z])"), "$1 ").split(Regex("\\s+")).filter { it.isNotBlank() }
        val out = ArrayList<String>()
        var i = 0
        var found = false
        /** A number under 100 starting at [at], and how many words it took. */
        fun small(at: Int): Pair<Int, Int>? {
            val w = words.getOrNull(at)?.lowercase()?.trimEnd(',', ':') ?: return null
            units[w]?.let { return it to 1 }
            val t = tens[w] ?: return null
            val u = words.getOrNull(at + 1)?.lowercase()?.trimEnd(',', ':')?.let { units[it] }?.takeIf { it in 1..9 }
            return if (u != null) t + u to 2 else t to 1
        }
        while (i < words.size) {
            val a = small(i)
            if (a == null) { out += words[i++]; continue }
            found = true
            val (n, used) = a
            i += used
            val next = words.getOrNull(i)?.lowercase()?.trimEnd(',', ':')
            when {
                // "three hundred", "ten thousand" (and what follows: "one hundred and one").
                next == "hundred" || next == "thousand" -> {
                    i++
                    var total = n * if (next == "hundred") 100 else 1000
                    val and = words.getOrNull(i)?.lowercase() == "and"
                    small(i + if (and) 1 else 0)?.let { (m, k) -> total += m; i += k + if (and) 1 else 0 }
                    out += total.toString()
                }
                // A year said in two halves: "nineteen seventeen", "twenty twelve".
                n in 11..29 && small(i)?.let { it.first >= 10 } == true -> { val (m, k) = small(i)!!; out += "$n$m"; i += k }
                else -> out += n.toString()
            }
        }
        return if (found) out.joinToString(" ") else null
    }
}
