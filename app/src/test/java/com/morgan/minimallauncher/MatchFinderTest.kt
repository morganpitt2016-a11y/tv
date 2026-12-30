package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Watch Live opens the channel really showing the match. The listings are Dodgy Box's own from 30 December 2026. */
class MatchFinderTest {
    private val min = 60_000L; private val hour = 60 * min
    private val kickOff = 100 * hour
    private val now = kickOff + 80 * min
    private val follow = Sport.Follow("soccer/eng.1", null, "Premier League", "Premier League", "", null, "")
    private fun match(home: String, away: String, state: String = "in") = Sport.Match("m_$home", kickOff, "$home v $away", home, away, "", "", "2", "2", state, "80'", "",
        null, null, true, follow)
    private fun ch(name: String, vararg p: LiveGuide.Programme) = name to LiveGuide.Channel(name, name, null, p.toList())
    private fun prog(title: String, desc: String, start: Long, stop: Long) = LiveGuide.Programme(title, desc, start, stop, null, "")
    private val villa = match("Aston Villa", "Liverpool")

    private val tonight = listOf(
        ch("skysp main event", prog("Premier League", "Highlights of Aston Villa v Liverpool and the evening's other games.", now - 15 * min, now + 90 * min)),
        ch("skysp cricket", prog("Live Premier League", "Ipswich Town v Chelsea (Kick-off 8.15pm). Coverage of the top-flight match from Portman Road.", kickOff - 75 * min, now + 90 * min)),
        ch("skysp news", prog("Soccer Special", "Aston Villa v Liverpool, Ipswich Town v Chelsea and more as the goals go in.", kickOff - 75 * min, now + 60 * min)),
        ch("skysp premier league", prog("Live Premier League", "Aston Villa v Liverpool (Kick-off 8.15pm). Coverage of the top-flight match at Villa Park.", kickOff - 135 * min, now + 90 * min)),
        "sky sports plus event 1" to null)

    @Test fun theChannelShowingTheMatchIsPicked() {
        assertEquals("skysp premier league", MatchFinder.pick(villa, tonight, now))
        assertEquals("skysp cricket", MatchFinder.pick(match("Ipswich Town", "Chelsea"), tonight, now))
        assertNull(MatchFinder.pick(match("Crystal Palace", "AFC Bournemouth"), tonight, now))
    }

    @Test fun highlightsAfterwardsAreNotTheMatch() {
        val later = prog("Premier League Highlights", "Aston Villa v Liverpool", kickOff + 4 * hour, kickOff + 5 * hour)
        assertFalse(MatchFinder.shows(later, villa, now))
        assertFalse(MatchFinder.shows(later, villa, kickOff + 4 * hour + min))
    }

    @Test fun theRadioIsNotAChannelToWatch() {
        val talk = LiveGuide.Channel("TalkSport.uk", "talkSPORT", null, listOf(prog("Kick Off - Aston Villa v Liverpool", "", kickOff - 75 * min, now + 30 * min)))
        assertNull(Sport.channelFor(villa, listOf(talk)))
        val tv = LiveGuide.Channel("bbc", "BBC One", null, talk.programmes)
        assertEquals("BBC One", Sport.channelFor(villa, listOf(talk, tv))?.name)
        assertFalse(LiveGuide.isRadio("x", "Talking Pictures TV"))
    }

    @Test fun theMatchBeingWatchedIsNeverAnnounced() {
        val other = match("Ipswich Town", "Chelsea")
        val both = listOf(villa, other)
        val sky = "SkySp Premier League UHD"
        assertEquals(setOf(villa.id), LiveScores.couldBeOn(both, sky, "Live Premier League Aston Villa v Liverpool (Kick-off 8.15pm). Coverage of the top-flight match."))
        // It doesn't say which, or there's no listing: neither is announced.
        assertEquals(setOf(villa.id, other.id), LiveScores.couldBeOn(both, sky, "Live Premier League Coverage of a top-flight match."))
        assertEquals(setOf(villa.id, other.id), LiveScores.couldBeOn(both, sky, null))
        // Something else is on: the goals still come through.
        assertTrue(LiveScores.couldBeOn(both, "SkySp Cricket FHD", "Live Cricket England v Australia, day two.").isEmpty())
        assertTrue(LiveScores.couldBeOn(both, "UK: BBC ONE FHD", "The Repair Shop").isEmpty())
    }

    @Test fun skySpIsSkySports() {
        assertEquals("sky sports premier league", TextMatch.normalise("SkySp Premier League UHD"))
        assertEquals("sky sports main event", TextMatch.normalise("Sky Sports Main Event"))
        assertEquals("sky news", TextMatch.normalise("Sky News HD"))
        assertEquals(1, Sport.liveNamed(listOf(live(2, "SkySp Football FHD"), live(1, "SkySp Main Event UHD")), "Sky Sports Main Event") { true }?.id)
    }

    private fun live(id: Int, name: String) = Xtream.Live(id, id, name, null, "1")

    @Test fun theSharpestCopyComesFirst() {
        val copies = listOf(live(1, "SkySp Main Event SD"), live(2, "SkySp Main Event HD"), live(3, "SkySp Main Event FHD"), live(4, "SkySp Main Event UHD"))
        assertEquals(listOf(4, 3, 2, 1), Xtream.sharpestFirst(copies).map { it.id })
        assertEquals(1, copies.map { Xtream.stationKey(it.name) }.distinct().size)
        assertTrue(Xtream.stationKey("SkySp Football FHD") != Xtream.stationKey("SkySp Premier League FHD"))
    }

    @Test fun aGuideChannelIsFoundAmongThousandsQuickly() {
        val many = (1..30_000).map { live(it, "XX ~ Channel number $it HD") } + live(40_001, "BBC One London FHD") + live(40_002, "UK: BBC ONE FHD") + live(40_003, "ITV 1 HD") + live(40_004, "CH4 FHD")
        var asked = 0
        val same = { _: String -> asked++; true }
        val t0 = System.nanoTime()
        assertEquals(40_002, Sport.liveNamed(many, "BBC One", same)?.id)
        assertEquals(40_003, Sport.liveNamed(many, "ITV1", same)?.id)
        assertEquals(0, asked)          // an exact name never needs the whole guide
        assertTrue("took ${(System.nanoTime() - t0) / 1_000_000} ms", System.nanoTime() - t0 < 3_000_000_000L)
        assertNull(Sport.liveNamed(many, "Quest", same))
    }
}
