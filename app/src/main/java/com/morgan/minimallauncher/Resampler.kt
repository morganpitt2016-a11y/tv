package com.morgan.minimallauncher

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Brings a film's sound (48 or 44.1 kHz) down to the 16 kHz the speech engine hears. Everything too high for 16 kHz is
 * taken out first; just skipping samples would fold hiss, cymbals and "s" sounds back down on top of the voices.
 * Keeps its place between calls, so a stream can be fed in pieces of any size.
 */
class Resampler(rate: Int, private val out: Int = 16_000) {
    private val step = rate.toDouble() / out
    private val taps: FloatArray = if (rate <= out) floatArrayOf(1f) else FloatArray(TAPS).also { h ->
        val fc = 0.45 * out / rate                      // 7.2 kHz
        var sum = 0.0
        val v = DoubleArray(TAPS) { i ->
            val x = i - (TAPS - 1) / 2.0
            val sinc = if (x == 0.0) 2 * fc else sin(2 * PI * fc * x) / (PI * x)
            (sinc * (0.54 - 0.46 * cos(2 * PI * i / (TAPS - 1)))).also { sum += it }
        }
        for (i in h.indices) h[i] = (v[i] / sum).toFloat()
    }
    private var held = FloatArray(taps.size)            // the end of the last piece (silence to begin with)
    private var pos = 0.0                               // where the next sample falls in the next piece (can be just before it)

    fun reset() { held = FloatArray(taps.size); pos = 0.0 }

    fun run(input: FloatArray): FloatArray {
        if (input.isEmpty()) return input
        val x = held + input
        // The filter's answer for sample [i] of this piece (-1 is the last one of the piece before).
        fun at(i: Int): Float { var s = 0f; for (k in taps.indices) s += taps[k] * x[i + 1 + k]; return s }
        val last = input.size - 1
        val res = FloatArray(if (pos > last) 0 else ((last - pos) / step).toInt() + 1)
        for (n in res.indices) {
            val p = pos + n * step; val i = floor(p).toInt().coerceAtMost(last); val f = (p - i).toFloat()
            val a = at(i)
            res[n] = if (f < 1e-4f || i == last) a else a + (at(i + 1) - a) * f
        }
        pos += res.size * step - input.size
        held = x.copyOfRange(x.size - held.size, x.size)
        return res
    }

    private companion object { const val TAPS = 95 }
}
