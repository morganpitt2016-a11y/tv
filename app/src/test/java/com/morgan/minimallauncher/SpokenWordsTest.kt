package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenWordsTest {
    @Test fun whatYouAskedForWithoutTheAsking() {
        assertEquals("The Covenant", SpokenWords.tidy("Search for The Covenant."))
        assertEquals("Gladiator", SpokenWords.tidy("Play Gladiator!"))
        assertEquals("Finding Nemo", SpokenWords.tidy("Finding Nemo."))
        assertEquals("Watchmen", SpokenWords.tidy("Watchmen"))
        assertEquals("Find", SpokenWords.tidy("Find"))
    }

    private val library = listOf("the mentalist", "x men", "x men the last stand", "men in black", "the list", "schindlers list", "mean girls", "the mechanic",
        "the specialist", "the analyst", "mindhunter", "man of steel", "lone star", "lone survivor", "the ivory game", "peaky blinders", "eight below",
        "blinded by the light", "fury", "the covenant", "prison break", "breaking bad", "the bear", "the wire", "the boys", "gladiator", "gladiator ii",
        "the lord of the rings the two towers", "the lord of the rings the return of the king", "oppenheimer")
    private fun ask(heard: String) = SpokenWords.rank(heard, library, library.map { SpokenWords.sounds(it) })
    private fun plays(heard: String) = ask(heard).takeIf { SpokenWords.certain(it) }?.first()?.title

    @Test fun misheardTitlesAreFoundByTheirSound() {
        assertEquals("the mentalist", plays("the men's list"))              // it played X-Men: The Last Stand
        assertEquals("lone survivor", plays("Loans of Iver"))
        assertEquals("peaky blinders", plays("Eighty blinders"))
        assertEquals("prison break", plays("prison brake"))
        assertEquals("the bear", plays("the bare"))
        assertEquals("fury", plays("Furry"))
    }

    @Test fun playRunIntoTheTitle() {
        val more = library + listOf("slow horses", "the sopranos", "ozark", "sherlock", "late night", "the hurt locker")
        fun plays(heard: String) = SpokenWords.rank(heard, more, more.map { SpokenWords.sounds(it) }, run = true).takeIf { SpokenWords.certain(it) }?.first()?.title
        // All as the TV really heard them.
        assertEquals("slow horses", plays("Place low horses."))
        assertEquals("the sopranos", plays("Plater sopranos."))
        assertEquals("ozark", plays("Playo's Ark,"))
        assertEquals("sherlock", plays("Place her lock,"))
        assertEquals("the hurt locker", plays("Played a hurt locker."))
        assertEquals("the mentalist", plays("The Mentalist"))               // and said without "play"
    }

    @Test fun noPlayHeardNeedsANearPerfectMatch() {
        val more = library + listOf("theodosia", "late night", "slow horses")
        fun plays(heard: String) = SpokenWords.certain(SpokenWords.rank(heard, more, more.map { SpokenWords.sounds(it) }, run = true), SpokenWords.need(heard))
        assertFalse(plays("They do, sir."))                 // Luther
        assertFalse(plays("Late in it."))                   // Tenet
        assertTrue(plays("Late night"))                     // said just like that
        assertTrue(plays("Place low horses."))
    }

    private val fishing = library + listOf("fishing with john", "gone fishing", "extreme fishing with robson green", "kingfishers", "about a boy", "scary movie")

    @Test fun aSubjectIsSomethingToLookThrough() {
        assertTrue(SpokenWords.several("Fishing.", fishing))
        assertTrue(SpokenWords.several("Lord of the Rings", library))
        assertFalse(SpokenWords.several("Gladiator", library))              // there's a film called just that
        assertFalse(SpokenWords.several("the men's list", library))         // misheard: goes by its sound
        assertFalse(SpokenWords.several("Kingfisher", fishing))             // only part of a word
        assertFalse(SpokenWords.several("Two Towers", library))             // only one: that's the one
    }

    @Test fun askingForAKindOfThing() {
        for (said in listOf("Fishing shows.", "Some fishing programmes", "Show me fishing programmes", "Something about fishing", "Search for fishing", "Documentaries about fishing", "Shows on fishing", "Look for fishing films"))
            assertEquals(said, "fishing", SpokenWords.topic(said))
        for (said in listOf("Fishing", "About a boy", "The Truman Show", "Good films", "Show me The Traitors", "A few good men", "Play Gladiator", "The movies"))
            assertNull(said, SpokenWords.topic(said))
    }

    @Test fun aTitleSpeltAsItWasHeardNeedsNoSounds() {
        val g = SpokenWords.spelt("Gladiator", library)!!
        assertEquals("gladiator", g.first().title)
        assertTrue(SpokenWords.certain(g))
        assertEquals("the mentalist", SpokenWords.spelt("The Mentalist.", library)!!.single().title)
        assertNull(SpokenWords.spelt("the men's list", library))
        assertNull(SpokenWords.spelt("Fishing", fishing))
    }

    @Test fun aSmallTwoIsTheSecondOne() = assertEquals("the accountant 2", TextMatch.vodKey("The Accountant² (2025)"))

    @Test fun whatWasSaidExactlyAlwaysWins() {
        assertEquals("gladiator", plays("Gladiator"))
        assertEquals("the list", plays("The List"))
        assertEquals("x men", plays("X-Men"))
    }

    @Test fun nothingIsPlayedUnlessItsClear() {
        // Two films are equally right: you choose.
        val rings = ask("Lord of the Rings")
        assertEquals(2, rings.count { it.sure >= 0.9f })
        assertEquals(false, SpokenWords.certain(rings))
        // Not in the library: nothing, not the nearest thing.
        assertNull(plays("Desperate Housewives"))
        assertNull(plays("Interstellar"))
        assertNull(plays(""))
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
