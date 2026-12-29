package com.morgan.minimallauncher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleModelTest {
    private fun slow(heardS: Int, percent: Int, leadS: Int) = SubtitleModel.cantKeepUp(heardS * 1000L, heardS * 10L * percent, leadS * 1000L)

    /** Seen on a TV that keeps up well: the first minute after an update, and a battle with the extras running. */
    @Test fun aBusyMinuteIsNotASlowTv() {
        assertFalse(slow(65, 78, 9))
        assertFalse(slow(70, 95, 2))
        assertFalse(slow(240, 71, 59))
    }
    @Test fun wellAheadIsNeverTooSlow() = assertFalse(slow(600, 95, 60))
    @Test fun aTvThatFallsBehindGetsTheLighterOne() = assertTrue(slow(200, 110, 1))
}
