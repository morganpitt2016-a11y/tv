package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** The room's colour from made-up pictures (96 x 54, as they're read off the screen). */
class ColourEngineTest {
    private val w = 96; private val h = 54
    private class Room : PhilipsLights.Sink {
        val said = ArrayList<IntArray>()
        override fun colour(r: Int, g: Int, b: Int) { said += intArrayOf(r, g, b) }
        val now get() = said.last()
    }
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun picture(at: (Int, Int) -> Int) = IntArray(w * h) { at(it % w, it / w) }
    private var time = 10_000L
    /** Shows [frames] of a picture, 80 ms apart, with the light gliding every 40 ms as it does on the TV. */
    private fun ColourEngine.show(frames: Int = 25, at: (Int) -> IntArray) { for (f in 0 until frames) { frame(at(f), w * h, w); time += 40; step(); time += 40; step() } }
    private fun engine(room: Room) = ColourEngine(room).also { it.clock = { time }; it.driven = true }
    private fun shows(at: (Int, Int) -> Int): IntArray { val room = Room(); engine(room).show { picture(at) }; return room.now }
    /** Hue in degrees and how much colour there is, as light. */
    private fun hue(c: IntArray) = FloatArray(3).also { ColourEngine.toHsv(c[0], c[1], c[2], it) }

    @Test fun ourHsvIsTheUsualOne() {
        for ((c, want) in listOf(rgb(255, 0, 0) to 0f, rgb(255, 255, 0) to 60f, rgb(0, 255, 0) to 120f, rgb(0, 0, 255) to 240f, rgb(255, 0, 128) to 329.9f)) {
            val o = FloatArray(3); ColourEngine.toHsv(c shr 16 and 255, c shr 8 and 255, c and 255, o)
            assertEquals(want, o[0], .2f); assertEquals(c, ColourEngine.fromHsv(o))
        }
        val o = FloatArray(3)
        for (r in 0..255 step 15) for (g in 0..255 step 15) for (b in 0..255 step 15) { ColourEngine.toHsv(r, g, b, o); assertEquals(rgb(r, g, b), ColourEngine.fromHsv(o)) }
    }
    @Test fun greyIsWhiteAndBlackIsDark() {
        shows { _, _ -> rgb(128, 128, 128) }.let { assertTrue(it.toList().toString(), hue(it)[1] < .12f && it[0] > 60) }
        assertEquals(0, shows { _, _ -> rgb(6, 6, 6) }.maxOrNull())
    }
    /** One flat colour on screen: the light has that colour's own hue and strength of colour. */
    @Test fun aPlainColourIsThatColour() {
        fun light(v: Int) = Math.pow(v / 255.0, 2.3)
        for (c in listOf(intArrayOf(200, 40, 30), intArrayOf(220, 130, 40), intArrayOf(40, 160, 60), intArrayOf(40, 90, 200), intArrayOf(60, 170, 180), intArrayOf(150, 60, 170))) {
            val got = shows { _, _ -> rgb(c[0], c[1], c[2]) }
            val m = got.maxOrNull()!!.toDouble(); val n = light(c.maxOrNull()!!)
            for (i in 0..2) assertTrue("${c.toList()} came out as ${got.toList()}", abs(got[i] / m - light(c[i]) / n) < .12)
        }
    }
    /** A red coat in a snowy street: the more of the picture it fills the redder the room, with no jump on the way. */
    @Test fun colourComesInGradually() {
        var last = -1f
        for (width in 0..w step 4) {
            val s = hue(shows { x, _ -> if (x < width) rgb(190, 25, 25) else rgb(170, 170, 170) })[1]
            if (last >= 0) assertTrue("at $width: $last to $s", s >= last - .03f && s - last < .3f)
            last = s
        }
        assertTrue(last > .9f)
    }
    /** Blue sky over orange sand, the horizon wobbling about the middle: the room doesn't flip between them. */
    @Test fun aWobblingHorizonDoesntFlipTheRoom() {
        val room = Room(); val e = engine(room)
        e.show(60) { f -> val line = h / 2 + (if (f / 3 % 2 == 0) 3 else -3); picture { _, y -> if (y < line) rgb(60, 120, 210) else rgb(205, 125, 50) } }
        val blue = room.said.drop(20).map { it[2] > it[0] }
        assertEquals("flips", 0, blue.zipWithNext().count { (a, b) -> a != b })
    }
    /** A strobe on screen, on and off every frame: no more than three jumps a second reach the room. */
    @Test fun aStrobeIsHeldToThreeASecond() {
        val room = Room(); val e = engine(room); val jumps = ArrayList<Long>(); var before = 0
        for (f in 0 until 60) {
            e.frame(picture { _, _ -> if (f % 2 == 0) rgb(8, 8, 8) else rgb(240, 240, 240) }, w * h, w)
            val v = room.said.lastOrNull()?.maxOrNull() ?: 0
            if (v - before > 60) jumps += time
            before = v; time += 40; e.step(); before = max(before, room.said.lastOrNull()?.maxOrNull() ?: 0); time += 40; e.step(); before = room.said.lastOrNull()?.maxOrNull() ?: 0
        }
        for (t in jumps) assertTrue("${jumps.size} in all", jumps.count { it in t until t + 1_000 } <= 3)
    }
}
