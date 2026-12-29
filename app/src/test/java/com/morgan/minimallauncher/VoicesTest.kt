package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class VoicesTest {
    private val rnd = Random(3)
    private fun person() = FloatArray(192) { rnd.nextGaussian().toFloat() }
    /** The same person, never quite the same twice. */
    private fun FloatArray.says(noise: Float = .5f) = FloatArray(size) { this[it] + rnd.nextGaussian().toFloat() * noise }

    @Test fun twoPeopleGetTwoColoursAndKeepThem() {
        val v = Voices(); val a = person(); val b = person(); val got = ArrayList<Int>(); val gotB = ArrayList<Int>(); var earned = 0
        for (i in 0 until 12) {
            v.hear(a.says(), 2f, i * 6_000L).let { got += it.colour; if (it.justGot) earned++ }
            v.hear(b.says(), 2f, i * 6_000L + 3_000).let { gotB += it.colour; if (it.justGot) earned++ }
        }
        assertEquals(0, got[0])                                             // white until it's sure this is a main voice
        assertEquals(1, got.drop(3).toSet().size); assertEquals(1, gotB.drop(3).toSet().size)
        assertTrue(got.last() > 0 && gotB.last() > 0 && got.last() != gotB.last()); assertEquals(2, earned)
    }
    @Test fun aGruntOrAPassingVoiceStaysWhite() {
        val v = Voices(); val a = person()
        assertEquals(Voices.NOBODY, v.hear(a.says(), .3f, 0))
        assertEquals(0, v.hear(a.says(), 3f, 1_000).colour)
        assertEquals(Voices.NOBODY, v.hear(FloatArray(192), 3f, 2_000))
    }
    @Test fun aSixthVoiceWaitsForAColourNobodyIsUsing() {
        val v = Voices(); val all = List(6) { person() }
        fun round(p: FloatArray, at: Long) = (0 until 4).map { v.hear(p.says(), 2f, at + it * 1_000) }.last().colour
        assertEquals((1..5).toSet(), all.take(5).mapIndexed { i, p -> round(p, i * 10_000L) }.toSet())
        assertEquals(0, round(all[5], 60_000))
        assertTrue(round(all[5], 20 * 60_000L) > 0)
    }
}
