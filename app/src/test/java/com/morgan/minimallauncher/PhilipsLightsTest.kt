package com.morgan.minimallauncher

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
        assertArrayEquals(intArrayOf(0, 0, 0, 128, 128, 100), PhilipsLights.bulb(255, 255, 255))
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
}
