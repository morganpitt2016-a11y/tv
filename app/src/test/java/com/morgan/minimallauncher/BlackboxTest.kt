package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlackboxTest {
    private val prev = Blackbox.Saved(41, listOf(
        Blackbox.Beat(1_000_000, 7_200_000, "300 MB free, VPN on"),
        Blackbox.Beat(1_030_000, 7_230_000, "90 MB free (LOW), VPN off")))

    @Test fun notesSurviveBeingSavedAndRead() = assertEquals(prev, Blackbox.decode(Blackbox.encode(prev)))

    @Test fun stateTextCannotBreakTheFile() {
        val s = Blackbox.Saved(1, listOf(Blackbox.Beat(5, 6, "a\tb\nc")))
        assertEquals("a b c", Blackbox.decode(Blackbox.encode(s))!!.beats.single().text)
    }

    @Test fun emptyOrDamagedNotesAreIgnored() {
        assertNull(Blackbox.decode(""))
        assertNull(Blackbox.decode("41"))
        assertNull(Blackbox.decode("\u0000\u0000\u0000"))
    }

    @Test fun aHalfWrittenLineLosesOnlyThatLine() {
        assertEquals(1, Blackbox.decode("41\n1000\t2000\tok\n1030\t20")!!.beats.size)
    }

    @Test fun newBootCountMeansTheWholeTv() {
        assertTrue(Blackbox.wholeTvRestarted(prev, 42, 60_000))
        assertFalse(Blackbox.wholeTvRestarted(prev, 41, 7_300_000))
    }

    @Test fun withoutABootCountTheUptimeDecides() {
        val unknown = prev.copy(boot = -1)
        assertTrue(Blackbox.wholeTvRestarted(unknown, -1, 60_000))
        assertFalse(Blackbox.wholeTvRestarted(unknown, -1, 7_300_000))
    }

    @Test fun reportSaysWhatHappenedAndWhatCameBefore() {
        val tv = Blackbox.report(prev, 42, 60_000, 1_090_000, emptyList(), "")
        assertTrue(tv.startsWith("THE WHOLE TV RESTARTED"))
        assertTrue(tv.contains("Android's reason: none given"))
        assertTrue(tv.contains("90 MB free (LOW), VPN off"))
        val app = Blackbox.report(prev, 41, 7_300_000, 1_090_000, listOf("closed by Android: out of memory"), "")
        assertTrue(app.startsWith("ONLY THE LAUNCHER RESTARTED"))
        assertTrue(app.contains("out of memory"))
    }
}
