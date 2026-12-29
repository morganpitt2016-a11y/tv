package com.morgan.minimallauncher

import kotlin.math.sqrt

/**
 * Whose voice is it? Every stretch of speech comes with a "voiceprint" (a list of numbers, see [SubtitleExtras]); two
 * stretches by the same person have prints that point the same way. The main voices are each given a subtitle colour;
 * a voice heard only in passing, or one it isn't sure of, stays white. It never knows anybody's name.
 *
 * The numbers below were chosen by measuring (tools/subs-test/voices.py on the test/subtitle-accuracy branch).
 */
class Voices {
    companion object {
        /** This alike or more: the same person. */
        const val SAME = 0.45f
        /** Less alike than that, but at least this, and clearly more like one voice ([LEAD]) than any other: also them. */
        const val PERHAPS = 0.30f
        const val LEAD = 0.08f
        /** Less alike than this to everyone so far: someone new. Otherwise: not sure, so white. */
        const val NEW = 0.35f
        /** A shorter stretch than this says too little about a voice to call it someone new. */
        const val LONG_ENOUGH = 0.8f
        /** ...and one shorter than this isn't worth asking about. */
        const val SHORTEST = 0.4f
        const val COLOURS = 5
        /** Heard this often, for this long in all: a main voice, so it gets a colour. */
        private const val TIMES = 3
        private const val SECONDS = 4f
        /** All the colours in use: the voice that hasn't been heard for this long gives its colour up. */
        private const val GONE_MS = 5 * 60_000L
        private const val MOST = 60
        val NOBODY = Who(0, 0)
    }

    private class Voice(val id: Int, print: FloatArray, var weight: Float, var lastMs: Long) {
        val sum = FloatArray(print.size) { print[it] * weight }
        var times = 1; var seconds = weight; var colour = 0
        fun alike(p: FloatArray): Float {
            var dot = 0f; var len = 0f
            for (i in p.indices) { dot += sum[i] * p[i]; len += sum[i] * sum[i] }
            return if (len <= 0f) 0f else dot / sqrt(len)
        }
    }
    private val all = ArrayList<Voice>()
    private var ids = 0

    /** [id] 0: not sure whose. [colour] 0: white. [justGot]: this voice has only now earned its colour - its earlier lines should have it too. */
    data class Who(val id: Int, val colour: Int, val justGot: Boolean = false)

    /** The voice behind this [print], heard at [atMs] for [seconds]. */
    @Synchronized fun hear(print: FloatArray, seconds: Float, atMs: Long): Who {
        val p = unit(print) ?: return NOBODY
        if (seconds < SHORTEST) return NOBODY
        var best: Voice? = null; var how = -1f; var next = -1f
        for (v in all) { val a = v.alike(p); if (a > how) { next = how; how = a; best = v } else if (a > next) next = a }
        val v = when {
            best != null && (how >= SAME || (how >= PERHAPS && how - next >= LEAD)) -> best.also { b ->
                // Only a sure match teaches it more about the voice.
                if (how >= SAME) { val w = seconds.coerceAtMost(4f); for (i in p.indices) b.sum[i] += p[i] * w }
                b.times++; b.seconds += seconds; b.lastMs = atMs
            }
            seconds >= LONG_ENOUGH && how < NEW -> {
                if (all.size >= MOST) all.filter { it.colour == 0 }.minByOrNull { it.lastMs }?.let { all.remove(it) }
                Voice(++ids, p, seconds.coerceAtMost(4f), atMs).also { all += it }
            }
            else -> return NOBODY
        }
        if (v.colour == 0 && v.times >= TIMES && v.seconds >= SECONDS) { v.colour = freeColour(atMs); if (v.colour > 0) return Who(v.id, v.colour, justGot = true) }
        return Who(v.id, v.colour)
    }

    private fun freeColour(now: Long): Int {
        (1..COLOURS).firstOrNull { c -> all.none { it.colour == c } }?.let { return it }
        val gone = all.filter { it.colour > 0 && now - it.lastMs > GONE_MS }.minByOrNull { it.lastMs } ?: return 0
        return gone.colour.also { gone.colour = 0; gone.times = 0; gone.seconds = 0f }
    }

    private fun unit(p: FloatArray): FloatArray? {
        var s = 0f; for (x in p) s += x * x
        if (s <= 0f || s.isNaN()) return null
        val n = sqrt(s); return FloatArray(p.size) { p[it] / n }
    }
}
