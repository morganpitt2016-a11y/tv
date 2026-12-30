package com.morgan.minimallauncher

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** The faults the 30 December read-through found, one test each where it can be tested without a TV. */
class ReviewFixesTest {

    // ---------- Spoilers ----------

    @Test fun onlyTheMatchThatWasRecordedIsHidden() {
        val terms = listOf("South Africa", "New Zealand")
        assertTrue(Shield.covers(terms, "New Zealand", "South Africa"))
        assertFalse(Shield.covers(terms, "South Africa", "Ireland"))
        assertTrue(Shield.covers(listOf("Man Utd", "Spurs"), "Manchester United", "Tottenham Hotspur"))
        assertFalse(Shield.covers(listOf("Man Utd", "Spurs"), "Manchester City", "Tottenham Hotspur"))
        assertTrue(Shield.covers(listOf("Leeds", "Brighton"), "Leeds United", "Brighton & Hove Albion"))
        assertFalse(Shield.covers(emptyList(), "Leeds United", "Everton"))
    }

    @Test fun theScoresStayUpForOtherMatches() {
        val on = "premier league: manchester united v newcastle united live coverage"
        assertTrue(LiveScores.isOn(on, "Manchester United", "Newcastle United"))
        assertFalse(LiveScores.isOn(on, "Leeds United", "Manchester City"))
        assertTrue(LiveScores.isOn("live: spurs v wolves", "Tottenham Hotspur", "Wolverhampton Wanderers"))
    }

    // ---------- Places in films ----------

    @Test fun aNewPasswordKeepsYourPlace() {
        val old = "http://box.example:8080/movie/me/old/123.mkv"; val new = "http://box.example:8080/movie/me/new/123.mkv"
        assertEquals(WatchHistory.place(old), WatchHistory.place(new))
        assertNotEquals(WatchHistory.place(old), WatchHistory.place("http://box.example:8080/series/me/old/123.mkv"))
        assertNotEquals(WatchHistory.place(old), WatchHistory.place("http://other.example/movie/me/old/123.mkv"))
        assertNotEquals(WatchHistory.place(old), WatchHistory.place("http://box.example:8080/movie/me/old/124.mkv"))
    }

    // ---------- Two TVs in step ----------

    private fun list(vararg ids: String) = JSONObject().put("t", "s").put("v", JSONArray(ids.map { JSONObject().put("id", it) }).toString())
    private fun ids(o: JSONObject) = JSONArray(o.getJSONObject("my_list").getString("v")).let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id") } }.toSet()

    @Test fun myListJoinsWhatBothTvsDid() {
        fun with(l: JSONObject) = JSONObject().put("my_list", l)
        val out = Sync.merge(with(list("a", "b", "c")), with(list("new here", "a", "b")), with(list("new there", "b", "c")))
        assertEquals(setOf("new here", "new there", "b"), ids(out))
    }

    @Test fun favouriteChannelsJoinToo() {
        fun with(v: String) = JSONObject().put("fav_live", JSONObject().put("t", "s").put("v", v))
        val out = Sync.merge(with("1,2"), with("1,2,3"), with("2,4")).getJSONObject("fav_live").getString("v").split(",").toSet()
        assertEquals(setOf("2", "3", "4"), out)
    }

    @Test fun oneTvsChangeWinsOverNoChange() {
        fun with(v: String) = JSONObject().put("x", JSONObject().put("t", "s").put("v", v))
        assertEquals("mine", Sync.merge(with("was"), with("mine"), with("was")).getJSONObject("x").getString("v"))
        assertEquals("theirs", Sync.merge(with("was"), with("was"), with("theirs")).getJSONObject("x").getString("v"))
    }

    @Test fun renamingSomeoneBringsEverythingAlong() {
        val tv = FakeTv(); val p = tv.getSharedPreferences("launcher_settings", 0)
        p.edit().putString("fav_live@Sam", "1,2").putString("watch_list_Sam", "[]").putInt("pos_1@Sam", 90).putString("fav_live@Samira", "9").apply()
        ProfileManager.moveKept(tv, "Sam", "Sammy", "Sammy")
        assertEquals("1,2", p.getString("fav_live@Sammy", null))
        assertEquals("[]", p.getString("watch_list_Sammy", null))
        assertEquals(90, p.getInt("pos_1@Sammy", 0))
        assertEquals("9", p.getString("fav_live@Samira", null))
        assertFalse(p.contains("fav_live@Sam"))
    }

    // ---------- The calendar ----------

    private val london = TimeZone.getTimeZone("Europe/London")
    private fun at(y: Int, m: Int, d: Int, h: Int = 9) = Calendar.getInstance(london).apply { clear(); set(y, m - 1, d, h, 0) }.timeInMillis
    private fun days(first: Long, rule: String, to: Long) = CalendarFeed.occurrences(first, rule, first, to, london)
        .map { t -> Calendar.getInstance(london).apply { timeInMillis = t }.let { "${it.get(Calendar.DAY_OF_MONTH)}/${it.get(Calendar.MONTH) + 1} ${it.get(Calendar.HOUR_OF_DAY)}" } }

    @Test fun weeklyOnSeveralDays() {
        // Friday 1 January 2027 is the start: the Monday before it doesn't count.
        assertEquals(listOf("1/1 9", "4/1 9", "8/1 9", "11/1 9"), days(at(2027, 1, 1), "FREQ=WEEKLY;BYDAY=MO,FR;COUNT=4", at(2027, 3, 1)))
        assertEquals(listOf("1/1 9", "15/1 9", "29/1 9"), days(at(2027, 1, 1), "FREQ=WEEKLY;INTERVAL=2", at(2027, 2, 5)))
    }

    @Test fun theThirtyFirstSkipsShortMonths() =
        assertEquals(listOf("31/1 9", "31/3 9", "31/5 9"), days(at(2027, 1, 31), "FREQ=MONTHLY", at(2027, 6, 15)))

    @Test fun theSecondTuesdayAndTheLastFriday() {
        assertEquals(listOf("12/1 9", "9/2 9", "9/3 9"), days(at(2027, 1, 12), "FREQ=MONTHLY;BYDAY=2TU", at(2027, 4, 1)))
        assertEquals(listOf("29/1 9", "26/2 9", "26/3 9"), days(at(2027, 1, 29), "FREQ=MONTHLY;BYDAY=-1FR", at(2027, 4, 1)))
    }

    @Test fun nineStaysNineWhenTheClocksChange() =
        assertEquals(listOf("27/3 9", "28/3 9", "29/3 9"), days(at(2027, 3, 27), "FREQ=DAILY;UNTIL=20270329", at(2027, 5, 1)))

    @Test fun datesTakenOutMovedOrCalledOff() {
        val feed = """
            BEGIN:VEVENT
            UID:gym
            SUMMARY:Gym
            DTSTART;TZID=Europe/London:20270104T090000
            RRULE:FREQ=WEEKLY;COUNT=4
            EXDATE;TZID=Europe/London:20270111T090000
            BEGIN:VALARM
            SUMMARY:Reminder
            END:VALARM
            END:VEVENT
            BEGIN:VEVENT
            UID:gym
            SUMMARY:Gym (late)
            RECURRENCE-ID;TZID=Europe/London:20270118T090000
            DTSTART;TZID=Europe/London:20270118T180000
            END:VEVENT
            BEGIN:VEVENT
            UID:gym
            SUMMARY:Gym
            STATUS:CANCELLED
            RECURRENCE-ID;TZID=Europe/London:20270125T090000
            DTSTART;TZID=Europe/London:20270125T090000
            END:VEVENT
        """.trimIndent()
        val out = CalendarFeed.parse(feed, now = at(2027, 1, 3)).sortedBy { it.start }
        assertEquals(listOf("Gym" to at(2027, 1, 4), "Gym (late)" to at(2027, 1, 18, 18)), out.map { it.title to it.start })
    }

    // ---------- Pairing ----------

    @org.junit.Before @org.junit.After fun clean() { Pairing.cancel(); Pairing.forgetAsks() }

    @Test fun aPhoneCantKeepPuttingCodesOnTheScreen() {
        val shown = (1..20).count { Pairing.cancel(); Pairing.request().isNotEmpty() }
        assertTrue("$shown codes", shown in 1..8)
    }
}
