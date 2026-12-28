package com.morgan.minimallauncher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import java.io.File

/**
 * What writes down a few spoken words (Speak on the Search page, the black button, Claude): Moonshine Tiny, a small
 * quick engine of its own. The subtitles' one takes about 10 seconds to load on a Chromecast, which is what you'd wait
 * after speaking; this one is loaded while you're still talking. Nothing leaves the TV.
 */
internal object VoiceEngine {
    /** Kept this long after it was last wanted, so a second go is instant. */
    private const val KEEP_MS = 3 * 60_000L
    @Volatile private var recognizer: OfflineRecognizer? = null
    @Volatile private var lastWanted = 0L
    /** How long the last load took, for the TV's log. */
    @Volatile var loadMs = 0L; private set
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** You're about to speak: load it now, off to the side. Call on the main thread (its threads then get all the cores). */
    fun warm(c: Context) {
        val app = c.applicationContext
        lastWanted = SystemClock.uptimeMillis()
        main.postDelayed({ Bg.run { dropIfIdle() } }, KEEP_MS + 1_000)
        if (recognizer != null) return
        Thread({ try { if (SubtitleModel.engineOk && SubtitleModel.ensureQuick(app)) load(app) } catch (e: Throwable) {} }, "voice-warm")
            .apply { isDaemon = true; start() }
    }

    @Synchronized private fun load(c: Context): OfflineRecognizer {
        recognizer?.let { return it }
        val t = SystemClock.uptimeMillis()
        val d = SubtitleModel.dir(c, SubtitleModel.Model.TINY)
        val model = OfflineModelConfig(moonshine = OfflineMoonshineModelConfig(
            encoder = File(d, "encoder_model.ort").path, mergedDecoder = File(d, "decoder_model_merged.ort").path))
        model.tokens = File(d, "tokens.txt").path
        model.numThreads = 3
        model.provider = "cpu"
        return OfflineRecognizer(null, OfflineRecognizerConfig(featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80), modelConfig = model))
            .also { recognizer = it; loadMs = SystemClock.uptimeMillis() - t }
    }

    /** The words in [clip] (16 kHz). Blocking: off the main thread. */
    fun hear(c: Context, clip: FloatArray): String {
        if (!SubtitleModel.engineOk) throw IllegalStateException("speech can't run on this TV")
        // The first time ever it may still be arriving (28 MB); if it can't be fetched, the subtitles' engine does it.
        if (!SubtitleModel.ensureQuick(c)) {
            val e = LiveSubtitles.borrowEngine(c)
            return try { decode(e, clip) } finally { LiveSubtitles.returnEngine() }
        }
        return synchronized(this) { lastWanted = SystemClock.uptimeMillis(); decode(load(c), clip) }
    }

    private fun decode(e: OfflineRecognizer, clip: FloatArray): String {
        val s = e.createStream()
        return try { s.acceptWaveform(clip, 16_000); e.decode(s); e.getResult(s).text.trim() } finally { s.release() }
    }

    /** Memory is short, or nobody has spoken for a while: let it go. */
    @Synchronized fun dropIfIdle(now: Boolean = false) {
        if (!now && SystemClock.uptimeMillis() - lastWanted < KEEP_MS) return
        try { recognizer?.release() } catch (e: Exception) {}
        recognizer = null
    }

    /** For the TV's log: how fast and how right it is on recordings put in the app's "hear" folder. Off the main thread. */
    fun test(c: Context): String {
        val files = File(c.getExternalFilesDir(null), "hear").listFiles()?.filter { it.extension == "wav" }?.sorted().orEmpty()
        if (!SubtitleModel.ensureQuick(c)) return "no model: ${SubtitleModel.lastError}"
        dropIfIdle(now = true)
        synchronized(this) { load(c) }
        return "loaded in $loadMs ms\n" + files.joinToString("\n") { f ->
            val b = f.readBytes()
            val clip = FloatArray((b.size - 44).coerceAtLeast(0) / 2) { i -> ((b[45 + i * 2].toInt() shl 8) or (b[44 + i * 2].toInt() and 0xFF)) / 32768f }
            val t = SystemClock.uptimeMillis()
            val said = hear(c, clip)
            "${f.nameWithoutExtension}: \"$said\" in ${SystemClock.uptimeMillis() - t} ms"
        }
    }
}
