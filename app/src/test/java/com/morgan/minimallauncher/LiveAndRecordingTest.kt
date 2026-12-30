package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

/** Live TV's one connection, and what gets recorded when. */
class LiveAndRecordingTest {
    private val min = 60_000L
    private val hour = 60 * min

    /** A tiny Dodgy Box: sends each request on [redirects] times, then plays a little and closes. */
    private fun connections(redirects: Int): Int {
        val seen = AtomicInteger()
        ServerSocket(0).use { server ->
            Thread {
                try {
                    while (true) server.accept().use { s ->
                        val n = seen.incrementAndGet()
                        val input = s.getInputStream().bufferedReader()
                        while (!input.readLine().isNullOrEmpty()) Unit
                        val body = ByteArray(1880)
                        val head = if (n <= redirects) "HTTP/1.1 302 Found\r\nLocation: /next$n.ts\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                   else "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().apply { write(head.toByteArray()); if (n > redirects) write(body); flush() }
                    }
                } catch (e: Exception) {}
            }.apply { isDaemon = true }.start()
            val t = Timeshift(FakeTv(), "http://127.0.0.1:${server.localPort}/1.ts")
            t.start()
            val until = System.currentTimeMillis() + 10_000
            while (t.failed == null && System.currentTimeMillis() < until) Thread.sleep(20)
            assertEquals("ended", t.failed)
            assertEquals(1880L, t.written)
            t.stop()
        }
        return seen.get()
    }

    @Test fun aChannelIsOpenedOnce() {
        assertEquals(1, connections(redirects = 0))
        assertEquals(2, connections(redirects = 1))
    }

    private fun ch(name: String, vararg p: LiveGuide.Programme) = LiveGuide.Channel(name, name, null, p.toList())
    private fun prog(title: String, start: Long, stop: Long = start + hour, desc: String = "") = LiveGuide.Programme(title, desc, start, stop, null, "")
    private val england = listOf(RecordingRules.Rule("1", "record england", listOf("england"), emptyList(), emptyList()))

    @Test fun aProgrammeIsRecordedOnceFromTheBestChannel() {
        val now = 1_000_000_000L
        val at = now + 2 * hour
        val guide = listOf(ch("ITV1 SD", prog("England v France", at)), ch("ITV1 +1", prog("England v France", at + hour)),
            ch("ITV1 HD", prog("England v France", at)), ch("Quest HD", prog("England v France", at + 5 * hour)))
        val got = RecordingRules.pick(england, guide, now, emptyList())
        assertEquals(listOf("ITV1 HD" to at, "Quest HD" to at + 5 * hour), got.map { it.first.name to it.second.start })
        // Asked again half an hour later: nothing new.
        assertTrue(RecordingRules.pick(england, guide, now, got.map { it.second.title to it.second.start }).isEmpty())
    }

    @Test fun aProgrammeOnlyOnThePlusOneChannelIsStillRecorded() {
        val got = RecordingRules.pick(england, listOf(ch("ITV1 +1", prog("England v France", 5 * hour))), hour, emptyList())
        assertEquals(1, got.size)
    }

    @Test fun ourOwnRecordingsStartAMinuteEarly() {
        assertEquals(99 * min, TiviRecorder.alarmAt(100 * min, ours = true, now = 0))
        assertEquals(101 * min, TiviRecorder.alarmAt(100 * min, ours = false, now = 0))
        assertEquals(100 * min + 5_000, TiviRecorder.alarmAt(100 * min, ours = true, now = 100 * min))
    }

    private fun rec(id: String, start: Long, end: Long) = Recordings.Rec(id, id, "BBC One", start, end + Recordings.OVERRUN_MS, "/x/$id.ts", null, false)

    @Test fun oneRecordingMakesRoomForTheNext() {
        val a = rec("a", 0, 60 * min)
        val b = rec("b", 59 * min, 120 * min)
        assertEquals(62 * min, Recordings.endOf(a, listOf(a), 59 * min))
        assertEquals(60 * min, Recordings.endOf(a, listOf(a, b), 59 * min))
        assertEquals(122 * min, Recordings.endOf(b, listOf(a, b), 59 * min))
        assertTrue(Recordings.mustWait(b, listOf(a, b), 59 * min))
        assertFalse(Recordings.mustWait(b, listOf(a, b), 60 * min))
        assertFalse(Recordings.mustWait(a, listOf(a, b), 59 * min))
    }

    @Test fun whatCountsAsAFilmInTheListings() {
        assertTrue(filmLength(prog("Jaws", 0, 150 * min)))
        assertFalse(filmLength(prog("Jaws", 0, 30 * min)))
        assertEquals(2015, yearIn(prog("Extraction", 0, desc = "(2015) A CIA analyst…")))
        assertEquals(0, yearIn(prog("1917", 0, desc = "In 1917, two soldiers…")))
    }

    @Test fun sleepTimerStepsFromWhatItWasSetTo() {
        assertEquals(15, SleepTimer.after(0))
        assertEquals(30, SleepTimer.after(15))
        assertEquals(90, SleepTimer.after(60))
        assertEquals(0, SleepTimer.after(90))
    }

    @Test fun aFilmFromAnotherYearIsNotTheOne() {
        fun pick(year: Int, vararg names: String) = Xtream.rightYear(names.toList(), year) { it }
        assertEquals("EN - Extraction (2020)", pick(2020, "EN - Extraction (2015)", "EN - Extraction (2020)"))
        assertNull(pick(2020, "EN - Extraction (2015)"))
        assertEquals("Extraction", pick(2020, "EN - Extraction (2015)", "Extraction"))
        assertEquals("Extraction (2021)", pick(2020, "Extraction (2021)"))
        assertEquals("1917 (2019)", pick(2019, "1917 (2019)"))
        assertEquals("Blade Runner 2049", pick(2017, "Blade Runner 2049"))
        assertEquals(2019, Xtream.yearOf("1917 (2019)"))
    }

    private fun title(id: String, name: String, year: Int) = WatchCatalog.Title(id, "MOVIE", name, year, null, null, "", null, emptyList(), emptyList())

    @Test fun handPickedTitlesFindTheRightYear() {
        val found = listOf(title("1", "Extraction", 2015), title("2", "Extraction", 2020), title("3", "Extraction 2", 2023))
        assertEquals("2", WatchCatalog.rightOne(found, "Extraction", 2020)?.id)
        assertNull(WatchCatalog.rightOne(found, "Extraction", 1999))
    }

    @Test fun myListKeepsEverythingYouAdd() {
        val tv = FakeTv()
        for (i in 1..80) assertTrue(WatchCatalog.toggleMyList(tv, title("t$i", "Film $i", 2000)))
        assertFalse(WatchCatalog.toggleMyList(tv, title("t5", "Film 5", 2000)))
        val saved = org.json.JSONArray(Prefs.string(tv, "watch_list_" + ProfileManager.activeKey(tv)))
        assertEquals(79, saved.length())
        assertEquals("t80", saved.getJSONObject(0).getString("id"))
    }
}
