package com.morgan.minimallauncher

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The Ring doorbell, the unofficial way: Ring has no open door for home projects, so this talks to the same servers
 * their own app does. Ring doesn't support it and could change it any day. How it all works comes from ring-client-api
 * by Dusty Greif and contributors (MIT licence, github.com/dgreif/ring).
 *
 * You sign in on Ring's own page on your phone ([RingVisit]), so the TV never sees your email or password. What it keeps
 * is the pass Ring hands back, locked with a key that can't leave this TV; Sign Out throws it away.
 *
 * Everything here blocks: call it off the main thread.
 */
object Ring {
    /** Something to tell the person, in plain words. */
    class Problem(message: String) : Exception(message)
    class SignedOut : Exception("signed out")

    class Camera(val id: Long, val name: String, val bell: Boolean, val battery: Boolean, val offline: Boolean, val liveOff: Boolean)

    private const val AGENT = "android:com.ringapp"
    private const val API = "https://api.ring.com/clients_api/"

    private fun prefs(c: Context) = c.getSharedPreferences("ring", Context.MODE_PRIVATE)       // on its own, so it's in no settings copy or report

    // ---------- Kept on this TV only ----------

    private fun lock(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("ring", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("ring", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    /** Written to the disk before this returns: Ring's pass changes each time, and losing the new one means signing in again. */
    @Synchronized internal fun keep(c: Context, name: String, value: String?) {
        val e = prefs(c).edit()
        if (value == null) e.remove(name) else {
            val ci = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, lock()) }
            e.putString(name, Base64.encodeToString(ci.iv + ci.doFinal(value.toByteArray()), Base64.NO_WRAP))
        }
        e.commit()
    }

    @Synchronized internal fun kept(c: Context, name: String): String? = try {
        prefs(c).getString(name, null)?.let { Base64.decode(it, Base64.NO_WRAP) }?.let { b ->
            String(Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, lock(), GCMParameterSpec(128, b, 0, 12)); doFinal(b, 12, b.size - 12) })
        }
    } catch (e: Exception) { null }

    fun signedIn(c: Context) = prefs(c).contains("pass")

    /** The pop-up when someone presses the doorbell. */
    fun bellOn(c: Context) = prefs(c).getBoolean("bell", true)
    fun setBell(c: Context, on: Boolean) { prefs(c).edit().putBoolean("bell", on).apply() }
    fun soundOn(c: Context) = prefs(c).getBoolean("sound", true)
    fun setSound(c: Context, on: Boolean) { prefs(c).edit().putBoolean("sound", on).apply() }

    /** Ring ties a pass to one device: a random name for this TV, made once. */
    private fun device(c: Context): String = prefs(c).getString("device", null) ?: UUID.randomUUID().toString().also { prefs(c).edit().putString("device", it).commit() }

    fun signOut(c: Context) {
        RingBell.stop()
        access = null; accessUntil = 0; sessionAt = 0; cams = null
        prefs(c).edit().clear().commit()
        try { dir(c).deleteRecursively() } catch (_: Exception) {}
    }

    // ---------- Asking Ring ----------

    private class Reply(val code: Int, val body: ByteArray) {
        val text get() = String(body)
        fun json() = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
    }

    private fun ask(method: String, url: String, json: JSONObject?, headers: Map<String, String>, wait: Int = 20_000, form: String? = null): Reply {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000; conn.readTimeout = wait
            conn.setRequestProperty("User-Agent", AGENT)
            conn.setRequestProperty("Accept", "application/json")          // Ring turns some requests away without it
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val body = form ?: json?.toString()
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", if (form != null) "application/x-www-form-urlencoded" else "application/json")
                conn.outputStream.use { it.write(body.toByteArray()) }
            } else if (method != "GET") { conn.doOutput = true; conn.setFixedLengthStreamingMode(0); conn.outputStream.close() }
            val code = conn.responseCode
            return Reply(code, (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0))
        } finally { conn.disconnect() }
    }

    /** A fresh sign-in for this TV. */
    internal fun visit(c: Context) = RingVisit(device(c))

    /** You're in: swap the code Ring gave your phone for this TV's pass. */
    internal fun finish(c: Context, visit: RingVisit, code: String) {
        val r = ask("POST", "${RingVisit.SITE}/oauth/token", null, mapOf("hardware_id" to device(c)), form = visit.swap(code))
        if (r.code == 400 || r.code == 401) throw Problem("Ring says that address is used up or too old. Sign in again from step 1, then paste the new one.")
        if (r.code !in 200..299) throw Problem("Ring let you in, but then wouldn’t finish (${r.code}). Try again in a few minutes.")
        take(c, r.json()); cams = null
    }

    private fun take(c: Context, j: JSONObject) {
        val pass = j.optString("refresh_token"); val key = j.optString("access_token")
        if (pass.isBlank() || key.isBlank()) throw Problem("Ring’s answer didn’t make sense. Try again.")
        keep(c, "pass", pass)
        access = key; accessUntil = System.currentTimeMillis() + (j.optLong("expires_in", 3600) - 120).coerceAtLeast(60) * 1000
    }

    @Volatile private var access: String? = null
    private var accessUntil = 0L
    private var sessionAt = 0L
    private val passLock = Any()

    /** The hour-long key, renewed with the saved pass when it runs out (one at a time: each pass works once). */
    private fun key(c: Context, stale: String? = null): String = synchronized(passLock) {
        access?.takeIf { it != stale && System.currentTimeMillis() < accessUntil }?.let { return it }
        val pass = kept(c, "pass") ?: throw SignedOut()
        val r = ask("POST", "https://oauth.ring.com/oauth/token", JSONObject().put("client_id", "ring_official_android").put("scope", "client")
            .put("grant_type", "refresh_token").put("refresh_token", pass), mapOf("2fa-support" to "true", "2fa-code" to "", "hardware_id" to device(c)))
        if (r.code in 200..299) { take(c, r.json()); return access!! }
        // Only when Ring says the pass itself is no good is it thrown away; anything else may just be a bad moment.
        if (r.code in listOf(400, 401) && r.json().optString("error") == "invalid_grant") { signOut(c); throw SignedOut() }
        throw java.io.IOException("sign-in renewal: ${r.code}")
    }

    private fun call(c: Context, method: String, url: String, json: JSONObject? = null, headers: Map<String, String> = emptyMap(), wait: Int = 20_000): Reply {
        var k = key(c)
        if (System.currentTimeMillis() - sessionAt > 12 * 3_600_000L && url != API + "session") {
            sessionAt = System.currentTimeMillis()          // Ring forgets a device it hasn't heard from in a day
            try { call(c, "POST", API + "session", JSONObject().put("device", JSONObject().put("hardware_id", device(c)).put("metadata", about()).put("os", "android"))) }
            catch (e: SignedOut) { throw e } catch (e: Exception) { sessionAt = 0 }
        }
        for (go in 0..1) {
            val r = ask(method, url, json, headers + mapOf("Authorization" to "Bearer $k", "hardware_id" to device(c)), wait)
            if (r.code == 401 && go == 0) { k = key(c, stale = k); continue }
            return r
        }
        throw java.io.IOException("refused")
    }

    private fun about() = JSONObject().put("api_version", 11).put("device_model", "MinimalTVLauncher")
    private fun Reply.ok(what: String) = also { if (code !in 200..299) throw java.io.IOException("$what: $code ${why()}".trim()) }
    /** Ring's own reason for saying no, with anything that looks like an id, a key or an address taken out. */
    private fun Reply.why() = text.replace(Regex("[A-Za-z0-9_:.@+/=-]{20,}"), "…").replace(Regex("\\d{5,}"), "…").replace(Regex("\\S+@\\S+"), "…").replace(Regex("\\s+"), " ").take(160)

    // ---------- Doorbells and cameras ----------

    @Volatile private var cams: List<Camera>? = null

    /** Doorbells first. Remembered while the launcher runs. */
    fun cameras(c: Context, fresh: Boolean = false): List<Camera> {
        if (!fresh) cams?.let { return it }
        val j = call(c, "GET", API + "ring_devices").ok("devices").json()
        val out = ArrayList<Camera>()
        for ((list, bell) in listOf("doorbots" to true, "authorized_doorbots" to true, "stickup_cams" to false)) {
            val a = j.optJSONArray(list) ?: JSONArray()
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val s = o.optJSONObject("settings")
                out += Camera(o.optLong("id"), o.optString("description").ifBlank { if (bell) "Doorbell" else "Camera" }, bell,
                    battery = !o.isNull("battery_life") && s?.optString("power_mode") != "wired",
                    offline = o.optJSONObject("alerts")?.optString("connection") == "offline", liveOff = s?.optBoolean("live_view_disabled") == true)
            }
        }
        out.firstOrNull()?.let { prefs(c).edit().putLong("main", it.id).putString("name", it.name).apply() }
        return out.also { cams = it }
    }

    /** The main doorbell's id and name from last time, for the tile (no waiting). */
    fun main(c: Context): Pair<Long, String>? = prefs(c).getLong("main", 0L).takeIf { it != 0L }?.let { it to (prefs(c).getString("name", null) ?: "Doorbell") }

    private fun dir(c: Context) = File(c.filesDir, "ring").apply { mkdirs() }
    /** The last picture seen from it (kept inside the app, where nothing else can look). */
    fun picture(c: Context, id: Long) = File(dir(c), "$id.jpg")
    fun savePicture(c: Context, id: Long, jpg: ByteArray) {
        if (jpg.size < 1000) return
        val tmp = File(dir(c), "$id.${Thread.currentThread().id}.part")
        try { tmp.writeBytes(jpg); tmp.renameTo(picture(c, id)) } catch (_: Exception) { tmp.delete() }
    }

    /** A new still from the camera: true if one came. A battery doorbell isn't woken for it unless [wake]. */
    fun snapshot(c: Context, cam: Camera, wake: Boolean = !cam.battery): Boolean {
        if (cam.offline) return false
        val r = try { call(c, "GET", "https://app-snaps.ring.com/snapshots/next/${cam.id}" + if (wake) "?extras=force" else "", headers = mapOf("Accept" to "image/jpeg"), wait = 16_000) }
            catch (e: SignedOut) { throw e } catch (e: Exception) { return false }
        if (r.code !in 200..299 || r.body.size < 1000) return false
        savePicture(c, cam.id, r.body)
        return true
    }

    /** A one-time ticket to start a live call. */
    fun ticket(c: Context): String =
        call(c, "POST", "https://prd-api-us.prd.rings.solutions/api/v1/clap/ticket/request/signalsocket").ok("ticket").json().optString("ticket").ifBlank { throw java.io.IOException("no ticket") }

    // ---------- Doorbell presses ----------

    /** Tells Ring where to send alerts for this TV, and asks for each doorbell's presses. */
    fun sendAlertsTo(c: Context, address: String) {
        call(c, "PATCH", API + "device", JSONObject().put("device", JSONObject().put("metadata", about().put("pn_dict_version", "2.0.0").put("pn_service", "fcm"))
            .put("os", "android").put("push_notification_token", address))).ok("alerts")
        for (cam in cameras(c)) if (cam.bell) call(c, "POST", API + "doorbots/${cam.id}/subscribe").ok("subscribe")
    }

    /** For the TV's log: which part of asking for alerts Ring refuses. One thing is changed at a time. */
    fun tryAlerts(c: Context): String {
        if (!signedIn(c)) return "alerts: not signed in"
        val address = try { kept(c, "line")?.let { JSONObject(it).optString("address") } } catch (e: Exception) { null }.orEmpty()
        val full = { about().put("pn_dict_version", "2.0.0").put("pn_service", "fcm") }
        fun go(what: String, method: String, path: String, device: JSONObject) = try {
            val r = call(c, method, API + path, JSONObject().put("device", device)); "$what: ${r.code} ${r.why()}"
        } catch (e: Exception) { "$what: ${e.javaClass.simpleName} ${e.message}" }
        return listOf("address: ${if (address.isBlank()) "none" else "${address.length} letters"}",
            go("session", "POST", "session", JSONObject().put("hardware_id", device(c)).put("metadata", about()).put("os", "android")),
            go("as now", "PATCH", "device", JSONObject().put("metadata", full()).put("os", "android").put("push_notification_token", address)),
            go("no address", "PATCH", "device", JSONObject().put("metadata", full()).put("os", "android")),
            go("with this TV's id", "PATCH", "device", JSONObject().put("hardware_id", device(c)).put("metadata", full()).put("os", "android").put("push_notification_token", address)),
            go("address only", "PATCH", "device", JSONObject().put("os", "android").put("push_notification_token", address))).joinToString("\n")
    }

    /** For the TV's log: how things are, with nothing personal. */
    fun status(c: Context): String {
        if (!signedIn(c)) return "ring: not signed in"
        val list = try { cameras(c, fresh = true) } catch (e: Exception) { return "ring: signed in, but ${e.javaClass.simpleName} ${e.message}" }
        return "ring: signed in · ${list.count { it.bell }} doorbells, ${list.count { !it.bell }} cameras · " +
            list.joinToString { (if (it.battery) "battery" else "wired") + (if (it.offline) " offline" else "") + (if (it.liveOff) " live view off" else "") } + " · pop-ups ${if (bellOn(c)) RingBell.state else "off"}"
    }
}
