package com.morgan.minimallauncher

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 4D Mode's script for the room. The film's sound is heard well ahead of you (see [LiveSubtitles]), so the lights know
 * what's coming and when, and each sound gets a light of its own: a sharp flicker for a gunshot, an explosion that hits
 * white and burns down to embers, a pulse under a helicopter. In a [haunted] film the room also sinks slowly into the
 * dark before a jump scare, goes black half a second before it, and then - bang.
 *
 * [hear] writes the script; [look] reads it. What the room should be doing depends only on where in the film you are, so
 * pausing, skipping and rewinding need nothing special.
 *
 * Never more than three full flashes a second (the limit broadcasters keep to, for people sensitive to flashing light):
 * inside a burst of gunfire the shots between flicker lower down.
 */
class RoomCues(private val haunted: Boolean) {
    /** Over the film's own colour: [dim] turns the film's light down, then this colour covers [mix] of it. */
    class Look(val r: Float, val g: Float, val b: Float, val level: Float, val mix: Float, val dim: Float)

    internal enum class Kind { SHOT, BLAST, ROTOR, SCARE }
    /** [until]: when a helicopter is gone. [from]: when the room starts to darken for a scare. [force]: how loud, 0 to 1. */
    internal class Moment(val at: Long, val kind: Kind, val force: Float = 1f, var until: Long = at, val from: Long = at, var full: Boolean = true)

    companion object {
        private const val FRAME_MS = 10L
        /** The last frames of the window before are kept, so a sound right at the join is heard once and in the right place. */
        private const val KEPT = 60
        private const val FLASH_GAP_MS = 350L
        private const val DARKEN_MS = 14_000L
        private const val BLACK_MS = 500L
        private const val EMBERS_MS = 4_500L
        /** A gunshot stays at full strength this long: the lights are told something new only every 50 ms. */
        private const val SHOT_MS = 120f
        /** How far the room sinks while there's shooting, and how high the shots between full flashes reach (too little to count as a flash). */
        private const val FIREFIGHT = 0.35f
        private const val BETWEEN = 0.07f
        /** As slow as blades look in films: well under the flashing limit. */
        private const val ROTOR_HZ = 2.5

        /** Films worth listening ahead in (or ones we know nothing about). */
        fun suits(genres: String) = genres.isBlank() || Regex("action|adventure|war|sci|fantasy|horror|thriller|mystery|crime|western").containsMatchIn(genres.lowercase())
        fun haunts(genres: String) = Regex("horror|thriller|mystery").containsMatchIn(genres.lowercase())

        private fun db(power: Float) = 10f * log10(power.coerceAtLeast(1e-7f))
        private fun ease(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

        /** The frames in [db] (from [first]) where a sudden sound starts: at least [rise] dB above what came just before, near the loudest there, [gap] frames apart. */
        internal fun onsets(db: FloatArray, first: Int, rise: Float, below: Float, gap: Int): List<Int> {
            val start = max(first, 0)                       // the film's first window has nothing before it
            val top = (start until db.size).maxOfOrNull { db[it] } ?: return emptyList()
            fun up(i: Int) = if (i < 5 || i >= db.size) 0f else db[i] - (db[i - 5] + db[i - 4] + db[i - 3] + db[i - 2]) / 4
            val out = ArrayList<Int>()
            for (i in max(start, 5) until db.size) {
                if (up(i) < rise || db[i] < top - below) continue
                if (out.isEmpty() || i - out.last() >= gap) out += i
            }
            return out
        }
    }

    private val script = ArrayList<Moment>()                  // in order of [Moment.at]
    private var tail = FloatArray(0); private var tailEnd = -1L
    private var loudest = -22f                                 // the film's loud, in dB
    private var quietPower = 0f; private var quietFrom = -1L; private var noisy = 0
    private var rotorAt = -1L
    private var lastScare = Long.MIN_VALUE / 2
    private var showing: Moment? = null; private var shown = 0

    /** The listening has moved to another part of the film: what came before says nothing about what's next. */
    @Synchronized fun jumped() { tail = FloatArray(0); tailEnd = -1; quietFrom = -1; noisy = 0; quietPower = 0f; rotorAt = -1; lastScare = Long.MIN_VALUE / 2 }

    /** The sound from [atMs] ([x], mono), what the sound model made of it (null: it isn't listening), and where you are in the film. */
    @Synchronized fun hear(atMs: Long, labels: Map<String, Float>?, x: FloatArray, rate: Int, playheadMs: Long) {
        val hop = rate / 100; val n = x.size / hop
        if (n < 20) return
        if (tailEnd >= 0 && kotlin.math.abs(atMs - tailEnd) > 200) jumped()
        val power = FloatArray(n) { f -> var s = 0f; for (i in f * hop until (f + 1) * hop) s += x[i] * x[i]; s / hop }
        val now = FloatArray(n) { db(power[it]) }
        val kept = tail.size
        val all = tail + now
        fun time(i: Int) = atMs + (i - kept) * FRAME_MS
        for (f in 0..n - 5 step 5) loudest = max(loudest, db((f until f + 5).sumOf { power[it].toDouble() }.toFloat() / 5))
        fun force(i: Int) = (1f - (loudest - all[i]) / 30f).coerceIn(0.35f, 1f)

        val end = atMs + n * FRAME_MS
        script.removeAll { it.kind != Kind.ROTOR && it.at in atMs until end }           // heard again after a rewind
        fun likely(vararg names: String) = names.maxOf { labels?.get(it) ?: 0f }
        val gun = likely("Gunshot, gunfire", "Machine gun", "Fusillade", "Artillery fire")
        val blast = likely("Explosion", "Eruption", "Boom")
        if (blast >= .40f && blast >= likely("Thunder", "Thunderstorm")) {
            for (i in onsets(all, kept - 50, 9f, 10f, 80)) if (script.none { it.kind == Kind.BLAST && kotlin.math.abs(it.at - time(i)) < 800 }) add(Moment(time(i), Kind.BLAST, force(i)))
        }
        if (gun >= .35f) for (i in onsets(all, kept - 50, 6f, 16f, 7)) {
            val t = time(i)
            if (script.none { it.kind == Kind.BLAST && t - it.at in -60..250 || it.kind == Kind.SHOT && kotlin.math.abs(t - it.at) < 60 }) add(Moment(t, Kind.SHOT, force(i)))
        }
        if (likely("Helicopter") >= .40f) {
            val going = script.lastOrNull { it.kind == Kind.ROTOR && atMs in it.at..it.until + 200 }
            if (going != null) going.until = max(going.until, end)
            else if (rotorAt >= 0 && atMs - rotorAt <= n * FRAME_MS + 200) add(Moment(rotorAt, Kind.ROTOR, until = end))
            rotorAt = atMs
        }
        if (haunted) scares(atMs, power, all, kept, playheadMs)
        limitFlashes(atMs - 1_000)
        tail = all.copyOfRange(max(0, all.size - KEPT), all.size); tailEnd = end
    }

    /** A long quiet, and then suddenly very loud - and staying loud, not a click. */
    private fun scares(atMs: Long, power: FloatArray, all: FloatArray, kept: Int, playheadMs: Long) {
        for (f in 0..power.size - 5 step 5) {
            val p = (f until f + 5).sumOf { power[it].toDouble() }.toFloat() / 5
            val d = db(p); val t = atMs + f * FRAME_MS
            val q = db(quietPower)
            if (quietFrom >= 0 && t - quietFrom >= 5_000 && d - q >= 24f && d >= loudest - 10f && t - lastScare > 20_000) {
                val after = (f + 5 until min(f + 30, power.size)).map { power[it] }
                if (after.isEmpty() || db(after.average().toFloat()) >= d - 12f) {
                    // Exactly where it jumps, to 10 ms.
                    val i = (kept + f - 5..kept + f + 4).filter { it in 1 until all.size }.maxByOrNull { all[it] - all[it - 1] } ?: (kept + f)
                    val at = atMs + (i - kept) * FRAME_MS
                    // Darkening starts no earlier than the quiet does, nor than where you already are: it must never be a step.
                    val from = max(max(at - DARKEN_MS, quietFrom), playheadMs + 500)
                    if (from < at - BLACK_MS) { add(Moment(at, Kind.SCARE, from = from)); lastScare = t }
                }
            }
            if (d < loudest - 26f) {
                noisy = 0
                if (quietFrom < 0) { quietFrom = t; quietPower = p } else quietPower += 0.02f * (p - quietPower)
            } else if (++noisy >= 4) quietFrom = -1                    // more than a small knock: not quiet any more
        }
    }

    private fun add(m: Moment) {
        var i = script.size
        while (i > 0 && script[i - 1].at > m.at) i--
        script.add(i, m)
    }

    private fun limitFlashes(from: Long) {
        var last = Long.MIN_VALUE / 2
        for ((i, m) in script.withIndex()) {
            if (m.kind == Kind.ROTOR) continue
            if (m.at >= from && m.kind == Kind.SHOT) m.full = m.at - last >= FLASH_GAP_MS &&
                (i + 1 until script.size).takeWhile { script[it].at - m.at < FLASH_GAP_MS }.none { script[it].kind == Kind.BLAST || script[it].kind == Kind.SCARE }
            if (m.full) last = m.at
        }
    }

    /** The first moment at or after [t]. */
    private fun firstFrom(t: Long): Int {
        var lo = 0; var hi = script.size
        while (lo < hi) { val mid = (lo + hi) / 2; if (script[mid].at < t) lo = mid + 1 else hi = mid }
        return lo
    }

    /** What the room should be doing at [pos] in the film; null: just follow the film. */
    @Synchronized fun look(pos: Long): Look? {
        var dim = 1f
        var r = 0f; var g = 0f; var b = 0f; var level = 0f; var mix = 0f
        fun over(cr: Float, cg: Float, cb: Float, l: Float, k: Float) {
            if (k <= 0f) return
            val under = mix * (1 - k); val a = k + under
            r = (cr * k + r * under) / a; g = (cg * k + g * under) / a; b = (cb * k + b * under) / a
            level = (l * k + level * under) / a; mix = a
        }
        script.lastOrNull { it.kind == Kind.ROTOR && pos in it.at..it.until }?.let { m ->
            val inOut = min(ease((pos - m.at) / 800f), ease((m.until - pos) / 800f))
            dim *= 1f - 0.45f * inOut * (0.5f + 0.5f * cos(2 * PI * ROTOR_HZ * (pos - m.at) / 1000.0).toFloat())
        }
        val from = firstFrom(pos - EMBERS_MS); var to = from
        while (to < script.size && script[to].at <= pos + DARKEN_MS) to++
        val near = script.subList(from, to)
        // The latest explosion: white, then fire, then embers.
        near.lastOrNull { it.kind == Kind.BLAST && it.at <= pos }?.let { m ->
            val t = (pos - m.at).toFloat()
            val fire = ease((t - 140) / 500f); val coals = ease((t - 600) / 1900f)
            val flicker = 1f + coals * 0.18f * (sin(t / 97.0) * 0.6 + sin(t / 61.0 + 1) * 0.4).toFloat()
            over(255f, 250f - 100f * fire - 90f * coals, 240f - 200f * fire - 28f * coals,
                (1f - 0.25f * fire - 0.5f * coals) * flicker, m.force * (1f - ease((t - 2200) / (EMBERS_MS - 2200f))))
        }
        // Gunshots: each one jumps up and falls away, the ones between full flashes from lower down.
        var gun = 0f
        for (m in near) if (m.kind == Kind.SHOT && m.at <= pos && pos - m.at < 1_200) {
            val t = (pos - m.at).toFloat()
            gun = max(gun, if (m.full) (0.7f + 0.3f * m.force) * kotlin.math.exp(-max(0f, t - SHOT_MS) / 70f)
                else BETWEEN * kotlin.math.exp(-max(0f, t - SHOT_MS) / 200f))
        }
        // A flash is only as strong as the dark around it: in a sunlit battle the lamp is already half up, and a shot
        // hardly shows. So the room sinks just before the shooting starts and stays low until it stops.
        for (m in near) if (m.kind == Kind.SHOT) {
            val t = (pos - m.at).toFloat()
            dim = min(dim, 1f - (1f - FIREFIGHT) * (if (t < 0) ease(1f + t / 500f) else 1f - ease((t - 900) / 1_600f)))
        }
        if (gun > 0.03f) over(255f, 214f, 150f, 1f, gun)
        near.firstOrNull { it.kind == Kind.SCARE && pos in it.from..it.at + 2_000 }?.let { m ->
            val left = m.at - pos
            when {
                left > BLACK_MS -> dim *= 1f - 0.85f * ease((pos - m.from).toFloat() / (m.at - BLACK_MS - m.from))
                left > 0 -> over(0f, 0f, 0f, 0f, 1f)
                left > -180 -> over(255f, 255f, 255f, 1f, 1f)
                else -> over(0f, 0f, 0f, 0f, 1f - ease((-left - 650) / 1350f))
            }
        }
        near.lastOrNull { it.kind != Kind.ROTOR && it.at <= pos && pos - it.at < 300 }?.let { if (it !== showing) { showing = it; shown++ } }
        return if (mix < 0.01f && dim > 0.995f) null else Look(r, g, b, level.coerceIn(0f, 1f), mix, dim)
    }

    /** Whether something here is already written for the sound at [pos], so what's heard at that moment isn't lit twice. */
    @Synchronized fun covers(pos: Long): Boolean {
        for (i in firstFrom(pos - 1_500) until script.size) {
            val m = script[i]
            if (m.at > pos + DARKEN_MS) break
            when (m.kind) {
                Kind.ROTOR -> continue
                Kind.SCARE -> if (pos >= m.from - 700) return true
                Kind.BLAST -> if (m.at <= pos + 700) return true
                Kind.SHOT -> if (m.at in pos - 700..pos + 700) return true
            }
        }
        return false
    }

    /** For the TV's log: what's been found, how much of it you've seen, and what's written around [pos]. */
    @Synchronized fun report(pos: Long): String {
        fun t(ms: Long) = "%d:%02d:%02d.%d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000 / 100)
        fun count(k: Kind) = script.count { it.kind == k }
        return "${count(Kind.SHOT)} shots, ${count(Kind.BLAST)} explosions, ${count(Kind.SCARE)} scares, ${script.filter { it.kind == Kind.ROTOR }.sumOf { it.until - it.at } / 1000}s of helicopter; $shown shown" +
            script.filter { it.at in pos - 120_000..pos + 90_000 }.takeLast(80).joinToString("") { "\n${t(it.at)} ${it.kind.name.lowercase()}${if (it.kind == Kind.ROTOR) " to ${t(it.until)}" else " ${(it.force * 100).toInt()}%${if (it.full) "" else " low"}"}" }
    }

    internal fun moments(k: Kind) = script.filter { it.kind == k }
}
