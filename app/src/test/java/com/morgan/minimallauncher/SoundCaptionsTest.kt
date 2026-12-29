package com.morgan.minimallauncher

import com.morgan.minimallauncher.SoundCaptions.Said
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundCaptionsTest {
    private val c = SoundCaptions()
    /** Two seconds at a time, from [from] seconds: the captions that came out, with when. */
    private fun play(from: Int, vararg heard: Map<String, Float>) = heard.mapIndexedNotNull { i, h -> c.hear((from + i * 2) * 1000L, h, 0)?.let { "${it.start / 1000} ${it.text}" } }
    private val nothing = emptyMap<String, Float>()

    @Test fun aBangIsCaptionedOnceWhenItHappens() {
        val l = c.hear(10_000, mapOf("Explosion" to .5f, "Music" to .3f), 700)!!
        assertEquals("[Explosion]", l.text); assertEquals(10_700L, l.start); assertTrue(l.sound)
        assertNull(c.hear(12_000, mapOf("Boom" to .6f), 0))
        assertEquals(listOf("60 [Explosion]"), play(60, mapOf("Eruption" to .7f)))
    }
    @Test fun unsureSaysNothing() = assertEquals(emptyList<String>(), play(0, mapOf("Explosion" to .3f), mapOf("Vehicle" to .9f), mapOf("Rain" to .4f)))
    @Test fun rainNeedsToLastAndIsSaidOnce() {
        val rain = mapOf("Rain" to .7f)
        assertEquals(emptyList<String>(), play(0, rain, nothing, nothing))
        assertEquals(listOf("102 [Rain]"), play(100, *Array(40) { rain }))
    }
    @Test fun musicIsSaidOnceWhenItTakesOver() {
        val m = mapOf("Music" to .6f)
        assertEquals(listOf("6 [Music]"), play(0, *Array(60) { m }))
        assertEquals(emptyList<String>(), play(120, nothing, nothing, nothing, m, m, m, m, m))          // only a pause in it
        assertEquals(listOf("166 [Music]"), play(136, *Array(12) { nothing }, m, m, m, m, m))
    }
    @Test fun musicUnderTalkIsNotSaid() = assertEquals(emptyList<String>(), play(0, *Array(10) { mapOf("Music" to .6f, "Speech" to .7f) }))
    @Test fun wordsOverMusicWithNobodyTalkingAreSung() {
        play(0, *Array(10) { mapOf("Music" to .7f) })
        assertEquals(Said.SINGING, c.said(2_000, 6_000, "Come be my shadow warm"))
        assertEquals(Said.SINGING, c.said(7_000, 8_500, "my journey"))              // a short line of the same song
    }
    @Test fun talkOverMusicIsTalk() {
        play(0, *Array(5) { mapOf("Music" to .7f, "Male speech, man speaking" to .4f) })
        assertEquals(Said.TALKING, c.said(1_000, 5_000, "We have to follow our passions"))
        assertEquals(Said.TALKING, c.said(200_000, 201_000, "Yes"))                  // not listened to: never dropped
    }
    @Test fun aWordNobodySaidIsLeftOut() {
        play(0, mapOf("Music" to .4f))
        assertEquals(Said.NOBODY, c.said(500, 1_400, "Good."))
        assertEquals(Said.TALKING, c.said(500, 1_900, "Good to see you"))
    }
    @Test fun theBangStartsWhereItGetsLoud() = assertEquals(1_000L, SoundCaptions.onsetMs(FloatArray(32_000) { if (it < 16_000) .01f else .5f }, 16_000))
}
