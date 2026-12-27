package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EspnFeedTest {
    private val dec27 = 1798329600000L          // 27 Dec 2026, midnight UTC
    private val day = 86_400_000L

    @Test fun monthsRunAcrossNewYear() {
        assertEquals(listOf("202611", "202612", "202701", "202702", "202703"), EspnFeed.months(dec27 - 30 * day, dec27 + 75 * day))
    }

    @Test fun oneDayIsOneMonth() = assertEquals(listOf("202612"), EspnFeed.months(dec27, dec27))

    @Test fun lastDayOfALongMonthDoesNotSkipFebruary() {
        val jan31 = dec27 + 35 * day
        assertEquals(listOf("202701", "202702", "202703"), EspnFeed.months(jan31, jan31 + 30 * day))
    }

    @Test fun aRefusalIsTriedAtTheOtherAddress() {
        assertTrue(EspnFeed.worthAskingElsewhere("HTTP 403"))
        assertTrue(EspnFeed.worthAskingElsewhere("HTTP 503"))
        assertTrue(EspnFeed.worthAskingElsewhere(null))
        assertFalse(EspnFeed.worthAskingElsewhere("HTTP 404"))
        assertFalse(EspnFeed.worthAskingElsewhere("HTTP 400"))
    }

    @Test fun ourWebNameSaysNothingAboutWhoYouAre() {
        assertFalse(Net.USER_AGENT.contains("github", true))
        assertFalse(Net.USER_AGENT.contains("morgan", true))
    }
}
