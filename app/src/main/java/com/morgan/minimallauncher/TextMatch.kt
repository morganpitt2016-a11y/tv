package com.morgan.minimallauncher

import java.util.concurrent.ConcurrentHashMap

/**
 * How channel names and film titles are compared (TiviMate's names, the TV guide's, your
 * provider's). No Android in here, so it's covered by the unit tests. Patterns are compiled
 * once: the tuner compares hundreds of names a second.
 */
object TextMatch {
    private val leadingNumber = Regex("^\\s*(?!5\\s+(usa|star|action|select|drama|hd|fhd|uhd|sd|4k|hevc)\\b)\\d{1,4}[.)]?\\s+")
    private val noise = Regex("\\b(uk|gb|hd|fhd|uhd|sd|4k|hevc|h265|raw|vip|backup)\\b|[|:\\[\\]()_.\\-]")
    private val spaces = Regex("\\s+")
    /** "U&Dave" is Dave, and "5 USA" is 5USA. */
    private val uktv = Regex("\\bu ?& ?(?=[a-z])")
    private val fives = Regex("\\b5 (usa|star|action|select|drama)\\b")

    /** Dodgy Box writes "SkySp Main Event"; you say, and the phone asks for, "Sky Sports Main Event". */
    private val skySports = Regex("\\bsky ?sp(orts?)?\\b")

    /** "UK: BBC One HD" -> "bbc one"; "101 ITV1 FHD" -> "itv1". */
    fun normalise(s: String): String = s.lowercase()
        .replace(leadingNumber, "").replace(uktv, "").replace(fives, "5$1")
        .replace(noise, " ").replace(skySports, "sky sports")
        .replace("bbc 1", "bbc one").replace("bbc1", "bbc one").replace("bbc 2", "bbc two").replace("bbc2", "bbc two")
        .replace("itv 1", "itv1").replace("channel 5", "5").replace("channel5", "5").replace("ch4", "channel 4")
        .replace(spaces, " ").trim()

    private val wholeWords = ConcurrentHashMap<String, Regex>()

    /** Same channel? Exact, or [wanted] as whole words inside a slightly longer name ("bbc one london"). */
    fun matches(candidate: String, wanted: String): Boolean {
        if (candidate.isEmpty() || wanted.isEmpty()) return false
        if (candidate == wanted) return true
        if (candidate.contains("+1") != wanted.contains("+1")) return false
        val re = wholeWords.getOrPut(wanted) { Regex("(^| )" + Regex.escape(wanted) + "( |$)") }
        return candidate.length <= wanted.length + 14 && re.containsMatchIn(candidate)
    }

    /** "EN - ", "[EN]", "|UK|" or "EN|" in front. A bare hyphen is part of the name (Ant-Man, Non-Stop, Re-Animator). */
    private val vodPrefix = Regex("^\\s*(\\[[^\\]]*\\]|\\|[^|]*\\||[a-z]{2,3}\\s*\\||[a-z]{2,3}(\\s+-|-\\s+)|(en|eng|uk|gb|fr|nl|pl|tr)-)\\s*")
    private val accents = Regex("\\p{Mn}+")

    /** "amélie" -> "amelie". Plain names (nearly all of them) come straight back. */
    internal fun plain(s: String): String {
        if (s.all { it.code < 128 }) return s
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(accents, "")
            .replace("æ", "ae").replace("œ", "oe").replace("ø", "o").replace("ß", "ss").replace("ł", "l").replace("đ", "d").replace("ı", "i")
    }
    private val bracketYear = Regex("[(\\[](19|20)\\d{2}[)\\]]")
    private val nonWord = Regex("[^a-z0-9 ]+")
    private val vodNoise = Regex("\\b(4k|uhd|fhd|hd|sd|hevc|multi|sub|subs|dub|dubbed|vod)\\b")

    /**
     * "EN - The Batman (2022) 4K" -> "the batman". Only a year in brackets is dropped, so
     * "2012" and "Blade Runner 2049" keep their numbers.
     */
    fun vodKey(s: String): String = plain(s.lowercase())
        .replace(vodPrefix, "")
        .replace(bracketYear, " ")
        .replace("²", " 2").replace("³", " 3")          // "The Accountant²" is the second one
        .replace("&", "and")
        .replace(nonWord, " ")
        .replace(vodNoise, " ")
        .replace(spaces, " ").trim()
        // Nothing left (a name in another alphabet): compare it as it's written, not as "".
        .ifEmpty { s.lowercase().replace(spaces, " ").trim() }
}
