package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeScreenTest {
    private val all = listOf("a", "b", "c", "d", "e", "f", "g")

    @Test fun barTakesYourFirstFourAndTheRestLeadTheRowBelow() {
        val (bar, below) = HomeRow.split(listOf("g", "f", "e", "d", "c"), all)
        assertEquals(listOf("g", "f", "e", "d"), bar)
        assertEquals(listOf("c", "a", "b"), below)
    }

    @Test fun nothingChosenShowsTheFirstApps() {
        val (bar, below) = HomeRow.split(emptyList(), all, hidden = setOf("a", "f"))
        assertEquals(listOf("b", "c", "d", "e"), bar)
        assertEquals(listOf("g"), below)
    }

    @Test fun everyAppIsShownOnceAndRemovedOnesAreSkipped() {
        val (bar, below) = HomeRow.split(listOf("gone", "b", "b", "a"), all)
        assertEquals(listOf("b", "a", "c", "d"), bar)
        assertEquals(all.toSet(), (bar + below).toSet())
        assertEquals(all.size, (bar + below).size)
    }

    @Test fun anEmptyPlaceGoesToAFilmAppFirst() {
        val prime = "com.amazon.amazonvideo.livingroom"
        val (bar, below) = HomeRow.split(listOf("b", "c", "d"), all + prime)
        assertEquals(listOf("b", "c", "d", prime), bar)
        assertEquals(listOf("a", "e", "f", "g"), below)
    }

    @Test fun aHiddenAppYouChoseStillShows() {
        assertEquals(listOf("a", "c", "d", "e"), HomeRow.split(listOf("a"), all, hidden = setOf("a", "b")).first)
    }

    @Test fun blurKeepsAFlatColourAndSpreadsADot() {
        val flat = IntArray(20 * 10) { 0xFF336699.toInt() }
        HeroArt.blur(flat, 20, 10, 2, 3)
        assertTrue(flat.all { it == 0xFF336699.toInt() })
        val dot = IntArray(21 * 21) { 0xFF000000.toInt() }
        dot[10 * 21 + 10] = -1
        HeroArt.blur(dot, 21, 21, 2, 1)
        assertEquals(255 / 5 / 5, dot[10 * 21 + 10] and 255)
        assertEquals(255 / 5 / 5, dot[8 * 21 + 12] and 255)
        assertEquals(0, dot[10 * 21 + 14] and 255)
    }

    @Test fun logoIsTrimmedAndDarkOnesAreSpotted() {
        val w = 60; val h = 40
        val px = IntArray(w * h)
        for (y in 10 until 30) for (x in 5 until 45) if ((x / 4) % 2 == 0) px[y * w + x] = 0xFF101010.toInt()
        val look = HeroArt.inspect(px, w, h)
        assertNotNull(look)
        assertEquals(10, look!!.top); assertEquals(30, look.bottom); assertTrue(look.left in 5..8)
        assertTrue(look.dark)
        // A pure red logo is bright enough as it is.
        for (i in px.indices) if (px[i] != 0) px[i] = 0xFFE50914.toInt()
        assertFalse(HeroArt.inspect(px, w, h)!!.dark)
    }

    @Test fun aDarkBadgeWithBrightLettersKeepsItsColours() {
        val w = 60; val h = 40
        val px = IntArray(w * h)
        for (y in 10 until 30) for (x in 5 until 45) if ((x + y) % 3 != 0) px[y * w + x] = if (x % 5 == 0) 0xFFFFFFFF.toInt() else 0xFF20301C.toInt()
        assertFalse(HeroArt.inspect(px, w, h)!!.dark)
    }

    @Test fun aSolidBlockOrNothingIsNotALogo() {
        assertNull(HeroArt.inspect(IntArray(50 * 50), 50, 50))
        assertNull(HeroArt.inspect(IntArray(50 * 50) { -1 }, 50, 50))
    }

    @Test fun logoFitsItsSpace() {
        assertEquals(560 to 70, HeroArt.fit(800, 100, 560f, 172f))
        assertEquals(172 to 172, HeroArt.fit(300, 300, 560f, 172f))
    }
}
