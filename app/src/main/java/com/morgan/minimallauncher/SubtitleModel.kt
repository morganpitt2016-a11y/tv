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
 * The speech model for Morgan's Subtitles: Moonshine Base (English, MIT licence) from sherpa-onnx's official releases.
 * Downloaded once (about 106 MB) the first time it's needed, checked against its published SHA-256 fingerprint while it
 * downloads, and thrown away if it doesn't match - nothing unchecked is ever used.
 */
object SubtitleModel {
    private const val NAME = "sherpa-onnx-moonshine-base-en-quantized-2026-02-27"
    private const val URL_ = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$NAME.tar.bz2"
    private const val SHA256 = "43232c1d13013d37317163baec3135bd771a186a4356f28c889bab453bb0e891"
    private val FILES = setOf("encoder_model.ort", "decoder_model_merged.ort", "tokens.txt")

    fun dir(c: Context) = File(c.filesDir, "stt/$NAME")
    fun ready(c: Context) = FILES.all { File(dir(c), it).let { f -> f.exists() && f.length() > 0 } }

    /** Can this TV run the engine at all (the 32-bit Android build is included; other kinds of box go without). */
    val engineOk: Boolean by lazy {
        try { System.loadLibrary("onnxruntime"); System.loadLibrary("sherpa-onnx-jni"); true } catch (e: Throwable) { false }
    }

    @Volatile var downloading = false
        private set
    @Volatile var progress = 0          // percent
    @Volatile var lastError: String? = null

    /** Fetch the model if it isn't here (blocking - call off the main thread). True once it's ready. */
    @Synchronized fun ensure(c: Context): Boolean {
        if (ready(c)) return true
        val free = c.filesDir.usableSpace
        if (free < 260L * 1024 * 1024) { lastError = "not enough space on this TV (needs about 250 MB free)"; return false }
        downloading = true; progress = 0; lastError = null
        val tmp = File(c.filesDir, "stt/.incoming").apply { deleteRecursively(); mkdirs() }
        try {
            val conn = URL(URL_).openConnection() as HttpURLConnection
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
                TarArchiveInputStream(BZip2CompressorInputStream(digest)).use { tar ->
                    while (true) {
                        val e = tar.nextEntry ?: break
                        val name = e.name.substringAfterLast('/')
                        if (e.isDirectory || name !in FILES) continue
                        File(tmp, name).outputStream().use { tar.copyTo(it) }
                    }
                    // Read to the very end so the fingerprint covers the whole download.
                    val sink = ByteArray(1 shl 16); while (digest.read(sink) >= 0) { }
                }
            }
            conn.disconnect()
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (got != SHA256) throw SecurityException("fingerprint didn't match")
            if (!FILES.all { File(tmp, it).length() > 0 }) throw java.io.IOException("files missing")
            val d = dir(c); d.deleteRecursively(); d.parentFile?.mkdirs()
            if (!tmp.renameTo(d)) throw java.io.IOException("couldn't move into place")
            return true
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            tmp.deleteRecursively()
            return false
        } finally { downloading = false }
    }
}
