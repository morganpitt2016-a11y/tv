package com.morgan.minimallauncher

import android.app.Activity
import android.content.Context
import android.media.audiofx.DynamicsProcessing

/**
 * Your sound profile, applied to everything the built-in player plays:
 *  - Sound Check (like Apple TV's calibration): a few "A or B?" listening tests on what's playing
 *    set the bass, clarity and treble for your room and your ears.
 *  - Dialogue Boost: lifts voices (1-4 kHz) and trims the boom underneath them.
 *  - Even Volume: evens out loud and quiet bits (adverts, explosions, whispering) - good at night.
 * Works on sound the TV decodes itself; Dolby/DTS sent straight to a soundbar can't be changed.
 */
object SoundProfile {
    data class Settings(val bass: Int, val clarity: Int, val treble: Int, val dialogue: Boolean, val level: Boolean, val more: Boolean = false,
                        // User EQ (dB): sub (~50 Hz), then 5 bands 120 Hz / 300 Hz / 1 kHz / 4 kHz / 12 kHz. 0 = flat.
                        val sub: Int = 0, val eq1: Int = 0, val eq2: Int = 0, val eq3: Int = 0, val eq4: Int = 0, val eq5: Int = 0,
                        /** Tune to This Room's corrections. */
                        val room: List<RoomTune.Peak> = emptyList()) {
        val flat get() = bass == 0 && clarity == 0 && treble == 0 && !dialogue && !level && eqFlat && room.isEmpty()
        val eqFlat get() = sub == 0 && eq1 == 0 && eq2 == 0 && eq3 == 0 && eq4 == 0 && eq5 == 0
        val eqBands get() = intArrayOf(sub, eq1, eq2, eq3, eq4, eq5)
    }

    private fun k(c: Context, name: String) = ProfileManager.scope(c, "snd_$name")

    fun get(c: Context) = Settings(
        Prefs.int(c, k(c, "bass"), 0), Prefs.int(c, k(c, "clarity"), 0), Prefs.int(c, k(c, "treble"), 0),
        dialogueLevel(c) > 0, Prefs.bool(c, k(c, "level"), false), dialogueLevel(c) > 1,
        Prefs.int(c, k(c, "sub"), 0), Prefs.int(c, k(c, "eq1"), 0), Prefs.int(c, k(c, "eq2"), 0),
        Prefs.int(c, k(c, "eq3"), 0), Prefs.int(c, k(c, "eq4"), 0), Prefs.int(c, k(c, "eq5"), 0), RoomTune.now(c))

    /** Enhance Dialogue, as Apple has it: 0 Off, 1 Enhance, 2 Enhance More. */
    fun dialogueLevel(c: Context) = Prefs.int(c, k(c, "dlg"), if (Prefs.bool(c, k(c, "dialogue"), false)) 1 else 0)
    fun setDialogueLevel(c: Context, n: Int) { Prefs.setInt(c, k(c, "dlg"), n); Prefs.setBool(c, k(c, "dialogue"), n > 0) }

    fun save(c: Context, s: Settings) {
        Prefs.setInt(c, k(c, "bass"), s.bass); Prefs.setInt(c, k(c, "clarity"), s.clarity); Prefs.setInt(c, k(c, "treble"), s.treble)
        Prefs.setBool(c, k(c, "dialogue"), s.dialogue); Prefs.setBool(c, k(c, "level"), s.level)
        Prefs.setInt(c, k(c, "dlg"), if (!s.dialogue) 0 else if (s.more) 2 else 1)
    }

    /** Everything off: just as it was made. The room's tuning is kept, only switched off. */
    fun original(c: Context): Settings {
        val s = Settings(0, 0, 0, false, false)
        save(c, s); saveEq(c, s); RoomTune.setOn(c, false)
        return s
    }

    /** The EQ bands on their own (Settings › Equalizer), kept separate from Sound Check's calibration. */
    fun saveEq(c: Context, s: Settings) {
        Prefs.setInt(c, k(c, "sub"), s.sub); Prefs.setInt(c, k(c, "eq1"), s.eq1); Prefs.setInt(c, k(c, "eq2"), s.eq2)
        Prefs.setInt(c, k(c, "eq3"), s.eq3); Prefs.setInt(c, k(c, "eq4"), s.eq4); Prefs.setInt(c, k(c, "eq5"), s.eq5)
    }

    /**
     * The effect on one player's sound. Call [apply] whenever the settings change; [release] when done.
     * Works on stereo and on surround (up to 7.1) once the TV is decoding the sound: Enhance Dialogue lifts the
     * centre channel (where the voices are), the bass channel only gets bass, and a limiter stops anything clipping.
     * [log] hears whether it's on (and on how many channels) or why it couldn't start.
     */
    class Effect(private val session: Int, private val log: ((String) -> Unit)? = null) {
        private var dp: DynamicsProcessing? = null
        /** "on · 6 channels", "off", or why it failed - for the TV's log. */
        var state = "off"; private set

        fun apply(s: Settings) {
            if (session == 0) return
            try {
                if (s.flat) { dp?.setEnabled(false); state = "off"; return }
                val e = dp ?: create().also { dp = it }
                val n = e.channelCount.coerceIn(1, MAX_CH)
                val dialogueDb = if (!s.dialogue) 0f else if (s.more) 8f else 5f
                for (ch in 0 until n) {
                    val centre = n >= 3 && ch == 2
                    val lfe = n >= 4 && ch == 3
                    // Stereo: voices are in both sides. Surround: mostly the centre, a touch in the front pair.
                    val dlg = when { n <= 2 -> dialogueDb; centre -> dialogueDb; lfe -> 0f; else -> dialogueDb * 0.25f }
                    val gains = if (lfe) floatArrayOf(s.bass.toFloat(), 0f, 0f, 0f, 0f) else floatArrayOf(
                        s.bass.toFloat() - (if (s.dialogue && !centre) 1.5f else 0f),
                        -(dlg * 0.4f) - s.clarity * 0.3f,
                        dlg + s.clarity.toFloat(),
                        dlg * 0.4f + s.clarity * 0.5f + s.treble * 0.4f,
                        s.treble.toFloat())
                    val eq = e.getPreEqByChannelIndex(ch)
                    // The Equalizer and the room's tuning on top (the bass channel only gets bass).
                    for (i in CUTS.indices) eq.getBand(i).let { b ->
                        b.isEnabled = true
                        b.gain = gains[STEPS.indexOfFirst { CUTS[i] <= it }] + (if (lfe) s.sub.toFloat() else extra(s, i))
                        eq.setBand(i, b)
                    }
                    eq.isEnabled = true
                    e.setPreEqByChannelIndex(ch, eq)
                    // Reduce Loud Sounds: gentle compression with make-up gain.
                    val mbc = e.getMbcByChannelIndex(ch)
                    mbc.isEnabled = s.level
                    mbc.getBand(0).let { b ->
                        b.isEnabled = s.level; b.cutoffFrequency = 20_000f
                        b.attackTime = 8f; b.releaseTime = 250f; b.ratio = 3.5f; b.threshold = -28f; b.kneeWidth = 6f
                        b.noiseGateThreshold = -90f; b.expanderRatio = 1f; b.preGain = 0f; b.postGain = if (s.level) 7f else 0f
                        mbc.setBand(0, b)
                    }
                    e.setMbcByChannelIndex(ch, mbc)
                    e.setLimiterByChannelIndex(ch, DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1.5f, 0f))
                }
                e.setEnabled(true)
                val now = "on · $n channel${if (n == 1) "" else "s"}"
                if (now != state) { state = now; log?.invoke(now + " · " + describe(s).removePrefix("Your sound: ")) }
            } catch (ex: Throwable) {
                state = "failed (${ex.javaClass.simpleName})"
                log?.invoke("couldn't start: ${ex.javaClass.simpleName} ${ex.message.orEmpty().take(120)}")
                release()
            }
        }

        private fun create(): DynamicsProcessing {
            // Set up for the most channels a programme can have; only the ones actually playing are tuned.
            val cfg = DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, MAX_CH,
                true, CUTS.size, true, 1, false, 0, true).setPreferredFrameDuration(10f).build()
            for (ch in 0 until MAX_CH) {
                val eq = cfg.getPreEqByChannelIndex(ch)
                for (i in CUTS.indices) eq.setBand(i, DynamicsProcessing.EqBand(true, CUTS[i], 0f))
                cfg.setPreEqByChannelIndex(ch, eq)
            }
            return DynamicsProcessing(0, session, cfg)
        }

        fun release() { try { dp?.release() } catch (e: Throwable) {}; dp = null; if (!state.startsWith("failed")) state = "off" }
    }

    private const val MAX_CH = 8
    /** Bass, warmth, voices, detail, sparkle: where each of the profile's five steps ends. */
    private val STEPS = floatArrayOf(150f, 600f, 3_500f, 8_000f, 20_000f)
    /** The effect's own bands: finer, so the Equalizer and the room's tuning fit. */
    private val CUTS = floatArrayOf(60f, 100f, 150f, 210f, 300f, 420f, 600f, 850f, 1_200f, 1_700f, 2_400f, 3_500f, 5_000f, 8_000f, 12_000f, 20_000f)
    private fun extra(s: Settings, i: Int): Float {
        val hz = if (i == 0) 40.0 else kotlin.math.sqrt(CUTS[i - 1].toDouble() * CUTS[i])
        val user = when { hz < 80 -> s.sub; hz < 190 -> s.eq1; hz < 550 -> s.eq2; hz < 2_000 -> s.eq3; hz < 7_000 -> s.eq4; else -> s.eq5 }
        return user + RoomTune.response(s.room, hz).toFloat()
    }

    // ---------- Sound Check: "A or B?" on whatever's playing ----------

    private class Step(val title: String, val hint: String, val a: (Settings) -> Settings, val b: (Settings) -> Settings)

    /**
     * Runs the listening tests. [preview] plays a setting live (without saving); [done] gets the result.
     * The person keeps watching while choosing, so it's their real speakers, room and ears being tuned.
     */
    fun soundCheck(a: Activity, preview: (Settings) -> Unit, done: (Settings) -> Unit) {
        var cur = get(a).copy(bass = 0, clarity = 0, treble = 0, dialogue = false, level = false, more = false)
        val steps = listOf(
            Step("Bass", "Listen to the low sounds - music, footsteps, engines.", { it.copy(bass = 0) }, { it.copy(bass = 5) }),
            Step("Bass, closer", "Nearly there - which has the fuller sound without booming?", { it.copy(bass = (it.bass - 2).coerceAtLeast(-4)) }, { it.copy(bass = it.bass + 2) }),
            Step("Voices", "Listen to people talking. Which is easier to follow?", { it.copy(clarity = 0) }, { it.copy(clarity = 4) }),
            Step("Detail", "Listen to the crisp sounds - rustling, cymbals, the letter S.", { it.copy(treble = 0) }, { it.copy(treble = 4) }),
            Step("Loud and quiet", "B evens out loud and quiet moments. Which do you prefer?", { it.copy(level = false) }, { it.copy(level = true) }),
        )
        fun run(i: Int, showing: Char) {
            if (i >= steps.size) {
                preview(cur); done(cur)
                GlassDialog(a).title("Listening Test Done").message(describe(cur) + "\n\nIt’s saved for this profile and used for everything you play. Run it again any time from Playback → Sound.")
                    .button("Lovely", GlassDialog.Style.BOLD).show()
                return
            }
            val st = steps[i]
            val sa = st.a(cur); val sb = st.b(cur)
            preview(if (showing == 'B') sb else sa)
            GlassDialog(a).title("Listening Test ${i + 1} of ${steps.size} · ${st.title}")
                .message("${st.hint}\n\nNow playing: Sound $showing. Switch between them, then pick the one you like.")
                .button((if (showing == 'A') "▶ " else "") + "Listen to Sound A") { run(i, 'A') }
                .button((if (showing == 'B') "▶ " else "") + "Listen to Sound B") { run(i, 'B') }
                .button("A sounds better", GlassDialog.Style.BOLD) { cur = sa; run(i + 1, 'A') }
                .button("B sounds better", GlassDialog.Style.BOLD) { cur = sb; run(i + 1, 'A') }
                .button("Can’t tell") { cur = sa; run(i + 1, 'A') }
                .focusButton(if (showing == 'A') 0 else 1)
                .show()
        }
        GlassDialog(a).title("Listening Test").message("A few quick listening tests on what’s playing now - like an eye test for your ears and your room. " +
            "Keep the volume where you normally have it. Works best on something with talking and music.")
            .button("Start", GlassDialog.Style.BOLD) { run(0, 'A') }.button("Not Now").show()
    }

    fun describe(s: Settings): String {
        if (s.flat) return "Your sound is set to the original mix."
        val parts = mutableListOf<String>()
        if (s.bass != 0) parts += if (s.bass > 0) "a bit more bass" else "a bit less bass"
        if (s.clarity > 0) parts += "clearer voices"
        if (s.treble > 0) parts += "more detail"
        if (s.dialogue) parts += if (s.more) "Enhance Dialogue (More)" else "Enhance Dialogue"
        if (s.level) parts += "Reduce Loud Sounds"
        if (!s.eqFlat) parts += "your Equalizer"
        if (s.room.isNotEmpty()) parts += "tuned to this room"
        return "Your sound: " + parts.joinToString(", ") + "."
    }
}
