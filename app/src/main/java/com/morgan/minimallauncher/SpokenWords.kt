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

    /** How a title sounds, roughly: "Loans of Iver" and "Lone Survivor" come out nearly the same. */
    fun sound(s: String): String {
        val t = s.lowercase().replace("eigh", "a").replace("igh", "a").replace("ph", "f").replace("ck", "k").replace("th", "t").replace("tio", "sha")
        val out = StringBuilder()
        for (ch in t) {
            val x = when (ch) {
                in "aeiouyw" -> 'a'
                'c', 'q', 'g' -> 'k'
                'v' -> 'f'
                'z', 'x' -> 's'
                'd' -> 't'
                'b' -> 'p'
                'm' -> 'n'
                'h' -> continue
                in 'a'..'z', in '0'..'9' -> ch
                else -> continue
            }
            if (out.isEmpty() || out.last() != x) out.append(x)
        }
        return out.toString()
    }

    /** How many sounds differ between two titles; more than [max] counts as [max] + 1. */
    fun apart(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            var least = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                least = minOf(least, cur[j])
            }
            if (least > max) return max + 1
            prev = cur
        }
        return minOf(prev[b.length], max + 1)
    }

    /** The title in [titles] that sounds most like what was heard, or null if none is close. */
    fun closest(heard: String, titles: Sequence<String>): String? {
        val h = sound(heard)
        if (h.length < 5) return null                         // too short to be sure
        var max = h.length / 5
        var best: String? = null
        for (t in titles) {
            val s = sound(t)
            val d = apart(h, s, max)
            if (d <= max && (best == null || d < max)) { best = t; max = d; if (d == 0) return t }
        }
        return best
    }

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
