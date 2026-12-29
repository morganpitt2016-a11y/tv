package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

class PowerUpTest {
    @Test fun theRingOnlyClosesOnceTheXboxIsAwake() {
        val s = PowerUp.Script(9_000f)
        var last = 0f
        for (t in 0..60_000 step 20) { val r = s.ring(t.toFloat()); assertTrue(r >= last && r <= 0.9f); last = r }
        assertNull(s.hit)
        for (wake in listOf(1_500, 6_000, 25_000)) {
            val w = PowerUp.Script(9_000f); val before = w.ring(wake.toFloat()); w.ready(wake.toFloat())
            assertEquals(before, w.ring(wake.toFloat()), 0.001f)                // carries on from where it was
            assertEquals(1f, w.ring(w.hit!!), 0f)
            assertTrue(w.hit!! - wake in 700f..1_400f)
        }
    }

    @Test fun anXboxThatIsAlreadyOnTakesUnderTwoSeconds() {
        val s = PowerUp.Script(9_000f); s.ready(200f)
        assertTrue("hits at ${s.hit}", s.hit!! in 1_200f..1_900f)
        s.ready(5_000f)
        assertTrue("only the first counts", s.hit!! < 1_900f)
    }

    /** One flash, out of the dark, then low: never a strobe. */
    @Test fun theLightsFlashOnce() {
        val s = PowerUp.Script(9_000f); s.ready(7_000f)
        val hit = s.hit!!
        assertTrue(s.light(hit - 5) < 0.02f)
        var rises = 0; var low = 1f; var up = false; var high = 0f
        for (t in 0..(hit.toInt() + 6_000) step 20) {
            val v = s.light(t.toFloat())
            assertTrue(v in 0f..1f)
            if (up) { high = max(high, v); if (v < high - .1f) { up = false; low = v } } else { low = minOf(low, v); if (v > low + .1f) { up = true; high = v; rises++ } }
        }
        assertTrue("$rises rises", rises in 1..2)            // the glow creeping in with the ring, and the burst
        assertEquals(PowerUp.Script.LOW, s.light(hit + PowerUp.Script.AFTER), 0.02f)
        val c = s.colour(hit + 2_000)
        assertTrue("green", c[1] > 4 * c[0] && c[1] > 4 * c[2])
    }

    @Test fun theBassBuildsHoldsItsBreathAndHits() {
        val rate = 8_000; val s = PowerUp.Script(9_000f); s.ready(6_000f)
        val hit = s.hit!!; val b = PowerUp.Bass(s, rate); val two = FloatArray(2)
        val loud = FloatArray(120)                          // the loudest in each tenth of a second
        var breath = 0f
        for (i in 0 until (hit.toInt() + 3_500) * rate / 1000) {
            val t = i * 1000f / rate
            b.next(t, two)
            assertTrue(two[0].isFinite() && abs(two[0]) <= 1f && abs(two[1]) <= 1f)
            if (t > hit - 80 && t < hit) breath = max(breath, abs(two[0]))
            loud[(t / 100).toInt()] = max(loud[(t / 100).toInt()], abs(two[0]))
        }
        val h = (hit / 100).toInt()
        assertTrue("silent at first", loud[2] == 0f)
        assertTrue("builds", loud[h - 4] > loud[15] && loud[h - 4] > 0.25f)
        assertTrue("a breath: $breath", breath < 0.05f)
        assertTrue("hits: ${loud[h + 1]}", loud[h + 1] > 0.6f)
        assertTrue("gone", loud[h + 31] < 0.02f)
    }
}
