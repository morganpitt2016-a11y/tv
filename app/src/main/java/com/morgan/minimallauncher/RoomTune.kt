package com.morgan.minimallauncher

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tune to This Room, for real: a sweep plays out of the speakers, the remote's microphone hears it from the sofa, and
 * what the room does to it (a booming corner, a dip in the voices) is worked out and turned down or filled in.
 *
 * The remote's microphone isn't a measuring one, so its own broad tilt (thin bass, soft top) can't be told from the
 * room's. Only what stands out from the overall slope is corrected: cuts up to 6 dB, lifts up to 3.
 */
object RoomTune {
    const val RATE = 16_000                 // what the remote's microphone gives
    const val SWEEP_SECS = 6.0
    const val LEAD_SECS = 0.8               // a quiet note first: a soundbar can miss the start of a sound
    private const val F0 = 80.0
    private const val F1 = 7_500.0

    /** One correction: [db] at [hz], [q] wide. */
    data class Peak(val hz: Float, val db: Float, val q: Float)

    /** The bands listened to: 100 Hz to 6.3 kHz, three to an octave. */
    val BANDS = DoubleArray(19) { 100.0 * 2.0.pow(it / 3.0) }

    /** What one sweep sounded like: the level of each band in dB, or null where it couldn't be heard clearly. */
    class Heard(val levels: List<Double?>) { val clear get() = levels.count { it != null } }

    class Result(val levels: List<Double?>, val peaks: List<Peak>, /** How uneven the room is, in dB. */ val uneven: Double)

    // ---------- The sound ----------

    /** The sweep, lowest note to highest, each octave as long as the next, with a quiet lead-in. */
    fun sweep(rate: Int): FloatArray {
        val lead = (LEAD_SECS * rate).toInt(); val n = (SWEEP_SECS * rate).toInt(); val k = ln(F1 / F0)
        return FloatArray(lead + n) { i ->
            if (i < lead) (sin(2 * Math.PI * F0 * (i - lead) / rate) * 0.15 * minOf(1.0, i / (0.2 * rate))).toFloat()
            else {
                val t = (i - lead).toDouble() / rate
                (sin(2 * Math.PI * F0 * SWEEP_SECS / k * (exp(t / SWEEP_SECS * k) - 1)) * minOf(1.0, 0.15 + t / 0.2, (SWEEP_SECS - t) / 0.2)).toFloat()
            }
        }
    }

    /** When the sweep passes [hz], in seconds from the start of the sound. */
    private fun timeOf(hz: Double) = LEAD_SECS + SWEEP_SECS * ln(hz / F0) / ln(F1 / F0)

    /** The sound with the corrections in it, to check they help. */
    fun corrected(x: FloatArray, peaks: List<Peak>, rate: Int): FloatArray {
        val f = peaks.map { p -> VirtualSurround.Biquad().apply { peak(rate, p.hz.toDouble(), p.db.toDouble(), p.q.toDouble()) } }
        return FloatArray(x.size) { i -> var v = x[i]; for (b in f) v = b.run(v); v }
    }

    // ---------- Listening ----------

    private const val WIN = 4096
    private const val HOP = 1024

    /**
     * Picks the sweep out of a recording. Each band is only counted if it stood well clear of the room's own noise, and
     * was loudest at the moment the sweep went through it - so talking or a passing car isn't taken for the room.
     */
    fun hear(rec: FloatArray): Heard {
        val frames = (rec.size - WIN) / HOP + 1
        if (frames < 20) return Heard(BANDS.map { null })
        val win = DoubleArray(WIN) { 0.5 - 0.5 * cos(2 * Math.PI * it / WIN) }
        val edge = 2.0.pow(1 / 6.0)
        val lo = IntArray(BANDS.size) { Math.ceil(BANDS[it] / edge * WIN / RATE).toInt() }
        val hi = IntArray(BANDS.size) { Math.floor(BANDS[it] * edge * WIN / RATE).toInt() }
        val power = Array(BANDS.size) { DoubleArray(frames) }
        val re = DoubleArray(WIN); val im = DoubleArray(WIN)
        for (f in 0 until frames) {
            for (i in 0 until WIN) { re[i] = rec[f * HOP + i] * win[i]; im[i] = 0.0 }
            fft(re, im)
            for (b in BANDS.indices) { var s = 0.0; for (i in lo[b]..hi[b]) s += re[i] * re[i] + im[i] * im[i]; power[b][f] = s }
        }
        val loudest = IntArray(BANDS.size) { b -> power[b].indices.maxByOrNull { power[b][it] } ?: 0 }
        val noise = DoubleArray(BANDS.size) { b -> power[b].sorted()[frames / 2] + 1e-9 }
        val stands = BANDS.indices.filter { power[it][loudest[it]] > noise[it] * 10 }
        if (stands.size < 5) return Heard(BANDS.map { null })
        fun at(b: Int) = (loudest[b] * HOP + WIN / 2).toDouble() / RATE - timeOf(BANDS[b])
        val late = stands.map { at(it) }.sorted()[stands.size / 2]
        return Heard(BANDS.indices.map { b ->
            if (b !in stands || abs(at(b) - late) > 0.35) null
            else {
                val near = (loudest[b] - 6).coerceAtLeast(0)..(loudest[b] + 6).coerceAtMost(frames - 1)
                10 * log10((near.sumOf { power[b][it] } - noise[b] * near.count()).coerceAtLeast(1e-9))
            }
        })
    }

    /** How far apart two goes were, in dB, once their overall loudness is evened out. Null: not enough heard in both. */
    fun apart(a: Heard, b: Heard): Double? {
        val d = a.levels.zip(b.levels).mapNotNull { (x, y) -> if (x == null || y == null) null else x - y }
        if (d.size < 10) return null
        val mean = d.average()
        return d.map { abs(it - mean) }.average()
    }

    // ---------- Working it out ----------

    fun work(a: Heard, b: Heard): Result {
        val shift = a.levels.zip(b.levels).mapNotNull { (x, y) -> if (x == null || y == null) null else x - y }.average()
        val levels = a.levels.zip(b.levels).map { (x, y) -> if (x == null || y == null) null else (x + y + shift) / 2 }
        val out = standsOut(levels)
        val left = out.copyOf()
        val peaks = ArrayList<Peak>(); val used = HashSet<Int>()
        while (peaks.size < 5) {
            val i = left.indices.filter { it !in used && !left[it].isNaN() && !(BANDS[it] < 150 && left[it] < 0) }
                .maxByOrNull { abs(left[it]) } ?: break
            if (abs(left[i]) < 1.5) break
            val p = Peak(BANDS[i].toFloat(), (-left[i] * 0.85).coerceIn(-6.0, 3.0).toFloat(), 2f)
            peaks += p; used += listOf(i - 1, i, i + 1)
            for (j in left.indices) left[j] += response(listOf(p), BANDS[j])
        }
        return Result(levels, peaks, uneven(levels))
    }

    /** How far the bands stray from the overall slope: the figure that has to come down for a tuning to be kept. */
    fun uneven(levels: List<Double?>): Double {
        val r = standsOut(levels).filter { !it.isNaN() }
        return if (r.isEmpty()) 0.0 else sqrt(r.map { it * it }.average())
    }

    /** Each band against a smooth curve through all of them (that curve is the microphone's and speaker's own slope). */
    fun standsOut(levels: List<Double?>): DoubleArray {
        val pts = levels.indices.filter { levels[it] != null }
        if (pts.size < 5) return DoubleArray(levels.size) { Double.NaN }
        // Least squares: a + b x + c x².
        val m = Array(3) { DoubleArray(4) }
        for (i in pts) {
            val x = (i - 9) / 9.0; val p = doubleArrayOf(1.0, x, x * x)
            for (r in 0..2) { for (c in 0..2) m[r][c] += p[r] * p[c]; m[r][3] += p[r] * levels[i]!! }
        }
        for (r in 0..2) {
            val lead = (r..2).maxByOrNull { abs(m[it][r]) }!!; val t = m[r]; m[r] = m[lead]; m[lead] = t
            for (q in 0..2) if (q != r) { val f = m[q][r] / m[r][r]; for (c in r..3) m[q][c] -= f * m[r][c] }
        }
        return DoubleArray(levels.size) { i ->
            val x = (i - 9) / 9.0
            levels[i]?.let { it - (m[0][3] / m[0][0] + m[1][3] / m[1][1] * x + m[2][3] / m[2][2] * x * x) } ?: Double.NaN
        }
    }

    /** What the corrections do at [hz], in dB. */
    fun response(peaks: List<Peak>, hz: Double, fs: Int = 48_000): Double = peaks.sumOf { p ->
        VirtualSurround.Biquad().apply { peak(fs, p.hz.toDouble(), p.db.toDouble(), p.q.toDouble()) }.db(hz, fs)
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * Math.PI / len; val wr = cos(ang); val wi = sin(ang); val half = len / 2
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in i until i + half) {
                    val xr = re[k + half] * cr - im[k + half] * ci; val xi = re[k + half] * ci + im[k + half] * cr
                    re[k + half] = re[k] - xr; im[k + half] = im[k] - xi; re[k] += xr; im[k] += xi
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    // ---------- Kept on this TV ----------

    fun encode(p: List<Peak>) = p.joinToString(";") { "${it.hz}:${it.db}:${it.q}" }
    fun decode(s: String?): List<Peak> = s.orEmpty().split(';').mapNotNull { one ->
        val v = one.split(':').mapNotNull { it.toFloatOrNull() }
        if (v.size == 3) Peak(v[0], v[1], v[2]) else null
    }

    /** What the sound is coming out of: a tuning for the room's speakers is no use in headphones. */
    private fun output(c: Context): String {
        val outs = (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        return when {
            outs.any { it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it == 26 || it == 27 } -> "bluetooth"
            outs.any { it == AudioDeviceInfo.TYPE_USB_HEADSET || it == AudioDeviceInfo.TYPE_USB_DEVICE } -> "usb"
            else -> "tv"
        }
    }

    fun done(c: Context) = Prefs.string(c, "room_tune") != null
    fun on(c: Context) = done(c) && Prefs.bool(c, "room_on", true)
    fun setOn(c: Context, on: Boolean) = Prefs.setBool(c, "room_on", on)
    fun save(c: Context, peaks: List<Peak>) {
        Prefs.setString(c, "room_tune", encode(peaks)); Prefs.setString(c, "room_out", output(c)); setOn(c, true)
    }
    /** The corrections to use now: none if it's off, or the sound has moved to other speakers since. */
    fun now(c: Context): List<Peak> = if (on(c) && Prefs.string(c, "room_out") == output(c)) decode(Prefs.string(c, "room_tune")) else emptyList()
}
