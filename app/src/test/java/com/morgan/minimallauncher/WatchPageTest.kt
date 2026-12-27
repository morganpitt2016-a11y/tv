package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchPageTest {
    private fun film(id: String, art: String? = "art$id") =
        WatchCatalog.Title(id, "MOVIE", "Film $id", 2024, null, art, "", 7.0, emptyList(), emptyList())

    @Test fun bigPictureTakesSevenFilmsWithArtInOrder() {
        val list = listOf(film("1"), film("2", null)) + (3..12).map { film("$it") }
        assertEquals(listOf("1", "3", "4", "5", "6", "7", "8"), stagePick(list) { false }.map { it.id })
    }

    @Test fun bigPictureSkipsRepeatsAndFilmsYouDidNotLike() {
        val list = listOf(film("1"), film("1"), film("2"), film("3"))
        assertEquals(listOf("1", "3"), stagePick(list) { it == "Film 2" }.map { it.id })
    }

    @Test fun cardIsCutAroundTheBiggestFace() {
        val left = cardCut(listOf(CardFace(0.2f, 0.02f), CardFace(0.7f, 0.08f)), 0.4f, FloatArray(0))
        assertEquals(0.5f, left, 0.001f)
    }

    @Test fun twoFacesSideBySideBothStayIn() {
        val left = cardCut(listOf(CardFace(0.40f, 0.05f), CardFace(0.56f, 0.06f)), 0.4f, FloatArray(0))
        assertTrue(left < 0.40f && left + 0.4f > 0.56f)
        assertEquals(0.28f, left, 0.001f)
    }

    @Test fun aFaceAtTheEdgeNeverLeavesAGap() {
        assertEquals(0f, cardCut(listOf(CardFace(0.05f, 0.05f)), 0.4f, FloatArray(0)), 0.001f)
        assertEquals(0.6f, cardCut(listOf(CardFace(0.98f, 0.05f)), 0.4f, FloatArray(0)), 0.001f)
    }

    @Test fun withNoFacesTheBusiestPartIsKept() {
        val detail = FloatArray(48) { if (it in 30..40) 100f else 1f }
        val left = cardCut(emptyList(), 0.4f, detail)
        assertTrue("$left", left <= 30 / 48f && left + 0.4f >= 40 / 48f)
        assertEquals(0.3f, cardCut(emptyList(), 0.4f, FloatArray(0)), 0.001f)
    }

    @Test fun backdropBehindTheRowsIsAlwaysDark() {
        for (p in listOf(0xFFFFFFFF.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF000000.toInt())) {
            val q = duskPixel(p)
            assertEquals(255, q ushr 24)
            for (s in listOf(16, 8, 0)) assertTrue((q shr s and 255) <= 64)
        }
        val red = duskPixel(0xFFC02020.toInt())
        assertTrue((red shr 16 and 255) > (red and 255))          // it keeps the film's colour
    }

    @Test fun trailerIsTheProperOneAndOnlyARealYouTubeId() {
        assertEquals("amE57OniG9Y", WatchCatalog.pickTrailer(listOf("Clip" to "aaaaaaaaaaa", "Trailer" to "amE57OniG9Y")))
        assertEquals("aaaaaaaaaaa", WatchCatalog.pickTrailer(listOf("Clip" to "aaaaaaaaaaa")))
        assertEquals(null, WatchCatalog.pickTrailer(listOf("Trailer" to "\" onload=x")))
        assertEquals(null, WatchCatalog.pickTrailer(emptyList()))
    }

    @Test fun howFarInReadsLikeAPersonWouldSayIt() {
        assertEquals("1 hr 20 min in  ·  1 hr 16 min left", GlassDialog.soFar(4804, 9364))
        assertEquals("45 min in", GlassDialog.soFar(2700, 0))
        assertEquals("2 hr in", GlassDialog.soFar(7200, 7230))
    }

    @Test fun plansOfTheSameServiceAreOneWayToWatch() {
        assertEquals(WatchCatalog.plainName("Prime Video"), WatchCatalog.plainName("Amazon Prime Video with Ads"))
        assertEquals(WatchCatalog.plainName("Netflix"), WatchCatalog.plainName("Netflix Standard with Ads"))
        assertEquals(WatchCatalog.plainName("Prime Video"), WatchCatalog.plainName("Amazon Prime Video Free with Ads"))
        assertEquals("lionsgate+ amazon channel", WatchCatalog.plainName("Lionsgate+ Amazon Channel"))
    }

    @Test fun castThenDirectorsAndNobodyTwice() {
        fun p(n: String, part: String = "") = WatchCatalog.Person(n, part)
        val l = WatchCatalog.castOf(listOf("DIRECTOR" to p("Michael Bay"), "ACTOR" to p("John Krasinski", "Jack Silva"), "ACTOR" to p("John Krasinski", "Himself"),
            "WRITER" to p("Chuck Hogan"), "ACTOR" to p("")) + (1..30).map { "ACTOR" to p("Extra $it") })
        assertEquals("John Krasinski", l.first().name)
        assertEquals("Jack Silva", l.first().part)
        assertEquals("Director", l.last().part)
        assertEquals("Michael Bay", l.last().name)
        assertEquals(l.size, l.map { it.name }.distinct().size)
        assertTrue(l.size <= 16 && l.none { it.name.isBlank() })
    }

    @Test fun initialsAreFirstAndLastName() {
        assertEquals("JD", TileArt.initialsOf("James Badge Dale"))
        assertEquals("Z", TileArt.initialsOf("Zendaya"))
        assertEquals("", TileArt.initialsOf(""))
    }

    @Test fun kickOffSaysTheDayTheWayYouWould() {
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/London"))
            val now = 1798402200000L                    // Sunday 27 December 2026, 20:10
            val hour = 3_600_000L
            assertEquals("Today, 21:10", kickOff(now + hour, now))
            assertEquals("Tomorrow, 00:10", kickOff(now + 4 * hour, now))
            assertEquals("Wednesday, 20:10", kickOff(now + 72 * hour, now))
            assertEquals("Tue 5 Jan, 20:10", kickOff(now + 9 * 24 * hour, now))
            assertEquals("Yesterday, 20:10", kickOff(now - 24 * hour, now))
        } finally { java.util.TimeZone.setDefault(zone) }
    }

    @Test fun programmesOnTheBigPicture() {
        assertEquals("Call the Midwife", showName("Call the Midwife: Sisters in Arms"))
        assertEquals("EastEnders", showName("EastEnders"))
        assertFalse(worthStage("BBC News at Ten"))
        assertFalse(worthStage("Teleshopping"))
        assertTrue(worthStage("The Great Escape"))
        assertEquals(1963, yearIn("(1963) Allied prisoners plan a mass escape."))
        assertNull(yearIn("Quiz show."))
        assertTrue(soundsLikeFilm("Bond film reboot starring Daniel Craig and Eva Green, 2006."))
        assertTrue(soundsLikeFilm("Quentin Tarantino's Western, with Samuel L Jackson."))
        assertFalse(soundsLikeFilm("Tender: Crime drama. Vera is on track to uncover an intriguing case."))
    }

    @Test fun brightTeamColoursAreCalmed() {
        fun light(c: Int) = ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10
        assertTrue(light(HeroArt.calm(0xFFE8E8E8.toInt())) <= 95)
        assertEquals(0xFF670E36.toInt(), HeroArt.calm(0xFF670E36.toInt()))      // claret stays claret
    }

    @Test fun aCrestGivesItsTeamsColour() {
        val red = 0xFFD11317.toInt(); val white = -1; val gold = 0xFFFFCD00.toInt()
        assertEquals(red, HeroArt.crestColour(IntArray(1000) { if (it % 2 == 0) white else if (it % 10 == 1) gold else red }))
        assertNull(HeroArt.crestColour(IntArray(1000) { if (it % 2 == 0) white else 0xFF111111.toInt() }))      // black and white
        assertNull(HeroArt.crestColour(IntArray(1000)))
    }

    @Test fun aRedCrestOnRedIsSpotted() {
        val red = 0xFFD11317.toInt()
        assertTrue(HeroArt.vanishes(IntArray(100) { if (it < 90) red else -1 }, red))
        assertFalse(HeroArt.vanishes(IntArray(100) { if (it < 40) red else -1 }, red))
        assertEquals("", Sport.showable("0B1426"))
        assertEquals("87cced", Sport.showable("87cced"))
    }

    @Test fun skippingGetsFasterTheLongerYouHold() {
        val film = 2 * 3_600_000L
        assertEquals(10_000L, scrubStep(0, film))
        assertEquals(20_000L, scrubStep(10, film))
        assertEquals(48_000L, scrubStep(40, film))
        assertEquals(10_000L, scrubStep(40, 20 * 60_000L))          // a short episode doesn't fly past
    }

    @Test fun timesOnThePlayersLine() {
        assertEquals("1:00:29", playClock(3_629_000L))
        assertEquals("4:05", playClock(245_900L))
        assertEquals("0:00", playClock(-5L))
        val zone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/London"))
            assertEquals("Ends at 21:10", endsAt(3_600_000L, 1f, 1798402200000L))
            assertEquals("Ends at 20:40", endsAt(3_600_000L, 2f, 1798402200000L))
        } finally { java.util.TimeZone.setDefault(zone) }
        assertEquals("13 Hours", "13 Hours (2016)".replace(YEAR_TAG, ""))
        assertEquals("1917", "1917".replace(YEAR_TAG, ""))
    }
}
