package com.morgan.minimallauncher

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.GeneralSecurityException

/**
 * A private line to one phone, for typing things you'd rather not type with a remote. The TV shows a QR code holding the
 * name of a letterbox and a lock made for this one use. The phone's page (docs/ring) locks what's typed so that only this
 * TV can open it; the relay in between (`tv-note`) only ever holds scrambled text, and is emptied when this ends.
 *
 * [answer] gets each message, off the main thread, and says what to tell the phone; "done" in that ends it. [ended] is
 * called on that same thread if the code ran out or the line couldn't be opened. [more] goes on the end of the link.
 */
internal class PhoneNote(more: String, private val answer: (JSONObject) -> JSONObject, private val ended: (opened: Boolean) -> Unit) {
    private val keys = PushCodec.newKeys()
    private val boxBytes = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
    private val box = text(boxBytes)
    @Volatile private var over = false

    /** What the QR code says. The part after the # stays on the phone: it's never sent to the website. */
    val link = "$PAGE#b=$box&k=${text(keys.pub)}$more"

    fun start() = apply { kotlin.concurrent.thread(isDaemon = true, name = "phone-note") { run() } }

    fun stop() { over = true }

    private fun run() {
        if (!opened()) { if (!over) ended(false); return }
        val end = android.os.SystemClock.elapsedRealtime() + LIFE
        var phone: ByteArray? = null          // the first phone to send something that opens; nobody else gets a say after that
        var key = ByteArray(0)
        var seen = 0; var sent = 0; var done = false
        try {
            while (!over && !done && android.os.SystemClock.elapsedRealtime() < end) {
                Thread.sleep(1_500)
                val notes = try { call(JSONObject().put("op", "get").put("box", box).put("side", "phone").put("n", seen)).optJSONArray("notes") } catch (e: java.io.IOException) { null } ?: JSONArray()
                for (i in 0 until notes.length()) {
                    if (over || done) break
                    val o = notes.getJSONObject(i); val n = o.optInt("n"); if (n <= seen) continue
                    seen = n
                    val said = try {
                        val (from, locked) = o.optString("data").split('.').map { bytes(it) }
                        if (phone != null && !from.contentEquals(phone)) continue
                        val k = if (phone == null) PushCodec.sharedKey(keys, from, boxBytes, LABEL) else key
                        val plain = PushCodec.unseal(k, locked, "phone$n")
                        phone = from; key = k
                        JSONObject(String(plain))
                    } catch (e: GeneralSecurityException) { continue } catch (e: RuntimeException) { continue } catch (e: org.json.JSONException) { continue }
                    val back = answer(said)
                    done = back.optBoolean("done")
                    sent++
                    val data = text(PushCodec.seal(key, back.toString().toByteArray(), "tv$sent"))
                    for (go in 1..3) try { call(JSONObject().put("op", "put").put("box", box).put("side", "tv").put("n", sent).put("data", data)); break } catch (e: java.io.IOException) { Thread.sleep(1_000) }
                }
            }
            if (done) Thread.sleep(12_000)          // the phone has yet to hear that it worked
        } catch (e: InterruptedException) {
        } finally {
            try { call(JSONObject().put("op", "close").put("box", box)) } catch (_: Exception) {}
        }
        if (!over && !done) ended(true)
    }

    private fun opened(): Boolean {
        for (go in 1..3) { if (over) return false; try { if (call(JSONObject().put("op", "open").put("box", box)).optBoolean("ok")) return true } catch (_: java.io.IOException) {}; Thread.sleep(800) }
        return false
    }

    private fun call(body: JSONObject): JSONObject {
        val conn = URL(RELAY).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"; conn.doOutput = true; conn.connectTimeout = 8_000; conn.readTimeout = 12_000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val said = (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return try { JSONObject(said) } catch (e: org.json.JSONException) { JSONObject() }
        } finally { conn.disconnect() }
    }

    companion object {
        private const val RELAY = "https://ligqohydmupgahmlxqvy.supabase.co/functions/v1/tv-note"
        private const val PAGE = "https://morganpitt2016-a11y.github.io/tv/ring/"
        const val LABEL = "tv phone note 1"
        private const val LIFE = 9 * 60_000L          // the relay empties a box after ten
        private const val WAY = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        private fun text(b: ByteArray) = Base64.encodeToString(b, WAY)
        private fun bytes(s: String) = Base64.decode(s, WAY)
    }
}
