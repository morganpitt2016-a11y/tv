package com.morgan.minimallauncher

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Morgan's Subtitles, made live: while you watch, a second, silent copy of the film's sound is decoded up to ~90 s
 * ahead of you; speech is found (Silero VAD) and written out (see [SubtitleModel]), so the lines are ready before you reach them.
 * Skip and it starts again from where you landed. Everything happens on the TV - no sound leaves it.
 *
 * [playheadMs] is read to keep the reader just ahead; [onLines] gets every new batch of lines (on a worker thread): words,
 * or a caption for a sound, never both at once. [onVoice]: the lines starting at these times turned out to be a main voice.
 */
class LiveSubtitles(
    private val app: Context,
    private val url: String,
    startMs: Long,
    private val playheadMs: () -> Long,
    private val onLines: (List<OurSubtitles.Line>) -> Unit,
    /** Progress and problems, for the TV's log (so a silent failure can't hide). */
    private val onStatus: (String) -> Unit = {},
    private val onVoice: (Set<Long>, Int) -> Unit = { _, _ -> },
    /** 4D Mode's script, to write as the film's sounds are heard. */
    private val cues: RoomCues? = null,
    /** False: only listen for the sounds, for [cues] - no speech engine, no subtitles. */
    private val words: Boolean = true,
) {
    companion object {
        private const val RATE = 16_000
        private const val AHEAD_MS = 90_000L
        @Volatile private var recognizer: OfflineRecognizer? = null
        /** Which model [recognizer] was made from. */
        @Volatile private var loaded: SubtitleModel.Model? = null

        /** The recogniser is big (~150 MB in memory): made once, kept while films play, let go with [releaseEngine]. */
        @Synchronized private fun engine(c: Context): OfflineRecognizer {
            recognizer?.let { return it }
            val m = SubtitleModel.current(c) ?: throw java.io.IOException("no speech model")
            val d = SubtitleModel.dir(c, m)
            val model = when (m) {
                SubtitleModel.Model.PARAKEET -> OfflineModelConfig(modelType = "nemo_transducer", transducer = OfflineTransducerModelConfig(
                    encoder = File(d, "encoder.int8.onnx").path, decoder = File(d, "decoder.int8.onnx").path, joiner = File(d, "joiner.int8.onnx").path))
                SubtitleModel.Model.MOONSHINE, SubtitleModel.Model.TINY -> OfflineModelConfig(moonshine = OfflineMoonshineModelConfig(
                    encoder = File(d, "encoder_model.ort").path, mergedDecoder = File(d, "decoder_model_merged.ort").path))
            }
            model.tokens = File(d, "tokens.txt").path
            model.numThreads = 3                          // three of the four cores (video is decoded by its own chip)
            model.provider = "cpu"
            val cfg = OfflineRecognizerConfig(featConfig = FeatureConfig(sampleRate = RATE, featureDim = 80), modelConfig = model)
            return OfflineRecognizer(null, cfg).also { recognizer = it; loaded = m }
        }

        /** Workers using the recogniser right now, and whether it should go once the last one leaves. */
        @Volatile private var users = 0
        private var releaseWanted = false
        @Synchronized private fun acquire(c: Context): OfflineRecognizer { val r = engine(c); users++; releaseWanted = false; return r }
        @Synchronized private fun leave() { users = (users - 1).coerceAtLeast(0); if (users == 0 && releaseWanted && !warm()) free() }
        private fun free() { try { recognizer?.release() } catch (_: Exception) {}; recognizer = null; releaseWanted = false }

        // Loading it takes 8-20 s on the Chromecast, so it's loaded while you're still choosing, not after the film starts.
        private const val WARM_MS = 90_000L
        @Volatile private var warmUntil = 0L
        private fun warm() = android.os.SystemClock.uptimeMillis() < warmUntil

        /**
         * You're about to watch something you have subtitles on for: load the engine now. Let go again if nothing has
         * used it a minute and a half later. Call on the main thread (see the note on [worker] about cores).
         */
        fun warmUp(c: Context) {
            val app = c.applicationContext
            warmUntil = android.os.SystemClock.uptimeMillis() + WARM_MS
            Handler(android.os.Looper.getMainLooper()).postDelayed({ Bg.run { dropIfIdle() } }, WARM_MS + 1_000)
            if (recognizer != null) return
            Thread({ try { if (SubtitleModel.engineOk && SubtitleModel.ready(app)) engine(app) } catch (e: Throwable) {} }, "live-subs-warm").apply { isDaemon = true; start() }
        }

        /** For the TV's log: how long the engine takes to load from nothing, and again straight after. Off the main thread. */
        @Synchronized fun loadTest(c: Context): String {
            if (users > 0) return "in use - not tested"
            fun once(): Long { free(); val t = android.os.SystemClock.uptimeMillis(); engine(c); return android.os.SystemClock.uptimeMillis() - t }
            return try { "first ${once()} ms, again ${once()} ms ($loaded)" } finally { free() }
        }

        /** The TV's voice control borrows the same engine (see [Ears]): hand it back with [returnEngine]. */
        fun borrowEngine(c: Context): OfflineRecognizer = acquire(c)
        /** Voice is done: let the engine go now (~150 MB) unless subtitles are using it - the player lets it go when it closes. */
        @Synchronized fun returnEngine() { users = (users - 1).coerceAtLeast(0); if (users == 0 && !warm()) free() }
        /** Memory is short: let it go if nothing is using it right now. */
        @Synchronized fun dropIfIdle(evenIfWarm: Boolean = false) { if (evenIfWarm) warmUntil = 0; if (users == 0 && !warm()) free() }

        /** Whether the speech engine is in use right now (never waits for it to load). */
        fun busy() = users > 0

        /** The player has closed: let the recogniser go - straight away, or as soon as a worker still mid-sentence is done. */
        @Synchronized fun releaseEngine() { releaseWanted = true; if (users == 0 && !warm()) free() }

        /** "You", "So", "Right": what small speech models write over music and sound effects. */
        private val PHANTOM = setOf("you", "so", "right", "um", "uh", "hmm", "thank you", "thanks", "oh", "ah", "okay", "the", "i")
    }

    private val thread = HandlerThread("live-subs-reader").apply { start() }
    private val h = Handler(thread.looper)
    private var player: ExoPlayer? = null
    /** A bit of sound at 16 kHz: [words] mostly the centre speaker, for the speech; [all] every speaker, for the sounds (null: the same). */
    private class Chunk(val ms: Long, val words: FloatArray, val all: FloatArray?)
    private val queue = LinkedBlockingQueue<Chunk>()
    private val extras = SubtitleExtras(app, forRoom = cues != null, words = words)
    private val captionsOn = SubtitleExtras.Part.SOUNDS.on(app)
    private var errors = 0
    @Volatile private var running = true
    /** Bumped on every jump, so speech from before the jump is thrown away. */
    @Volatile private var generation = 0
    @Volatile var readMs = startMs
        private set
    @Volatile var stalledReason: String? = null
        set(v) { field = v; if (v != null) { android.util.Log.w("LiveSubs", v); onStatus("problem: $v") } }
    @Volatile private var chunks = 0
    @Volatile private var made = 0
    private val t0 = android.os.SystemClock.uptimeMillis()
    private fun secs() = (android.os.SystemClock.uptimeMillis() - t0) / 1000

    /** Where the current unbroken stretch of reading began (lines exist from here up to [readMs]). */
    @Volatile var coveredFromMs = startMs
        private set
    /** Where we just asked the reader to go: some streams (MPEG-TS) number their sound from elsewhere after a jump. */
    @Volatile private var target: Long = -1
    /** A jump asked for but not yet carried out by the player: armed once it clears out the old sound (flush). */
    @Volatile private var pendingTarget: Long = -1
    @Volatile private var fixMs = 0L

    // Started from the main thread and left at its priority, so it (and the speech engine's own threads, which it
    // creates) keep all of the TV's cores - lowering a thread's priority on Android also moves it onto 1-2 cores.
    private val worker = Thread({ work() }, "live-subs-asr").apply { isDaemon = true; start() }

    init { h.post { open(startMs) } }



    /** You skipped somewhere not yet read: start reading from [ms]. */
    fun jumpTo(ms: Long) {
        pendingTarget = ms
        generation++
        coveredFromMs = ms
        queue.clear()
        readMs = ms
        h.post { player?.seekTo(ms) }
    }

    fun stop() {
        running = false
        h.post { try { player?.release() } catch (_: Exception) {}; player = null; thread.quitSafely() }
        worker.interrupt()
    }

    // ---------- Reading the sound ----------

    private fun open(startMs: Long) {
        try {
            val factory = object : DefaultRenderersFactory(app) {
                init { setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON) }
                override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink = Sink()
            }
            val p = ExoPlayer.Builder(app, factory).setLooper(thread.looper).setHandleAudioBecomingNoisy(false).build()
            player = p
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            p.volume = 0f
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    stalledReason = "reader ${error.errorCodeName}: ${error.cause?.message ?: error.message}" 
                    // The lights aren't worth troubling the film's server for: three goes in a row, then leave it. Words get a couple of minutes.
                    if (++errors >= (if (words) 20 else 3)) { onStatus("gave up listening ahead"); stop(); return }
                    // A dropped connection: try again from where it got to, a little later.
                    if (running) h.postDelayed({ if (running) { target = readMs; p.prepare(); p.seekTo(readMs); p.play() } }, 5_000)
                }
            })
            p.setMediaItem(MediaItem.fromUri(url))
            target = startMs
            p.seekTo(startMs)
            p.prepare(); p.play()
        } catch (e: Exception) { stalledReason = e.javaClass.simpleName }
    }

    /** A silent "speaker" that hands the sound over as 16 kHz mono, and holds back when it's far enough ahead. */
    private inner class Sink : AudioSink {
        private var listener: AudioSink.Listener? = null
        private var rate = 48_000; private var channels = 2
        private var lastUs = AudioSink.CURRENT_POSITION_NOT_SET.toLong(); private var endUs = 0L
        private var ended = false; private var params = PlaybackParameters.DEFAULT; private var attrs: AudioAttributes? = null
        private var resampler = Resampler(rate, RATE); private var allResampler = Resampler(rate, RATE)
        /** The player's own timestamps run ~10^12 us ahead of the film's: this is the gap to take off. */
        private var offsetUs = androidx.media3.common.C.TIME_UNSET
        override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { offsetUs = outputStreamOffsetUs }
        private fun filmUs(t: Long) = when {
            offsetUs != androidx.media3.common.C.TIME_UNSET -> t - offsetUs
            t > 500_000_000_000L -> t - 1_000_000_000_000L      // the player's usual starting offset
            else -> t
        }
        override fun setListener(listener: AudioSink.Listener) { this.listener = listener }
        override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
        override fun getFormatSupport(format: Format) =
            if (format.sampleMimeType == androidx.media3.common.MimeTypes.AUDIO_RAW && format.pcmEncoding == C.ENCODING_PCM_16BIT) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            else AudioSink.SINK_FORMAT_UNSUPPORTED
        override fun getCurrentPositionUs(sourceEnded: Boolean) = if (lastUs < 0) AudioSink.CURRENT_POSITION_NOT_SET.toLong() else endUs
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            rate = inputFormat.sampleRate.takeIf { it > 0 } ?: 48_000; channels = inputFormat.channelCount.coerceAtLeast(1); ended = false
            resampler = Resampler(rate, RATE); allResampler = Resampler(rate, RATE)
        }
        override fun play() {}
        override fun handleDiscontinuity() { resampler.reset(); allResampler.reset() }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            if (!running) { buffer.position(buffer.limit()); return true }
            var ms = filmUs(presentationTimeUs) / 1000
            // First sound after a jump: line the stream's numbering up with where we jumped to.
            val t = target
            if (t >= 0) { target = -1; val raw = ms; fixMs = if (kotlin.math.abs(t - raw) > 3_000) t - raw else 0L
                if (fixMs != 0L) onStatus("stream numbers its sound ${-fixMs / 1000}s off - corrected") }
            ms += fixMs
            // Far enough ahead of you (or the writer is behind): wait - the player tries this buffer again shortly.
            if (ms > playheadMs() + AHEAD_MS || queue.size > 60) return false
            val frames = buffer.remaining() / (2 * channels)
            if (frames > 0) {
                val sb = buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                // Down-mix to mono, then to the 16 kHz the speech engine hears.
                val mono = FloatArray(frames)
                for (i in 0 until frames) {
                    val at = i * channels
                    // 5.1 / 7.1: the dialogue is in the centre speaker (third channel) - listen mostly to that, not the
                    // music and explosions in the others.
                    val v = if (channels >= 6) sb.get(at + 2) * 0.85f + (sb.get(at) + sb.get(at + 1)) * 0.075f
                        else { var s = 0f; for (ch in 0 until channels) s += sb.get(at + ch); s / channels }
                    mono[i] = v / 32768f
                }
                val out = resampler.run(mono)
                // The bangs and the music are in the other speakers.
                val all = if (channels >= 6 && (extras.wantSounds || cues != null)) allResampler.run(FloatArray(frames) { i ->
                    var s = 0f; for (ch in 0 until channels) s += sb.get(i * channels + ch); s / channels / 32768f }) else null
                queue.offer(Chunk(ms, out, all)); errors = 0
                readMs = ms
                if (chunks++ == 0) onStatus("first sound read at ${ms / 1000}s (${secs()}s after starting, ${rate} Hz ${channels}ch)")
            }
            lastUs = presentationTimeUs
            endUs = presentationTimeUs + frames * 1_000_000L / rate
            buffer.position(buffer.limit())
            return true
        }
        override fun playToEndOfStream() { ended = true }
        override fun isEnded() = ended
        override fun hasPendingData() = false
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) { params = playbackParameters }
        override fun getPlaybackParameters() = params
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {}
        override fun getSkipSilenceEnabled() = false
        override fun setAudioAttributes(audioAttributes: AudioAttributes) { attrs = audioAttributes }
        override fun getAudioAttributes() = attrs
        override fun setAudioSessionId(audioSessionId: Int) {}
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {}
        override fun enableTunnelingV21() {}
        override fun disableTunneling() {}
        override fun setVolume(volume: Float) {}
        override fun pause() {}
        override fun flush() {
            ended = false; resampler.reset(); allResampler.reset()
            // The player has just thrown away the sound from before the jump: the next sound is from where we jumped to.
            val p = pendingTarget
            if (p >= 0) { pendingTarget = -1; target = p }
        }
        override fun reset() { ended = false; resampler.reset(); allResampler.reset() }
    }

    // ---------- Writing it out ----------

    private fun work() {
        if (!words) { try { soundsOnly() } finally { extras.close() }; return }
        val te = android.os.SystemClock.uptimeMillis()
        val rec = try { acquire(app).also { onStatus("speech engine ready in ${(android.os.SystemClock.uptimeMillis() - te) / 1000}s ($loaded)") } } catch (e: Throwable) { stalledReason = "engine: ${e.javaClass.simpleName}: ${e.message}"; extras.close(); return }
        // The film carried on while the engine loaded: start from where you are now, not with what's already been said.
        android.os.Handler(android.os.Looper.getMainLooper()).post { if (running && generation == 0 && playheadMs() > coveredFromMs + 4_000) jumpTo(playheadMs()) }
        try { workWith(rec) } finally { extras.close(); leave() }
    }

    /** The film's sound two seconds at a time: to the sound model, and from there to the captions and 4D Mode's script. */
    private inner class Listening(private val captions: SoundCaptions?) {
        private val bit = FloatArray((SoundCaptions.WINDOW_MS * RATE / 1000).toInt()); private var n = 0; private var at = -1L
        var made = 0; private var cueTrouble = false
        fun gap() { at = -1 }
        fun take(c: Chunk, gen: Int) {
            val lead = c.ms - playheadMs()
            if (lead > 20_000) extras.load(onStatus)
            if (!extras.sounds && cues == null) { at = -1; return }
            val x = c.all ?: c.words
            var i = 0
            while (i < x.size) {
                if (at < 0) { at = c.ms + i * 1000L / RATE; n = 0 }
                val k = minOf(bit.size - n, x.size - i)
                System.arraycopy(x, i, bit, n, k); n += k; i += k
                if (n < bit.size) break
                val heard = if (lead > 5_000) extras.listen(bit) else null
                if (gen == generation) {
                    if (heard != null && captions != null) captions.hear(at, heard, SoundCaptions.onsetMs(bit, RATE))
                        ?.let { if (captionsOn) { made++; onLines(listOf(it)) } }
                    // The lights must never take the subtitles down with them.
                    try { cues?.hear(at, heard, bit, RATE, playheadMs()) } catch (e: Exception) { if (!cueTrouble) { cueTrouble = true; onStatus("problem: room cues: ${e.javaClass.simpleName}: ${e.message}") } }
                }
                at = -1
            }
        }
    }
    private fun soundsOnly() {
        val ears = Listening(null)
        var gen = generation; var next = -1L
        var lastReport = android.os.SystemClock.uptimeMillis()
        try {
            while (running) {
                if (android.os.SystemClock.uptimeMillis() - lastReport > 300_000) { lastReport = android.os.SystemClock.uptimeMillis(); onStatus("read to ${readMs / 1000}s, you're at ${playheadMs() / 1000}s; ${extras.cost()}") }
                val c = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                if (gen != generation) { gen = generation; ears.gap(); cues?.jumped() }
                else if (next >= 0 && kotlin.math.abs(c.ms - next) > 1500) ears.gap()
                ears.take(c, gen)
                next = c.ms + c.words.size * 1000L / RATE
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) { stalledReason = "sounds: ${e.javaClass.simpleName}: ${e.message}" }
    }

    private fun workWith(rec: OfflineRecognizer) {
        // How much is heard at once. Parakeet's memory grows with it: 12 s holds on to ~410 MB, 5 s ~270 MB and it gets just
        // as many words right (measured with tools/subs-test), so it hears five seconds at most.
        val parakeet = loaded == SubtitleModel.Model.PARAKEET
        val longest = if (parakeet) 5 else 12
        val vad = try {
            Vad(app.assets, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(
                model = "silero_vad.onnx", threshold = 0.5f, minSilenceDuration = 0.25f, minSpeechDuration = 0.25f, maxSpeechDuration = if (parakeet) 5f else 8f),
                sampleRate = RATE, numThreads = 1))
        } catch (e: Throwable) { stalledReason = "vad: ${e.javaClass.simpleName}: ${e.message}"; return }
        var gen = generation
        var baseMs = -1L                      // media time of the first sample since the last reset
        var fed = 0L                          // samples given to the VAD since then
        val window = 512
        var pending = FloatArray(0)
        // Take out only the deep rumble (helicopters, explosions) below the voice - consonants (s, f, th) live up high
        // and must stay, so nothing is cut at the top.
        val highPass = Biquad.highPass(80.0)
        // The sound since the last reset (the most recent ~40 s), so each stretch of speech can be heard with a little
        // either side of it, and stretches close together can be heard as one sentence.
        val ring = FloatArray(40 * RATE)                 // circular: sample n (since reset) lives at n % size
        var gS = -1L; var gE = -1L                       // the stretch waiting to be written out (samples since reset)
        val pad = RATE / 4                               // a quarter of a second either side: no clipped words
        var writtenTo = 0L                               // never hear the same moment twice (words were doubled at the joins)
        var heardMs = 0L; var workMs = 0L                // how fast the writing is, for the log and the check below
        fun audio(from: Long, to: Long): FloatArray {
            val a = maxOf(from, fed - ring.size + 1, 0L); val b = minOf(to, fed)
            if (b <= a) return FloatArray(0)
            return FloatArray((b - a).toInt()) { ring[((a + it) % ring.size).toInt()] }
        }
        // The extras: what else is heard, and whose voice it is.
        val captions = SoundCaptions(); val voices = Voices()
        val ears = Listening(captions)
        var gWho = Voices.NOBODY; var gWhoLen = 0L       // whose voice the waiting stretch is, going by its longest part
        val linesOf = HashMap<Int, MutableSet<Long>>()   // the lines of a voice that has no colour yet
        var coloured = 0
        fun write(out: MutableList<OurSubtitles.Line>) {
            if (gS < 0) return
            val from = maxOf(gS - pad, writtenTo); val to = minOf(gE + pad, fed)
            val start = baseMs + gS * 1000 / RATE; val end = baseMs + gE * 1000 / RATE
            gS = -1; gE = -1
            val clip = audio(from, to); if (clip.size < RATE / 5) return
            writtenTo = to
            val began = android.os.SystemClock.uptimeMillis()
            val s = rec.createStream()
            val text = try { s.acceptWaveform(clip, RATE); rec.decode(s); clean(rec.getResult(s).text, end - start) } finally { s.release() }
            heardMs += clip.size * 1000L / RATE; workMs += android.os.SystemClock.uptimeMillis() - began
            if (text == null) return
            val said = if (extras.sounds) captions.said(start, end, text) else SoundCaptions.Said.TALKING
            if (said == SoundCaptions.Said.NOBODY) return
            val sung = said == SoundCaptions.Said.SINGING
            val who = if (sung) Voices.NOBODY else gWho
            val lines = cards(text, start, end).map { it.copy(voice = who.colour, sung = sung) }
            if (who.colour > 0) coloured += lines.size
            else if (who.id > 0) linesOf.getOrPut(who.id) { HashSet() } += lines.map { it.start }
            out += lines
        }
        var lastReport = android.os.SystemClock.uptimeMillis()
        var segs = 0
        try {
            while (running) {
                if (android.os.SystemClock.uptimeMillis() - lastReport > 60_000) {
                    lastReport = android.os.SystemClock.uptimeMillis()
                    onStatus("working: read to ${readMs / 1000}s, you're at ${playheadMs() / 1000}s, ${queue.size} waiting, $segs bits of speech, $made lines, ${workMs / 10 / (heardMs / 1000).coerceAtLeast(1)}% of real time; ${extras.cost()}, ${ears.made} captions, $coloured lines coloured")
                    // Speech has to be written well inside the time it takes to say it, or the lines fall behind the film.
                    if (loaded == SubtitleModel.Model.PARAKEET && SubtitleModel.cantKeepUp(heardMs, workMs, readMs - playheadMs())) {
                        SubtitleModel.tooSlow(app); onStatus("Parakeet is too slow on this TV - the lighter model from the next film")
                    }
                }
                val item = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                val made = ArrayList<OurSubtitles.Line>()
                if (gen != generation) { gen = generation; vad.reset(); baseMs = -1; fed = 0; pending = FloatArray(0); highPass.reset(); gS = -1; gE = -1; writtenTo = 0; captions.jumped(); ears.gap(); cues?.jumped() }
                val ms = item.ms
                val samples = highPass.run(item.words)
                // A gap in the sound (a jump the reader made by itself): finish what was waiting, start counting again.
                val expect = if (baseMs < 0) -1L else baseMs + fed * 1000 / RATE
                if (baseMs < 0 || kotlin.math.abs(ms - expect) > 1500) {
                    write(made)
                    vad.reset(); baseMs = ms; fed = 0; pending = FloatArray(0); writtenTo = 0; ears.gap()
                }
                // The extras wait until the words are well ahead of you, and stand aside whenever they aren't.
                val lead = ms - playheadMs()
                ears.take(item, gen)
                var buf = if (pending.isEmpty()) samples else pending + samples
                var off = 0
                while (buf.size - off >= window) {
                    val w = buf.copyOfRange(off, off + window)
                    for (k in 0 until window) ring[((fed + k) % ring.size).toInt()] = w[k]
                    vad.acceptWaveform(w); off += window; fed += window
                }
                pending = if (off < buf.size) buf.copyOfRange(off, buf.size) else FloatArray(0)
                // Only just ahead of you (the start, or after a skip): each line goes up as soon as it's said, rather than
                // waiting to hear whether the sentence goes on.
                val tight = baseMs + fed * 1000 / RATE < playheadMs() + 8_000
                while (!vad.empty()) {
                    val seg = vad.front(); vad.pop()
                    if (gen != generation) break
                    segs++
                    val s0 = seg.start.toLong(); val e0 = s0 + seg.samples.size
                    val who = if (lead > 15_000 && extras.voices) extras.print(seg.samples)?.let { voices.hear(it, seg.samples.size / RATE.toFloat(), baseMs + s0 * 1000 / RATE) } ?: Voices.NOBODY else Voices.NOBODY
                    // A voice heard often enough to be a main one: the lines it has said so far get its colour too.
                    if (who.justGot) {
                        if (gWho.id == who.id) gWho = who                    // the stretch still waiting...
                        linesOf.remove(who.id)?.let { starts ->
                            for (k in made.indices) if (made[k].start in starts) made[k] = made[k].copy(voice = who.colour)       // ...the lines about to go up...
                            onVoice(starts, who.colour); coloured += starts.size                                                 // ...and those already up
                        }
                    }
                    // Close to the last stretch (a breath, not a new scene, nor somebody else answering) and still sentence-sized: hear them as one.
                    val another = gWho.id > 0 && who.id > 0 && gWho.id != who.id
                    if (!tight && gS >= 0 && !another && s0 - gE < RATE * 7 / 10 && e0 - gS < RATE * longest) { gE = e0; if (e0 - s0 > gWhoLen) { gWho = who; gWhoLen = e0 - s0 } }
                    else { write(made); gS = s0; gE = e0; gWho = who; gWhoLen = e0 - s0 }
                }
                // Nothing more said for a second and a half: write the waiting stretch out.
                if (gS >= 0 && (tight || fed - gE > RATE * 3 / 2)) write(made)
                if (made.isNotEmpty() && gen == generation) { this.made += made.size; onLines(made) }
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) { stalledReason = "asr: ${e.javaClass.simpleName}: ${e.message}" }
        finally { try { vad.release() } catch (_: Throwable) {} }
    }

    /**
     * A stretch of speech as proper subtitle cards: each at most two short lines (about 84 characters), broken at the
     * ends of sentences where possible, and timed across the speech by how much of it each card says.
     */
    private fun cards(text: String, start: Long, end: Long): List<OurSubtitles.Line> {
        val max = 84
        val pieces = ArrayList<String>()
        for (sentence in text.split(Regex("(?<=[.!?])\\s+"))) {
            if (sentence.length <= max) { pieces += sentence; continue }
            // A long sentence: break it into chunks of whole words.
            val sb = StringBuilder()
            for (w in sentence.split(' ')) {
                if (sb.isNotEmpty() && sb.length + 1 + w.length > max) { pieces += sb.toString(); sb.clear() }
                if (sb.isNotEmpty()) sb.append(' '); sb.append(w)
            }
            if (sb.isNotEmpty()) pieces += sb.toString()
        }
        // Short sentences share a card ("Is that right?" with the next) as long as it stays small.
        val cards = ArrayList<String>()
        for (p in pieces) {
            val last = cards.lastOrNull()
            if (last != null && last.length + 1 + p.length <= 60) cards[cards.size - 1] = "$last $p" else cards += p
        }
        val total = cards.sumOf { it.length }.coerceAtLeast(1)
        val span = (end - start).coerceAtLeast(500)
        val out = ArrayList<OurSubtitles.Line>()
        var at = start; var said = 0
        for ((i, c) in cards.withIndex()) {
            said += c.length
            val until = if (i == cards.size - 1) end + 300 else start + span * said / total
            out += OurSubtitles.Line(at, until, wrap(c))
            at = until
        }
        return out
    }

    /** Two lines of about 42 characters at most, as on TV. */
    private fun wrap(t: String): String {
        if (t.length <= 42) return t
        val mid = t.length / 2
        val cut = t.lastIndexOf(' ', mid).takeIf { it > 0 } ?: t.indexOf(' ', mid).takeIf { it > 0 } ?: return t
        return t.substring(0, cut) + "\n" + t.substring(cut + 1)
    }

    private fun clean(raw: String, durMs: Long): String? {
        val t = raw.trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return null
        val bare = t.lowercase().trim('.', ',', '!', '?', ' ')
        if (durMs < 1600 && bare in PHANTOM) return null
        // Over noise, speech models make sentences up: the same words over and over, or far more words than the
        // stretch of sound could hold (even fast talkers stay under ~8 words a second).
        val words = t.split(' ')
        if (durMs > 0 && words.size > 3 && words.size * 1000f / durMs > 8f) return null
        val tidy = dedupeRepeats(words)
        if (tidy.size < words.size / 2 && words.size > 6) return null
        return tidy.joinToString(" ")
    }

    /** "go go go go go" → "go go go"; a phrase said three times or more → once. */
    private fun dedupeRepeats(w: List<String>): List<String> {
        val out = ArrayList<String>()
        for (x in w) {
            val k = x.lowercase().trim('.', ',', '!', '?')
            if (out.size >= 2 && out.takeLast(2).all { it.lowercase().trim('.', ',', '!', '?') == k }) continue
            out += x
        }
        for (n in 2..5) {
            var i = 0
            while (i + 3 * n <= out.size) {
                val a = out.subList(i, i + n).joinToString(" ").lowercase()
                if (out.subList(i + n, i + 2 * n).joinToString(" ").lowercase() == a && out.subList(i + 2 * n, i + 3 * n).joinToString(" ").lowercase() == a) {
                    var j = i + n
                    while (j + n <= out.size && out.subList(j, j + n).joinToString(" ").lowercase() == a) j += n
                    repeat(j - (i + n)) { out.removeAt(i + n) }
                } else i++
            }
        }
        return out
    }
}

/** A simple second-order filter for 16 kHz sound (high-pass or low-pass), carrying its state between chunks. */
private class Biquad(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
    fun reset() { x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0 }
    fun run(input: FloatArray): FloatArray {
        val out = FloatArray(input.size)
        for (i in input.indices) {
            val x = input[i].toDouble()
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            out[i] = y.toFloat()
        }
        return out
    }
    companion object {
        private const val FS = 16_000.0
        private const val Q = 0.7071
        fun highPass(f: Double): Biquad {
            val w = 2 * Math.PI * f / FS; val al = Math.sin(w) / (2 * Q); val c = Math.cos(w); val a0 = 1 + al
            return Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - al) / a0)
        }
        fun lowPass(f: Double): Biquad {
            val w = 2 * Math.PI * f / FS; val al = Math.sin(w) / (2 * Q); val c = Math.cos(w); val a0 = 1 + al
            return Biquad((1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - al) / a0)
        }
    }
}
