package com.morgan.minimallauncher

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * The TV's own ears: listens through the remote's mic, notices when you've finished speaking (Silero VAD), and writes
 * down what you said with a small speech engine of its own (see [VoiceEngine]). Nothing is sent
 * anywhere - no Google.
 *
 * [onLevel] gets how loud it is (0..1) as you speak; [onHeard] gets the words (or null: nothing said, or no mic).
 * Both are called on a background thread.
 */
class Ears(private val app: Context, private val onLevel: (Float) -> Unit, private val onState: (String) -> Unit,
           /** The talk button is being held down: keep listening through pauses until it's let go. */
           private val held: () -> Boolean = { false }, private val onHeard: (String?) -> Unit) {
    companion object {
        private const val RATE = 16_000
    }

    @Volatile private var running = true
    private var thread: Thread? = null

    /** How long each part took, for the TV's log. */
    @Volatile var timing = ""; private set

    /** Call on the main thread. The microphone and the speech engine start together, so it's ready by the time you've finished. */
    fun start() { VoiceEngine.warm(app); thread = Thread({ listen() }, "ears").apply { start() } }
    fun stop() { running = false }

    /** You've let go of the button (or pressed it again): that's all you're saying, so work it out now. */
    fun finish() { if (finishAt == 0L) finishAt = android.os.SystemClock.uptimeMillis() + 250 }     // a moment more, for the end of the last word
    @Volatile private var finishAt = 0L

    private fun listen() {
        val opened = android.os.SystemClock.uptimeMillis()
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 2 * 4))       // four seconds of room: nothing said while the rest gets ready is lost
        } catch (e: SecurityException) { onState("no-permission"); onHeard(null); return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { onState("no-mic"); onHeard(null); return }
        try { rec.startRecording() } catch (e: Exception) { rec.release(); onState("no-mic"); onHeard(null); return }
        val micMs = android.os.SystemClock.uptimeMillis() - opened
        val vad = try {
            Vad(app.assets, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(
                model = "silero_vad.onnx", threshold = 0.5f, minSilenceDuration = 0.7f, minSpeechDuration = 0.2f, maxSpeechDuration = 12f),
                sampleRate = RATE, numThreads = 1))
        } catch (e: Throwable) { try { rec.stop() } catch (_: Exception) {}; rec.release(); onState("error"); onHeard(null); return }
        val all = ArrayList<Float>(RATE * 12)
        var speechStart = -1L; var speechEnd = -1L
        var stillTalking = false
        var pend = FloatArray(0)
        val buf = ShortArray(512)
        val t0 = android.os.SystemClock.uptimeMillis()
        try {
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                val f = FloatArray(n) { buf[it] / 32768f }
                var peak = 0f; for (x in f) peak = maxOf(peak, kotlin.math.abs(x))
                onLevel((peak * 3f).coerceIn(0f, 1f))
                f.forEach { all += it }
                // The detector takes exactly 512 samples at a time.
                val joined = if (pend.isEmpty()) f else pend + f
                var off = 0
                while (joined.size - off >= 512) { vad.acceptWaveform(joined.copyOfRange(off, off + 512)); off += 512 }
                pend = if (off < joined.size) joined.copyOfRange(off, joined.size) else FloatArray(0)
                if (speechStart < 0 && vad.isSpeechDetected()) { speechStart = (all.size - 512 - RATE / 3).coerceAtLeast(0).toLong(); onState("hearing") }
                while (!vad.empty()) { val seg = vad.front(); vad.pop(); speechEnd = seg.start.toLong() + seg.samples.size }
                val elapsed = android.os.SystemClock.uptimeMillis() - t0
                // Done: a pause after speaking, nothing said for 7 s, or 15 s in all.
                stillTalking = vad.isSpeechDetected()
                if (finishAt > 0 && android.os.SystemClock.uptimeMillis() >= finishAt) break
                if (!held()) {
                    if (speechEnd > 0 && !stillTalking) break
                    if (speechStart < 0 && elapsed > 7_000) break
                }
                if (elapsed > 15_000) break
            }
        } finally { try { rec.stop() } catch (_: Exception) {}; rec.release(); vad.release() }
        if (!running || speechStart < 0) { onHeard(null); return }
        onState("thinking")
        val from = speechStart.toInt().coerceIn(0, all.size)
        val to = (if (speechEnd > 0 && !stillTalking) speechEnd + RATE / 4 else all.size.toLong()).toInt().coerceIn(from, all.size)
        val clip = FloatArray(to - from) { all[from + it] }
        val text = try {
            val t = android.os.SystemClock.uptimeMillis()
            VoiceEngine.hear(app, clip).also {
                timing = "mic on after $micMs ms, words ${android.os.SystemClock.uptimeMillis() - t} ms after you stopped (engine load ${VoiceEngine.loadMs} ms)"
            }
        } catch (e: Throwable) { Diag.send(app, "voice", "ears: ${e.javaClass.simpleName}: ${e.message}"); null }
        onHeard(text?.takeIf { it.isNotBlank() })
    }
}
