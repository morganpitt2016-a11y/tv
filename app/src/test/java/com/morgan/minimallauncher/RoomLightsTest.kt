package com.morgan.minimallauncher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomLightsTest {
    private fun nightTime() = FakeTv().also {
        Prefs.setBool(it, "night_mode", true); Prefs.setBool(it, "lights_down", true); Prefs.setString(it, "philips_lit", "192.0.2.1")
    }

    @Test fun nightModeHoldsTheLightsOff() {
        val tv = nightTime()
        assertFalse(PhilipsLights.allowed(tv))
        RoomLights.up(tv)                                   // Night Mode is still on
        assertFalse(PhilipsLights.allowed(tv))
    }

    @Test fun choosingAModeBeatsNightMode() {
        val tv = nightTime()
        RoomLights.wake(tv)
        assertTrue(PhilipsLights.allowed(tv))
        assertTrue("the screen stays dimmed", NightDim.isOn(tv))
        assertNull("nothing old to bring back", Prefs.string(tv, "philips_lit"))
    }
}
