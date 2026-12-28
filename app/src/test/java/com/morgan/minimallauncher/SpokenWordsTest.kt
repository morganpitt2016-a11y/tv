package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpokenWordsTest {
    @Test fun whatYouAskedForWithoutTheAsking() {
        assertEquals("The Covenant", SpokenWords.tidy("Search for The Covenant."))
        assertEquals("Gladiator", SpokenWords.tidy("Play Gladiator!"))
        assertEquals("Finding Nemo", SpokenWords.tidy("Finding Nemo."))
        assertEquals("Watchmen", SpokenWords.tidy("Watchmen"))
        assertEquals("Find", SpokenWords.tidy("Find"))
    }

    @Test fun misheardTitlesAreFoundByTheirSound() {
        val titles = listOf("lone star", "lone survivor", "the ivory game", "peaky blinders", "eight below", "blinded by the light", "fury", "the covenant")
        assertEquals("lone survivor", SpokenWords.closest("Loans of Iver", titles.asSequence()))
        assertEquals("peaky blinders", SpokenWords.closest("Eighty blinders", titles.asSequence()))
        assertNull(SpokenWords.closest("Oppenheimer", titles.asSequence()))
        assertNull(SpokenWords.closest("Furry", titles.asSequence()))
    }

    @Test fun numbersAsTheyreWrittenInTitles() {
        assertEquals("12 Strong", SpokenWords.figures("Twelve Strong"))
        assertEquals("13 Hours", SpokenWords.figures("Thirteen Hours"))
        assertEquals("28 Days Later", SpokenWords.figures("Twenty-eight Days Later"))
        assertEquals("1917", SpokenWords.figures("Nineteen seventeen"))
        assertEquals("300", SpokenWords.figures("Three hundred"))
        assertEquals("101 Dalmatians", SpokenWords.figures("One hundred and one Dalmatians"))
        assertEquals("21 Jump Street", SpokenWords.figures("Twenty one Jump Street"))
        assertNull(SpokenWords.figures("The Covenant"))
    }
}
