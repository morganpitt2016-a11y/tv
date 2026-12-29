package com.morgan.minimallauncher

import com.morgan.minimallauncher.OurSubtitles.Line
import org.junit.Assert.assertEquals
import org.junit.Test

class OurSubtitlesTest {
    private val film = listOf(Line(1_000, 2_500, "[Explosion]", sound = true), Line(1_200, 3_000, "Get down!\nNow!", voice = 3),
        Line(4_000, 6_000, "Come be my shadow", sung = true), Line(7_000, 8_000, "Who's there?"))

    @Test fun soundsSongsAndVoicesSurviveSaving() = assertEquals(film, OurSubtitles.parse(OurSubtitles.toSrt(film)))
    @Test fun ordinarySubtitleFilesStillRead() =
        assertEquals(listOf(Line(1_000, 2_000, "Hello there")), OurSubtitles.parse("1\n00:00:01,000 --> 00:00:02,000\n<i>Hello</i> there\n\n"))
    @Test fun newWordsReplaceWordsAndLeaveSoundsAlone() {
        val again = listOf(Line(1_100, 3_100, "Get down now!"))
        assertEquals(listOf(film[0], again[0], film[2], film[3]), OurSubtitles.merge(film, again))
        val bang = Line(1_100, 3_600, "[Gunfire]", sound = true)
        assertEquals(listOf(film[0], bang, film[1], film[2], film[3]), OurSubtitles.merge(film, listOf(bang)))
        assertEquals(film, OurSubtitles.merge(film, emptyList()))
    }
}
