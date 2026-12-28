package com.morgan.minimallauncher

/** What someone said, as they'd have typed it. No Android in here, so it's covered by the unit tests. */
internal object SpokenWords {
    private val lead = Regex("^(please |can you |could you )*(search for|search|look for|find me|find|show me|play|watch|put on)\\s+", RegexOption.IGNORE_CASE)
    private val units = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen",
        "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen").withIndex().associate { it.value to it.index }
    private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety").withIndex().associate { it.value to (it.index + 2) * 10 }

    /** "Search for The Covenant." -> "The Covenant" */
    fun tidy(said: String): String {
        val s = said.trim().trimEnd('.', '!', '?', ',', ' ').trim('"', '“', '”')
        return s.replace(lead, "").ifBlank { s }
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
