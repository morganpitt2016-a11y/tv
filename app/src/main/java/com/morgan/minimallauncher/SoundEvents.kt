package com.morgan.minimallauncher

import android.os.Handler
import android.os.Looper
import kotlin.math.abs
import kotlin.math.log10

/**
 * 4D Mode's ears: fed every sample of the film's sound (inside the Virtual Surround mixer), it notices the moments
 * a room should react to and announces them:
 *  - "boom"  - a sudden surge of deep bass (explosions, crashes, thunder);
 *  - "bang"  - a sharp crack well above what came just before (gunshots, lightning, slammed doors);
 *  - "scare" - a big jump in loudness after a long quiet stretch (the jump scare).
 * Cheap: a few one-pole envelopes per sample, a decision every ~5 ms.
 */
object SoundEvents {
    /** Called on the main thread with "boom", "bang" or "scare". */
    @Volatile var listener: ((String) -> Unit)? = null

    /** 0..1: how long the film has been holding its breath - quiet, steady sound building towards something. */
    @Volatile var tension = 0f
    /** Steady hiss across the top of the sound for a few seconds - rain (or a storm) in the scene. */
    @Volatile var rain = false
    /** 0..1: how loud the film is right now (~½ s), for lights that follow the sound when the picture can't be read. */
    @Volatile var loudness = 0f
    /** The Equalizer visualiser: set true while that screen (or the player's now-playing) wants live band levels. */
    @Volatile var vizOn = false
    /** 0..1 band levels for the visualiser - deep bass, bass, mids, highs - updated ~every 5 ms while sound plays. */
    @Volatile var vBass = 0f; @Volatile var vLow = 0f; @Volatile var vMid = 0f; @Volatile var vHigh = 0f
    private var aHi = 0f; private var hiLow = 0f; private var hiP = 0f; private var aHiP = 0f
    private var quietFor = 0f; private var rainFor = 0f; private var hiSlow = 0f

    /** Auto Subtitles: until when the voices are being drowned out (music, explosions) - 0 when they're clear. */
    @Volatile var buriedUntil = 0L
    private var vRate = 0; private var aV = 0f; private var cEnv = 1e-9f; private var oEnv = 1e-9f; private var vCount = 0; private var buriedFor = 0f

    /**
     * Fed the centre channel (where films put the voices) and the average of the others, every sample. When there's
     * speech in the centre but the rest of the mix is well above it for half a second, the dialogue is buried.
     */
    fun feedVoice(centre: Float, others: Float, fs: Int) {
        if (fs != vRate) { vRate = fs; aV = (1.0 - kotlin.math.exp(-1.0 / (0.25 * fs))).toFloat() }
        cEnv += aV * (centre * centre - cEnv); oEnv += aV * (others - oEnv)
        if (++vCount < 480) return
        vCount = 0
        val c = db(cEnv); val o = db(oEnv)
        if (c > -42f && o - c > 3f) buriedFor += 480f / fs else buriedFor = 0f
        if (buriedFor > 0.5f) buriedUntil = android.os.SystemClock.uptimeMillis() + 3500
    }
    private val main = Handler(Looper.getMainLooper())

    private var rate = 0
    private var aFast = 0f; private var aSlow = 0f; private var aQuiet = 0f; private var aLow = 0f
    private var fast = 0f; private var slow = 1e-6f; private var quiet = 1e-6f
    private var low = 0f; private var lowFast = 0f; private var lowSlow = 1e-6f
    private var count = 0
    private var lastBoom = 0L; private var lastBang = 0L; private var lastScare = 0L

    private fun db(p: Float) = 10f * log10(p.coerceAtLeast(1e-10f))

    fun feed(x: Float, fs: Int) {
        if (listener == null && !vizOn) return
        if (fs != rate) {
            rate = fs
            fun coef(sec: Double) = (1.0 - kotlin.math.exp(-1.0 / (sec * fs))).toFloat()
            aFast = coef(0.012); aSlow = coef(0.6); aQuiet = coef(3.0); aLow = coef(1.0 / (2 * Math.PI * 140))
            aHi = coef(1.0 / (2 * Math.PI * 3000)); aHiP = coef(0.5)
        }
        val p = x * x
        fast += aFast * (p - fast)
        slow += aSlow * (p - slow)
        quiet += aQuiet * (p - quiet)
        low += aLow * (x - low)
        val lp = low * low
        lowFast += aFast * (lp - lowFast)
        lowSlow += aSlow * (lp - lowSlow)
        hiLow += aHi * (x - hiLow)
        val h = x - hiLow
        hiP += aHiP * (h * h - hiP)
        if (++count < 240) return
        count = 0
        val now = android.os.SystemClock.uptimeMillis()
        val f = db(fast); val s = db(slow); val q = db(quiet)
        val lf = db(lowFast); val ls = db(lowSlow)
        val dt = 240f / rate
        loudness = ((s + 50f) / 40f).coerceIn(0f, 1f)
        if (vizOn) {
            fun lvl(d: Float) = ((d + 52f) / 42f).coerceIn(0f, 1f)
            vBass = lvl(lf); vLow = lvl(db(lowSlow.coerceAtLeast(1e-9f))); vMid = lvl(f); vHigh = lvl(db(hiP))
        }
        // Suspense: quiet and steady for a while (no sudden sounds) - builds over ~20 s, gone the moment it's loud.
        if (s < -36f && f - s < 6f) quietFor += dt else if (f > -22f || f - s > 9f) quietFor = 0f
        tension = ((quietFor - 4f) / 20f).coerceIn(0f, 1f)
        // Rain: most of the sound's energy is high hiss, steadily, at a moderate level.
        val hiShare = hiP / slow.coerceAtLeast(1e-9f)
        // Steady too (rain is a constant hiss; cymbals, applause and crowds come and go).
        hiSlow += 0.05f * (hiShare - hiSlow)
        if (hiShare > 0.38f && abs(hiShare - hiSlow) < 0.08f && s in -48f..-14f) rainFor += dt else rainFor = (rainFor - 2 * dt).coerceAtLeast(0f)
        rain = rainFor > 3f
        when {
            // Long quiet, then suddenly very loud: the jump scare.
            q < -40f && f > -18f && f - q > 24f && now - lastScare > 8000 -> { lastScare = now; lastBang = now; lastBoom = now; emit("scare") }
            // Deep bass surging well above the last moments, and loud.
            lf > -20f && lf - ls > 10f && now - lastBoom > 1200 -> { lastBoom = now; emit("boom") }
            // A sharp crack well above what came just before.
            f > -16f && f - s > 13f && now - lastBang > 250 -> { lastBang = now; emit("bang") }
        }
    }

    private fun emit(kind: String) {
        quietFor = 0f; tension = 0f
        val l = listener ?: return; main.post { l(kind) }
    }
}
