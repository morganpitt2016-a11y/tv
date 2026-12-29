package com.morgan.minimallauncher

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest

/**
 * The speech model for Morgan's Subtitles, from sherpa-onnx's official releases:
 *  - Parakeet TDT-CTC 110M (English) by NVIDIA NeMo and Suno.ai, CC-BY-4.0, its transducer half: the CTC half stutters on
 *    film sound ("enginine", "inin"). Fewer wrong words than the one before it (measured on real films, tools/subs-test
 *    on the test/subtitle-accuracy branch).
 *  - Moonshine Base (English, MIT licence): the one before, used until Parakeet has arrived, or if it's too slow here.
 *  - Moonshine Tiny (English, MIT licence): for a few spoken words, see [VoiceEngine] - never for subtitles.
 * Downloaded once (about 100 MB) the first time it's needed, checked against its published SHA-256 fingerprint while it
 * downloads, and thrown away if it doesn't match - nothing unchecked is ever used.
 */
object SubtitleModel {
    enum class Model(val folder: String, val sha256: String, val files: Set<String>) {
        PARAKEET("sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8", "f628312e9fdf8686374cb01a69425c41732529d540860311f16f37cbc32cfe9b",
            setOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")),
        MOONSHINE("sherpa-onnx-moonshine-base-en-quantized-2026-02-27", "43232c1d13013d37317163baec3135bd771a186a4356f28c889bab453bb0e891",
            setOf("encoder_model.ort", "decoder_model_merged.ort", "tokens.txt")),
        TINY("sherpa-onnx-moonshine-tiny-en-quantized-2026-02-27", "9ec31b342d8fa3240c3b81b8f82e1cf7e3ac467c93ca5a999b741d5887164f8d",
            setOf("encoder_model.ort", "decoder_model_merged.ort", "tokens.txt"));
        val url get() = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$folder.tar.bz2"
    }

    /**
     * The one this TV should use: [SLOW] is set where Parakeet can't keep up. (An older "subs_model" isn't read any more:
     * it was set after a single busy minute, even on TVs that keep up well.)
     */
    private const val SLOW = "subs_too_slow"
    private fun wanted(c: Context) = if (Prefs.bool(c, SLOW, false)) Model.MOONSHINE else Model.PARAKEET
    fun dir(c: Context, m: Model) = File(c.filesDir, "stt/${m.folder}")
    private fun has(c: Context, m: Model) = m.files.all { File(dir(c, m), it).let { f -> f.exists() && f.length() > 0 } }

    /** The model to use right now: the wanted one, or whichever is already here. Null if neither is. */
    fun current(c: Context): Model? = wanted(c).takeIf { has(c, it) } ?: Model.values().firstOrNull { it != Model.TINY && has(c, it) }
    fun ready(c: Context) = current(c) != null

    /** Parakeet couldn't keep up with a film on this TV: the lighter one from now on. */
    fun tooSlow(c: Context) = Prefs.setBool(c, SLOW, true)

    /**
     * Is Parakeet more than this TV can manage? Only after three minutes of speech, when writing it takes nearly as long as
     * saying it and the lines are only just ahead of the film: a busy minute (just updated, or just started) isn't a slow TV.
     */
    fun cantKeepUp(heardMs: Long, workMs: Long, leadMs: Long) = heardMs > 180_000 && workMs > heardMs * 85 / 100 && leadMs < 10_000

    /** This TV already makes subtitles, but not with the wanted model: fetch it while nothing is playing. Off the main thread. */
    fun upgrade(c: Context) {
        // Models no longer used make room (they can always be downloaded again).
        File(c.filesDir, "stt").listFiles()?.filter { f -> f.isDirectory && f.name.startsWith("sherpa-onnx-") && Model.values().none { it.folder == f.name } }
            ?.forEach { it.deleteRecursively() }
        // The lighter one is only for TVs the better one is too much for: about 150 MB back.
        if (wanted(c) == Model.PARAKEET && has(c, Model.PARAKEET)) dir(c, Model.MOONSHINE).deleteRecursively()
        if (ready(c) && !has(c, wanted(c)) && engineOk) {
            val ok = fetch(c, wanted(c))
            Diag.send(c, "player", "subtitle model ${wanted(c)}: " + if (ok) "ready" else "failed - $lastError")
        }
        if (ready(c) && engineOk) SubtitleExtras.fetchMissing(c)
    }

    /** Can this TV run the engine at all (the 32-bit Android build is included; other kinds of box go without). */
    val engineOk: Boolean by lazy {
        try { System.loadLibrary("onnxruntime"); System.loadLibrary("sherpa-onnx-jni"); true } catch (e: Throwable) { false }
    }

    @Volatile var downloading = false
        private set
    @Volatile var progress = 0          // percent
    @Volatile var lastError: String? = null

    /** Fetch the model if it isn't here (blocking - call off the main thread). True once it's ready. */
    fun ensure(c: Context): Boolean = ready(c) || fetch(c, wanted(c))

    /** The small one for spoken words: here already, or fetched now (28 MB, blocking - off the main thread). */
    fun ensureQuick(c: Context): Boolean = has(c, Model.TINY) || fetch(c, Model.TINY)
    fun quickReady(c: Context) = has(c, Model.TINY)
    /** Any one of them, for the TV's own speed tests. */
    fun ensureFor(c: Context, m: Model): Boolean = has(c, m) || fetch(c, m)

    @Synchronized private fun fetch(c: Context, m: Model): Boolean =
        has(c, m) || grab(c, m.url, m.sha256, dir(c, m), m.files, needMb = 250)

    /**
     * Fetch [url] into the folder [d] (blocking - off the main thread): the wanted [files] out of a .tar.bz2, or the one
     * file itself. Checked against its fingerprint as it downloads; if that doesn't match, nothing is kept.
     */
    @Synchronized fun grab(c: Context, url: String, sha256: String, d: File, files: Set<String>, needMb: Int): Boolean {
        val free = c.filesDir.usableSpace
        if (free < (needMb + 10L) * 1024 * 1024) { lastError = "not enough space on this TV (needs about $needMb MB free)"; return false }
        downloading = true; progress = 0; lastError = null
        val tmp = File(c.filesDir, "stt/.incoming").apply { deleteRecursively(); mkdirs() }
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000; conn.readTimeout = 30_000; conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", Net.USER_AGENT)
            if (conn.responseCode !in 200..299) throw java.io.IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            val md = MessageDigest.getInstance("SHA-256")
            var seen = 0L
            val counting = object : java.io.FilterInputStream(conn.inputStream) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = super.read(b, off, len)
                    if (n > 0) { seen += n; if (total > 0) progress = (seen * 100 / total).toInt() }
                    return n
                }
            }
            DigestInputStream(counting.buffered(1 shl 16), md).use { digest ->
                if (!url.endsWith(".tar.bz2")) File(tmp, files.single()).outputStream().use { digest.copyTo(it) }
                else TarArchiveInputStream(BZip2CompressorInputStream(digest)).use { tar ->
                    while (true) {
                        val e = tar.nextEntry ?: break
                        val name = e.name.substringAfterLast('/')
                        if (e.isDirectory || name !in files) continue
                        File(tmp, name).outputStream().use { tar.copyTo(it) }
                    }
                    // Read to the very end so the fingerprint covers the whole download.
                    val sink = ByteArray(1 shl 16); while (digest.read(sink) >= 0) { }
                }
            }
            conn.disconnect()
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (got != sha256) throw SecurityException("fingerprint didn't match")
            if (!files.all { File(tmp, it).length() > 0 }) throw java.io.IOException("files missing")
            d.deleteRecursively(); d.parentFile?.mkdirs()
            if (!tmp.renameTo(d)) throw java.io.IOException("couldn't move into place")
            return true
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            tmp.deleteRecursively()
            return false
        } finally { downloading = false }
    }
}
