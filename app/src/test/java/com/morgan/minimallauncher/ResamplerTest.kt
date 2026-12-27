package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class ResamplerTest {
    private fun tone(hz: Double, rate: Int, n: Int = rate) = FloatArray(n) { sin(2 * PI * hz * it / rate).toFloat() }
    private fun level(x: FloatArray) = sqrt(x.drop(200).map { it * it }.average())
    /** Fed in odd-sized pieces, as the player does. */
    private fun pieces(r: Resampler, x: FloatArray, size: Int): FloatArray {
        var out = FloatArray(0); var i = 0
        while (i < x.size) { val e = minOf(i + size, x.size); out += r.run(x.copyOfRange(i, e)); i = e }
        return out
    }

    @Test fun voicesComeThrough() {
        for (rate in listOf(48_000, 44_100)) assertEquals(0.707, level(Resampler(rate).run(tone(1_000.0, rate))), 0.02)
    }

    @Test fun soundTooHighIsRemovedNotFoldedDown() {
        for (rate in listOf(48_000, 44_100)) for (hz in listOf(10_000.0, 13_000.0, 15_000.0))
            assertTrue("$hz Hz at $rate", level(Resampler(rate).run(tone(hz, rate))) < 0.01)
    }

    @Test fun lengthIsRight() {
        for (rate in listOf(48_000, 44_100, 16_000)) assertTrue(abs(pieces(Resampler(rate), tone(500.0, rate), 1_024).size - 16_000) <= 1)
    }

    @Test fun piecesGiveTheSameAsOneGo() {
        for (rate in listOf(48_000, 44_100)) {
            val x = tone(700.0, rate); val whole = Resampler(rate).run(x); val bits = pieces(Resampler(rate), x, 1_021)
            for (i in 0 until minOf(whole.size, bits.size)) assertEquals(whole[i], bits[i], 0.02f)
        }
    }
}
