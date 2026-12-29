package com.morgan.minimallauncher

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PhilipsLightsTest {
    private val madeUpKey = PhilipsLights.bytes("00112233445566778899aabbccddeeff")

    /** The same command, signed by My Room's code that the real bulbs accept (with a made-up key). */
    @Test fun signsCommandsTheWayTheBulbsExpect() {
        val params = "\"r\":255,\"g\":20,\"b\":130,\"c\":0,\"w\":0,\"dimming\":60"
        assertEquals("{\"method\":\"setPilot\",\"env\":\"pro\",\"params\":{$params,\"sigTs\":1700000000},\"hmac\":\"vbg7TZEGpLnIg4xMwajmrikPss52AMSazp8rcxobDrM=\"}",
            PhilipsLights.command(params, madeUpKey, 1700000000))
    }

    @Test fun darkIsOff() {
        assertNull(PhilipsLights.bulb(0, 0, 0)); assertNull(PhilipsLights.bulb(2, 1, 0))
    }

    @Test fun pureColoursLeaveTheWhiteLedsOff() {
        assertArrayEquals(intArrayOf(255, 0, 0, 0, 0, 100), PhilipsLights.bulb(255, 0, 0))
        assertArrayEquals(intArrayOf(0, 0, 255, 0, 0, 50), PhilipsLights.bulb(0, 0, 128))
    }

    @Test fun whiteComesFromTheWhiteLeds() {
        assertArrayEquals(intArrayOf(0, 0, 0, 255, 0, 100), PhilipsLights.bulb(255, 255, 255))
        assertArrayEquals("a lamp's own white", intArrayOf(0, 0, 0, 0, 82, 100), PhilipsLights.bulb(255, 168, 82)!!.also { for (i in 0..2) it[i] = 0 })
    }

    @Test fun brightnessKeepsFallingBelowTheBulbsLowestSetting() {
        val ten = PhilipsLights.bulb(26, 0, 0)!!; val less = PhilipsLights.bulb(8, 0, 0)!!
        assertEquals(10, ten[5]); assertEquals(10, less[5]); assertTrue(less[0] < ten[0]); assertTrue(less[0] > 0)
    }

    @Test fun readingAColourBackGivesTheSameColour() {
        for (c in listOf(intArrayOf(255, 20, 130), intArrayOf(120, 90, 60), intArrayOf(12, 8, 4), intArrayOf(200, 200, 200))) {
            val v = PhilipsLights.bulb(c[0], c[1], c[2])!!
            val back = PhilipsLights.shown(v[0], v[1], v[2], v[3], v[4], v[5])
            for (i in 0..2) assertTrue("${c.toList()} came back as ${back.toList()}", abs(c[i] - back[i]) <= 2)
        }
    }

    // ---------- The main light: dimmer and calmer than the lamp ----------

    @Test fun aGunshotOrABlackoutReachesTheMainLightAtOnce() {
        val film = intArrayOf(100, 80, 60); val main = PhilipsLights.Softly(floatArrayOf(60f, 48f, 36f)); val white = intArrayOf(255, 214, 150)
        assertTrue(PhilipsLights.Hit(film, white, 1f, .3f).over(main.next(film, 50))[0] > 140)
        assertArrayEquals(intArrayOf(0, 0, 0), PhilipsLights.Hit(film, intArrayOf(0, 0, 0), 1f, 1f).over(main.next(film, 50)))
        assertEquals("and it's back where it was afterwards", 60, main.next(film, 50)[0])
    }

    @Test fun aFlashBarelyMovesTheMainLight() {
        val main = PhilipsLights.Softly(floatArrayOf(20f, 20f, 20f))
        var peak = 0
        repeat(3) { peak = maxOf(peak, main.next(intArrayOf(255, 255, 255), 50)[0]) }      // a 150 ms flash
        assertTrue("jumped to $peak", peak < 50)
    }

    @Test fun theMainLightArrivesAtADimmerVersionOfTheColour() {
        val main = PhilipsLights.Softly(floatArrayOf(0f, 0f, 0f)); val to = intArrayOf(250, 100, 0)
        var steps = 0
        while (!main.there(to) && steps < 200) { main.next(to, 50); steps++ }
        assertArrayEquals(intArrayOf(150, 60, 0), main.now())
        assertTrue("took $steps steps", steps in 20..100)
    }

    @Test fun aCutAfterAStillSceneDoesNotJumpEither() {
        assertTrue(PhilipsLights.Softly(floatArrayOf(20f, 20f, 20f)).next(intArrayOf(255, 255, 255), 8000)[0] < 40)
    }

    @Test fun theMainLightReachesFullDark() {
        val main = PhilipsLights.Softly(floatArrayOf(150f, 60f, 0f)); val dark = intArrayOf(0, 0, 0)
        repeat(100) { main.next(dark, 50) }
        assertArrayEquals(dark, main.now())
    }

    // ---------- My Room's requests ----------

    /** The signature is the one My Room's own code makes (with a made-up key). */
    private val sig = "QfNdgbKhyicd5mmKRlnGbZoOl11kRpL47HEmE0PfCWA="
    private val at = 1700000000000L
    private fun ok(mode: String = "tv", main: String = "aabbccddeeff", t: Long = at, s: String = sig, now: Long = at + 500, last: Long = 0) =
        PhilipsLights.genuine(mode, main, t, s, madeUpKey, now, last)

    @Test fun onlyMyRoomIsObeyed() {
        assertTrue(ok())
        assertFalse("changed", ok(mode = "room")); assertFalse("changed", ok(main = "000000000000")); assertFalse("changed", ok(t = at + 1))
        assertFalse("unsigned", ok(s = "")); assertFalse("old", ok(now = at + 61_000)); assertFalse("sent again", ok(last = at))
    }
}
