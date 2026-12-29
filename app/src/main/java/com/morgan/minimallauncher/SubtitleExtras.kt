package com.morgan.minimallauncher

import android.content.Context
import com.k2fsa.sherpa.onnx.AudioTagging
import com.k2fsa.sherpa.onnx.AudioTaggingConfig
import com.k2fsa.sherpa.onnx.AudioTaggingModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File

/**
 * The two extras for Morgan's Subtitles: sounds ("[Explosion]", singing - see [SoundCaptions]) and a colour for each voice
 * (see [Voices]). Each has its own small model, fetched once while nothing is playing and checked against its fingerprint:
 *  - CED Tiny by Xiaomi (Apache 2.0): which of 527 everyday sounds it can hear.
 *  - WeSpeaker CAM++, trained on VoxCeleb (CC BY 4.0): a "voiceprint", for telling voices apart - never whose they are.
 *
 * The words always come first: these are loaded only once the words are well ahead of you, and stand aside when they aren't.
 */
class SubtitleExtras(private val app: Context, forRoom: Boolean = false, words: Boolean = true) {
    enum class Part(val pref: String, val folder: String, val url: String, val sha256: String, val files: Set<String>) {
        SOUNDS("subs_sounds", "extra-sounds-ced-tiny",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/audio-tagging-models/sherpa-onnx-ced-tiny-audio-tagging-2024-04-19.tar.bz2",
            "84baf315b57d61aa69480c4fee878dab54cbc7be3e877db334e65d8b087e23c3", setOf("model.int8.onnx", "class_labels_indices.csv")),
        VOICES("subs_voices", "extra-voices-campplus",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/wespeaker_en_voxceleb_CAM++_LM.onnx",
            "0be5daa2973ccf935ff75016ac908e78a2b8bba6b0d92a4d51474a6f4e767704", setOf("voices.onnx"));
        fun on(c: Context) = Prefs.bool(c, pref, true)
        fun dir(c: Context) = File(c.filesDir, "stt/$folder")
        fun here(c: Context) = files.all { File(dir(c), it).length() > 0 }
    }

    companion object {
        private const val RATE = 16_000
        private const val SOUNDS_NEED_MB = 40L
        private const val VOICES_NEED_MB = 90L
        /** Whichever are switched on and not here yet (about 30 MB each). Blocking - off the main thread, and not during a film. */
        fun fetchMissing(c: Context) {
            for (p in Part.values()) {
                if (!p.on(c) && !(p == Part.SOUNDS && Prefs.bool(c, "fourd_mode", true) && PhilipsLights.room(c) != null) || p.here(c)) continue
                val ok = SubtitleModel.grab(c, p.url, p.sha256, p.dir(c), p.files, needMb = 60)
                Diag.send(c, "player", "subtitle ${p.name.lowercase()}: " + if (ok) "ready" else "failed - ${SubtitleModel.lastError}")
            }
        }
    }

    /** Memory to spare before the TV starts closing things, in MB. The film comes first: with too little, the extras stay away. */
    private fun roomMb(): Long {
        val m = android.app.ActivityManager.MemoryInfo()
        (app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(m)
        return if (m.lowMemory) 0 else (m.availMem - m.threshold) / (1024 * 1024)
    }

    /** For the captions, and for 4D Mode's lights (see [RoomCues]) even with the captions off. */
    val wantSounds = (Part.SOUNDS.on(app) || forRoom) && Part.SOUNDS.here(app)
    private val wantVoices = words && Part.VOICES.on(app) && Part.VOICES.here(app)
    @Volatile private var ears: AudioTagging? = null
    @Volatile private var voice: SpeakerEmbeddingExtractor? = null
    private var asked = false; private var closed = false
    val sounds get() = ears != null
    val voices get() = voice != null

    // How much of the TV they take, for the log and to stop them if it's too much.
    private var soundMs = 0L; private var soundHeard = 0L; private var voiceMs = 0L; private var voiceHeard = 0L
    fun cost() = if (!asked) "extras waiting" else "sounds ${soundMs * 100 / soundHeard.coerceAtLeast(1)}%, voices ${voiceMs * 100 / voiceHeard.coerceAtLeast(1)}%"

    /** Load them, on a thread of their own so the words don't wait: the sounds first, they're the smaller. */
    fun load(log: (String) -> Unit) {
        if (asked) return
        asked = true
        if (!wantSounds && !wantVoices) return
        Thread({
            val before = roomMb()
            if (wantSounds && before >= SOUNDS_NEED_MB) try {
                val d = Part.SOUNDS.dir(app)
                val e = AudioTagging(null, AudioTaggingConfig(AudioTaggingModelConfig(ced = File(d, "model.int8.onnx").path, numThreads = 1), File(d, "class_labels_indices.csv").path, 12))
                synchronized(this) { if (closed) e.release() else ears = e }
            } catch (e: Throwable) { log("problem: sounds: ${e.javaClass.simpleName}: ${e.message}") }
            val between = roomMb()
            if (wantVoices && !closed && between >= VOICES_NEED_MB) try {
                val v = SpeakerEmbeddingExtractor(null, SpeakerEmbeddingExtractorConfig(File(Part.VOICES.dir(app), "voices.onnx").path, numThreads = 2))
                synchronized(this) { if (closed) v.release() else voice = v }
            } catch (e: Throwable) { log("problem: voices: ${e.javaClass.simpleName}: ${e.message}") }
            log("extras: sounds ${if (sounds) "on" else "off"}, voices ${if (voices) "on" else "off"} (room $before MB, then $between, now ${roomMb()})")
        }, "live-subs-extras").apply { isDaemon = true; start() }
    }

    /** What's in this bit of sound: label to likelihood. */
    fun listen(x: FloatArray): Map<String, Float>? {
        val e = ears ?: return null
        val t = android.os.SystemClock.uptimeMillis()
        val s = e.createStream()
        val out = try { s.acceptWaveform(x, RATE); e.compute(s, 12).associate { it.name to it.prob } } finally { s.release() }
        soundMs += android.os.SystemClock.uptimeMillis() - t; soundHeard += x.size * 1000L / RATE
        // More than a quarter of the TV's time for this: not worth it here.
        if (soundHeard > 30_000 && soundMs > soundHeard / 4) synchronized(this) { ears?.release(); ears = null }
        return out
    }

    /** The voiceprint of a stretch of speech (its first four seconds are plenty). */
    fun print(x: FloatArray): FloatArray? {
        val v = voice ?: return null
        val t = android.os.SystemClock.uptimeMillis()
        val clip = if (x.size > 4 * RATE) x.copyOf(4 * RATE) else x
        val s = v.createStream()
        val out = try { s.acceptWaveform(clip, RATE); s.inputFinished(); if (v.isReady(s)) v.compute(s) else null } finally { s.release() }
        voiceMs += android.os.SystemClock.uptimeMillis() - t; voiceHeard += x.size * 1000L / RATE
        return out
    }

    /** From the thread that uses them, when it's finished. */
    @Synchronized fun close() { closed = true; try { ears?.release(); voice?.release() } catch (_: Throwable) {}; ears = null; voice = null }
}
