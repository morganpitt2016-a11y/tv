package com.morgan.minimallauncher

import kotlin.math.sqrt

/**
 * What a film sounds like, in words: "[Explosion]", "[Phone rings]", "[Music]", and whether somebody is singing. It's
 * handed what a sound model made of every two seconds of the film ([hear]) and decides what's worth a caption: strict,
 * because a wrong caption is worse than none, and never the same one over and over.
 *
 * The words, the limits and the singing rule were chosen by measuring on two real films and 2,000 known sounds
 * (tools/subs-test/voices.py on the test/subtitle-accuracy branch). No names of songs: it can't know them.
 */
class SoundCaptions {
    companion object {
        /** How much is listened to at a time. */
        const val WINDOW_MS = 2_000L
        private const val SHOW_MS = 2_500L
        /** The same sound again within this long is still the same sound. */
        private const val AGAIN_MS = 30_000L

        /** [lasting]: goes on for a while, so it has to be heard twice running; the others are over in a moment. */
        private class Sound(val caption: String, val enough: Float, val lasting: Boolean, vararg val labels: String)
        private val SOUNDS = listOf(
            Sound("Explosion", .40f, false, "Explosion", "Eruption", "Boom", "Burst, pop"),
            Sound("Gunfire", .35f, false, "Gunshot, gunfire", "Machine gun", "Fusillade", "Artillery fire"),
            Sound("Phone rings", .40f, false, "Telephone bell ringing", "Ringtone", "Telephone"),
            Sound("Doorbell", .45f, false, "Doorbell", "Ding-dong"),
            Sound("Knocking", .40f, false, "Knock"),
            Sound("Door slams", .35f, false, "Slam"),
            Sound("Glass breaks", .40f, false, "Shatter"),
            Sound("Tyres screech", .35f, false, "Tire squeal", "Skidding"),
            Sound("Horn", .45f, false, "Vehicle horn, car horn, honking", "Air horn, truck horn", "Toot"),
            Sound("Laughter", .40f, false, "Laughter", "Belly laugh", "Giggle", "Chuckle, chortle", "Snicker"),
            Sound("Screaming", .35f, false, "Screaming"),
            Sound("Baby cries", .40f, false, "Baby cry, infant cry"),
            Sound("Dog barks", .50f, false, "Bark", "Bow-wow", "Dog", "Yip"),
            Sound("Cat", .50f, false, "Meow"),
            Sound("Horse", .45f, false, "Neigh, whinny"),
            Sound("Growling", .45f, false, "Growling", "Roar", "Roaring cats (lions, tigers)"),
            Sound("Church bell", .45f, false, "Church bell"),
            Sound("Thunder", .45f, true, "Thunder", "Thunderstorm"),
            Sound("Siren", .40f, true, "Siren", "Police car (siren)", "Ambulance (siren)", "Fire engine, fire truck (siren)", "Civil defense siren"),
            Sound("Alarm", .45f, true, "Alarm", "Fire alarm", "Smoke detector, smoke alarm", "Alarm clock", "Buzzer", "Car alarm"),
            Sound("Helicopter", .40f, true, "Helicopter"),
            Sound("Plane", .45f, true, "Fixed-wing aircraft, airplane", "Jet engine", "Propeller, airscrew"),
            Sound("Train", .50f, true, "Train", "Train horn", "Train whistle"),
            Sound("Engine revs", .45f, true, "Accelerating, revving, vroom", "Race car, auto racing", "Motorcycle"),
            Sound("Crying", .40f, true, "Crying, sobbing", "Whimper", "Wail, moan"),
            Sound("Applause", .45f, true, "Applause", "Clapping"),
            Sound("Cheering", .40f, true, "Cheering"),
            Sound("Footsteps", .50f, true, "Walk, footsteps", "Run"),
            Sound("Rain", .55f, true, "Rain", "Raindrop", "Rain on surface"),
            Sound("Wind", .60f, true, "Wind"),
        )
        private val TALK = arrayOf("Speech", "Male speech, man speaking", "Female speech, woman speaking", "Child speech, kid speaking",
            "Conversation", "Narration, monologue", "Whispering", "Shout", "Yell", "Screaming")

        private fun Map<String, Float>.most(names: Array<out String>) = names.maxOf { this[it] ?: 0f }

        /** How far into [x] its sudden sound starts: a caption for a bang shouldn't come up before the bang. */
        fun onsetMs(x: FloatArray, rate: Int): Long {
            val step = rate / 20; val n = x.size / step
            if (n < 2) return 0
            val loud = FloatArray(n) { f -> var s = 0f; for (i in f * step until (f + 1) * step) s += x[i] * x[i]; sqrt(s / step) }
            val top = loud.max()
            return if (top <= 0f) 0 else loud.indexOfFirst { it >= top / 2 } * 50L
        }
    }

    private class Heard(val at: Long, val talk: Float, val music: Float)
    /** The last minute and a half, for [said]. */
    private val recent = ArrayDeque<Heard>()
    private val lastShown = HashMap<String, Long>()
    private val lastHeard = HashMap<String, Long>()
    private var musicRun = 0; private var noMusic = 99; private var musicTold = false
    private var wordsEnd = Long.MIN_VALUE / 2
    private var sungEnd = Long.MIN_VALUE / 2

    /** You skipped to another part of the film: what came before says nothing about what's next. */
    fun jumped() {
        recent.clear(); lastShown.clear(); lastHeard.clear(); musicRun = 0; noMusic = 99; musicTold = false
        wordsEnd = Long.MIN_VALUE / 2; sungEnd = Long.MIN_VALUE / 2
    }

    /** What the model heard in the two seconds from [atMs] (label to likelihood), and where in them the loudest part began. A caption, if it deserves one. */
    fun hear(atMs: Long, labels: Map<String, Float>, onsetMs: Long): OurSubtitles.Line? {
        val talk = labels.most(TALK); val music = labels["Music"] ?: 0f
        recent += Heard(atMs, talk, music)
        while (recent.size > 45) recent.removeFirst()
        var best: Sound? = null; var by = 0f
        for (s in SOUNDS) {
            val v = labels.most(s.labels); val shown = lastShown[s.caption]
            if (v >= s.enough) {
                val twice = lastHeard[s.caption]?.let { atMs - it <= WINDOW_MS + 200 } == true
                lastHeard[s.caption] = atMs
                if (s.lasting && !twice) continue
                if (shown != null && atMs - shown < AGAIN_MS) { lastShown[s.caption] = atMs; continue }
                if (v / s.enough > by) { by = v / s.enough; best = s }
            } else if (s.lasting && shown != null && v >= s.enough / 2 && atMs - shown < AGAIN_MS) lastShown[s.caption] = atMs      // still going on
        }
        // Music: said once when it takes over (eight seconds of it and nobody talking), not again until it's been away.
        if (music >= .4f) { musicRun++; noMusic = 0 } else { noMusic++; if (noMusic >= 3) musicRun = 0; if (noMusic >= 10) musicTold = false }
        best?.let { lastShown[it.caption] = atMs; val at = atMs + if (it.lasting) 0 else onsetMs; return line(at, it.caption) }
        if (!musicTold && musicRun >= 4 && talk < .3f && atMs - wordsEnd > 6_000) { musicTold = true; return line(atMs, "Music") }
        return null
    }
    private fun line(at: Long, what: String) = OurSubtitles.Line(at, at + SHOW_MS, "[$what]", sound = true)

    enum class Said { TALKING, SINGING, NOBODY }

    /**
     * Words were written down for this stretch: said, or sung, or made up by the speech model over music? Where there's
     * music and no talking and still there are words, that's singing (nearly every line of a real song, none of the talk).
     */
    fun said(start: Long, end: Long, text: String): Said {
        val over = recent.filter { it.at < end && it.at + WINDOW_MS > start }
        val long = end - start
        val what = when {
            over.isEmpty() -> Said.TALKING
            over.maxOf { it.talk } <= .12f && over.maxOf { it.music } >= .55f && (long >= 2_500 || start - sungEnd in 0..10_000) -> Said.SINGING
            over.maxOf { it.talk } <= .05f && long < 1_300 && text.split(' ').size <= 2 -> Said.NOBODY
            else -> Said.TALKING
        }
        if (what == Said.SINGING && long >= 2_500) sungEnd = end
        if (what != Said.NOBODY) wordsEnd = end
        return what
    }
}
