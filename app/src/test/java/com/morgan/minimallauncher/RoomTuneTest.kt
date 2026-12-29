package com.morgan.minimallauncher

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class RoomTuneTest {
    private val rate = RoomTune.RATE

    /** A pretend room: the sweep arrives late and quiet, coloured by [room], through a thin microphone, over a hiss. */
    private fun inRoom(room: List<RoomTune.Peak>, seed: Long, fix: List<RoomTune.Peak> = emptyList(), hiss: Float = 0.0005f): FloatArray {
        val x = RoomTune.corrected(RoomTune.corrected(RoomTune.sweep(rate), fix, rate), room, rate)
        val mic = VirtualSurround.Biquad().apply { highPass(rate, 120.0) }
        val rnd = Random(seed); val late = (0.3 * rate).toInt()
        return FloatArray(x.size + 2 * rate) { i -> (x.getOrElse(i - late) { 0f }.let { mic.run(it) } * 0.05f) + rnd.nextGaussian().toFloat() * hiss }
    }

    @Test fun boomIsFoundAndTurnedDown() {
        val room = listOf(RoomTune.Peak(200f, 8f, 2f))
        val r = RoomTune.work(RoomTune.hear(inRoom(room, 1)), RoomTune.hear(inRoom(room, 2)))
        assertTrue("${r.peaks}", r.peaks.first().let { it.db < -3f && it.hz in 150f..260f })
    }

    @Test fun roomComesOutMoreEven() {
        val room = listOf(RoomTune.Peak(200f, 7f, 2f), RoomTune.Peak(1_600f, -5f, 2f))
        val r = RoomTune.work(RoomTune.hear(inRoom(room, 1)), RoomTune.hear(inRoom(room, 2)))
        val after = RoomTune.uneven(RoomTune.hear(inRoom(room, 3, r.peaks)).levels)
        assertTrue("was ${r.uneven}, now $after with ${r.peaks}", after < r.uneven * 0.75)
    }

    @Test fun evenRoomIsLeftAlone() {
        val r = RoomTune.work(RoomTune.hear(inRoom(emptyList(), 1)), RoomTune.hear(inRoom(emptyList(), 2)))
        assertTrue("${r.peaks}", r.peaks.all { abs(it.db) < 2.5f })
    }

    @Test fun nothingIsMadeUpFromNoiseOrSilence() {
        val rnd = Random(5)
        assertTrue(RoomTune.hear(FloatArray(9 * rate) { rnd.nextGaussian().toFloat() * 0.05f }).clear < 10)
        assertTrue(RoomTune.hear(FloatArray(9 * rate)).clear < 10)
        assertNull(RoomTune.apart(RoomTune.hear(FloatArray(9 * rate)), RoomTune.hear(inRoom(emptyList(), 1))))
    }

    /** 29 Dec 2026, on the real remote: a thump as the microphone came on left only three bands of 19, every time. */
    @Test fun aThumpAsTheMicrophoneComesOnDoesNotHideTheSweep() {
        val room = listOf(RoomTune.Peak(200f, 8f, 2f))
        fun thumped(seed: Long): FloatArray {
            val x = inRoom(room, seed); val rnd = Random(seed + 50)
            for (i in 0 until rate / 10) x[rate / 10 + i] += (rnd.nextGaussian() * kotlin.math.exp(-i / (0.02 * rate))).toFloat()
            return x
        }
        val a = RoomTune.hear(thumped(1)); val b = RoomTune.hear(thumped(2))
        assertTrue("heard ${a.clear}: ${a.how}", a.clear >= 17)
        assertTrue(RoomTune.apart(a, b)!! < 1.0)
        assertTrue(RoomTune.work(a, b).peaks.first().let { it.db < -3f && it.hz in 150f..260f })
    }

    @Test fun someSoundLostAtTheStartDoesNotMatter() {
        assertTrue(RoomTune.hear(inRoom(emptyList(), 1).let { it.copyOfRange(rate * 8 / 10, it.size) }).clear >= 17)
    }

    @Test fun talkingIsNotTakenForTheSweep() {
        val rnd = Random(9); var loud = 0f
        for (go in 1..5) {
            val x = FloatArray(9 * rate) { i ->
                if (i % 2_400 == 0) loud = if (rnd.nextFloat() < 0.4f) rnd.nextFloat() else 0f
                rnd.nextGaussian().toFloat() * (0.0005f + 0.05f * loud)
            }
            val h = RoomTune.hear(x)
            assertTrue("go $go heard ${h.clear}: ${h.how}", h.clear < 10)
        }
    }

    @Test fun twoGoesAtTheSameRoomAgree() {
        val room = listOf(RoomTune.Peak(300f, 6f, 2f))
        assertTrue(RoomTune.apart(RoomTune.hear(inRoom(room, 1)), RoomTune.hear(inRoom(room, 2)))!! < 1.0)
    }

    @Test fun keptAndReadBack() {
        val p = listOf(RoomTune.Peak(200f, -5.5f, 2f), RoomTune.Peak(1_600f, 3f, 2f))
        assertEquals(p, RoomTune.decode(RoomTune.encode(p)))
        assertEquals(emptyList<RoomTune.Peak>(), RoomTune.decode(null))
        assertEquals(emptyList<RoomTune.Peak>(), RoomTune.decode(""))
    }

    // ---------- What the settings do to a film's sound ----------

    private val fs = 48_000

    /** How loud a note comes out of the mixer, once it has settled. */
    private fun through(hz: Double, amp: Double, s: SoundProfile.Settings): Double {
        VirtualSurround.settings = s; VirtualSurround.nightAllowed = false; VirtualSurround.tvSpeakers = false
        val m = VirtualSurround.stereo()
        m.configure(AudioProcessor.AudioFormat(fs, 2, C.ENCODING_PCM_16BIT)); m.flush()
        val frames = fs * 2
        val inp = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) { val v = (sin(2 * PI * hz * i / fs) * amp * 32767).toInt().toShort(); inp.putShort(v); inp.putShort(v) }
        inp.flip(); m.queueInput(inp)
        val out = m.output; var sum = 0.0; var n = 0; var i = 0
        while (out.remaining() >= 4) { val v = out.short / 32768.0; out.short; if (i++ > fs) { sum += v * v; n++ } }
        return 20 * kotlin.math.log10(sqrt(sum / n) + 1e-9)
    }
    private val plain = SoundProfile.Settings(0, 0, 0, false, false)

    @Test fun roomTuningChangesWhatYouHear() {
        val tuned = plain.copy(room = listOf(RoomTune.Peak(200f, -6f, 2f)))
        assertEquals(-6.0, through(200.0, 0.1, tuned) - through(200.0, 0.1, plain), 0.6)
        assertEquals(0.0, through(3_000.0, 0.1, tuned) - through(3_000.0, 0.1, plain), 0.6)
    }

    @Test fun reduceLoudSoundsBringsLoudAndQuietCloser() {
        fun gap(s: SoundProfile.Settings) = through(1_000.0, 0.7, s) - through(1_000.0, 0.03, s)
        val was = gap(plain); val now = gap(plain.copy(level = true))
        assertTrue("gap was $was dB, now $now dB", now < was - 5)
    }
}
