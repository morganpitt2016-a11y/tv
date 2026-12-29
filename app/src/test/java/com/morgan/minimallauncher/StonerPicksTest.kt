package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StonerPicksTest {
    @Test fun nothingIsListedTwice() {
        for (l in listOf(StonerPicks.films, StonerPicks.series)) assertEquals(l.size, l.distinct().size)
    }
    @Test fun theFrontRowIsMostlyRecent() {
        val row = StonerPicks.films.take(StonerPicks.ROW)
        assertTrue(row.all { it.second >= 2007 })
    }
    @Test fun aSimilarNameFromAnotherYearIsNotTheSameTitle() {
        assertTrue(WatchCatalog.sameYear(2020, 2019))
        assertFalse(WatchCatalog.sameYear(2025, 2016))   // Bon Appétit, Your Majesty for Bong Appétit
    }
}
