package com.morgan.minimallauncher

import com.morgan.minimallauncher.RoomCues.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random

class RoomCuesTest {
    private val rate = 16_000
    /** [seconds] of hiss at [level], with a bang (a sharp start, then dying away over [fade] s) at each of [bangs] ms. */
    private fun sound(seconds: Int, level: Float, bangs: List<Int> = emptyList(), loud: Float = .6f, fade: Float = .05f): FloatArray {
        val rnd = Random(7)
        val x = FloatArray(seconds * rate) { (rnd.nextFloat() * 2 - 1) * level }
        for (ms in bangs) for (i in ms * 16 until x.size) x[i] += (rnd.nextFloat() * 2 - 1) * loud * exp(-(i - ms * 16) / (fade * rate))
        return x
    }
    /** Heard two seconds at a time, as the film is, 40 s ahead of you. */
    private fun RoomCues.play(x: FloatArray, from: Long = 100_000, labels: (Int) -> Map<String, Float>? = { null }) = apply {
        for (w in 0 until x.size / (2 * rate)) hear(from + w * 2_000L, labels(w), x.copyOfRange(w * 2 * rate, (w + 1) * 2 * rate), rate, from + w * 2_000L - 40_000)
    }
    private val gunfire = mapOf("Gunshot, gunfire" to .7f)
    private fun near(want: List<Int>, got: List<RoomCues.Moment>, from: Long = 100_000) {
        assertEquals(want.size, got.size)
        want.zip(got).forEach { (w, g) -> assertTrue("$w against ${g.at - from}", abs(from + w - g.at) <= 20) }
    }

    @Test fun everyGunshotIsFoundWhereItHappens() {
        val shots = listOf(300, 700, 1200, 1990, 2600, 3500)
        near(shots, RoomCues(false).play(sound(4, .01f, shots)) { gunfire }.moments(Kind.SHOT))
    }
    @Test fun aMachineGunIsShotByShot() {
        val shots = List(12) { 400 + it * 110 }
        near(shots, RoomCues(false).play(sound(2, .01f, shots, fade = .03f)) { gunfire }.moments(Kind.SHOT))
    }
    @Test fun aShotJumpsUpAndTheRoomDropsBackBehindIt() {
        val c = RoomCues(false).play(sound(4, .01f, listOf(500))) { gunfire }; val at = c.moments(Kind.SHOT).single().at
        assertTrue(c.look(at + 50)!!.mix > .9f)
        c.look(at + 400)!!.let { assertTrue(it.mix < .15f && it.dim < .4f) }
        assertTrue("sinks just before it", c.look(at - 100)!!.dim < .5f)
        assertNull(c.look(at - 600)); assertNull(c.look(at + 2_600))
    }
    /** What a light does through a burst in a sunlit scene, 50 times a second: a flash is a clear rise and fall (a tenth of full, as broadcasters count it). */
    @Test fun aBurstNeverFlashesMoreThanThreeTimesASecond() {
        for (gap in listOf(60, 90, 110, 170, 260, 340)) {
            val c = RoomCues(false).play(sound(6, .01f, List(4_000 / gap) { 1_000 + it * gap }, fade = .03f)) { gunfire }
            val from = c.moments(Kind.SHOT).first().at - 600
            val lit = List(330) { i -> c.look(from + i * 20)?.let { l -> (.56f * l.dim).let { it + (l.level - it) * l.mix } } ?: .56f }.map { Math.pow(it.toDouble(), 1.3) }
            val peaks = ArrayList<Int>(); var low = lit[0]; var high = lit[0]; var up = false
            lit.forEachIndexed { i, v ->
                if (up) { if (v > high) high = v; if (v < high - .1) { up = false; low = v } }
                else { if (v < low) low = v; if (v > low + .1) { up = true; high = v; peaks += i } }
            }
            assertTrue("shots $gap ms apart: seen ${peaks.size}", peaks.size >= 6)
            for (p in peaks) assertTrue("shots $gap ms apart", peaks.count { it in p until p + 50 } <= 3)
            assertTrue("dark enough between them", lit.subList(60, 200).minOrNull()!! < .2)
        }
    }
    @Test fun neverMoreThanThreeFullFlashesASecond() {
        val c = RoomCues(false).play(sound(6, .01f, List(50) { 100 + it * 110 }, fade = .03f)) { gunfire }
        val full = c.moments(Kind.SHOT).filter { it.full }
        assertTrue(full.size > 8)
        for (a in full) assertTrue(full.count { it.at in a.at until a.at + 1_000 } <= 3)
    }
    @Test fun bangsThatArentGunsOrExplosionsAreLeftAlone() =
        assertNull(RoomCues(false).play(sound(4, .01f, listOf(500, 2500))) { mapOf("Door" to .9f, "Explosion" to .2f) }.look(100_520))

    @Test fun anExplosionHitsWhiteAndBurnsDownToEmbers() {
        val c = RoomCues(false).play(sound(6, .01f, listOf(1500), fade = .8f)) { if (it < 2) mapOf("Explosion" to .8f) else emptyMap() }
        near(listOf(1500), c.moments(Kind.BLAST))
        val at = c.moments(Kind.BLAST)[0].at
        assertNull(c.look(at - 100))
        val hit = c.look(at + 40)!!; assertTrue(hit.b > 200 && hit.level > .95f && hit.mix > .9f)
        val fire = c.look(at + 800)!!; assertTrue(fire.r > 240 && fire.g in 90f..170f && fire.b < 60)
        val embers = c.look(at + 2_400)!!; assertTrue(embers.g < 80 && embers.level < .4f)
        assertNull(c.look(at + 5_000))
    }
    @Test fun anExplosionOnTheJoinIsOneExplosion() =
        near(listOf(1960), RoomCues(false).play(sound(6, .01f, listOf(1960), fade = 1f)) { if (it == 0) emptyMap() else mapOf("Explosion" to .8f) }.moments(Kind.BLAST))
    @Test fun thunderIsLeftToTheStorm() =
        assertTrue(RoomCues(false).play(sound(4, .01f, listOf(500), fade = .8f)) { mapOf("Thunder" to .8f, "Explosion" to .5f) }.moments(Kind.BLAST).isEmpty())

    @Test fun aHelicopterPulsesWhileItsThere() {
        val c = RoomCues(false).play(sound(12, .1f)) { if (it in 1..4) mapOf("Helicopter" to .7f) else emptyMap() }
        val r = c.moments(Kind.ROTOR).single()
        assertEquals(102_000L, r.at); assertEquals(110_000L, r.until)
        val dims = (105_000L until 106_000 step 40).map { c.look(it)?.dim ?: 1f }
        assertTrue(dims.min() < .6f && dims.max() > .95f)
        assertNull(c.look(111_000))
        assertTrue(RoomCues(false).play(sound(6, .1f)) { if (it == 1) mapOf("Helicopter" to .7f) else emptyMap() }.moments(Kind.ROTOR).isEmpty())
    }

    @Test fun aScareIsSeenComing() {
        val c = RoomCues(true).play(sound(30, .001f, listOf(20_300), fade = .8f))
        near(listOf(20_300), c.moments(Kind.SCARE))
        val at = c.moments(Kind.SCARE)[0].at
        assertNull(c.look(at - 14_500))
        // Down without a step anyone would see, then black, then white, then the film again.
        val down = (at - 14_000 until at - 500 step 40).map { c.look(it)?.dim ?: 1f }
        down.zipWithNext { a, b -> assertTrue(b <= a + .001f && a - b < .01f) }
        assertTrue(down.last() < .2f)
        c.look(at - 300)!!.let { assertEquals(0f, it.level, .001f); assertEquals(1f, it.mix, .001f) }
        c.look(at + 60)!!.let { assertEquals(1f, it.level, .001f); assertEquals(255f, it.b, .1f) }
        assertEquals(0f, c.look(at + 400)!!.level, .001f)
        assertNull(c.look(at + 2_100))
        assertTrue(c.covers(at - 5_000)); assertFalse(c.covers(at - 16_000))
    }
    @Test fun onlyHauntedFilmsDoThat() = assertTrue(RoomCues(false).play(sound(30, .001f, listOf(20_300), fade = .8f)).moments(Kind.SCARE).isEmpty())
    @Test fun aClickInTheQuietIsNoScare() = assertTrue(RoomCues(true).play(sound(30, .001f, listOf(20_300), fade = .004f)).moments(Kind.SCARE).isEmpty())
    @Test fun aLoudSceneIsNoScare() = assertTrue(RoomCues(true).play(sound(30, .05f, listOf(20_300), fade = .8f)).moments(Kind.SCARE).isEmpty())
    @Test fun aScareFoundLateStartsFromWhereYouAre() {
        val x = sound(30, .001f, listOf(20_300), fade = .8f); val c = RoomCues(true)
        for (w in 0 until 15) c.hear(w * 2_000L, null, x.copyOfRange(w * 2 * rate, (w + 1) * 2 * rate), rate, 16_000)
        assertEquals(16_500L, c.moments(Kind.SCARE).single().from)
    }

    @Test fun hearingItAgainDoesntDoubleIt() {
        val shots = listOf(300, 700, 1200, 2600); val x = sound(4, .01f, shots)
        val c = RoomCues(false).play(x) { gunfire }
        c.jumped(); c.play(x) { gunfire }
        near(shots, c.moments(Kind.SHOT))
    }
    @Test fun whichFilms() {
        assertTrue(RoomCues.suits("War, History")); assertTrue(RoomCues.suits("")); assertFalse(RoomCues.suits("Comedy, Romance"))
        assertTrue(RoomCues.haunts("Horror, Mystery")); assertFalse(RoomCues.haunts("Action, War")); assertFalse(RoomCues.haunts(""))
    }
}
