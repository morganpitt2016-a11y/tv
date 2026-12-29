package com.morgan.minimallauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.util.UUID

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
    open class Problem(message: String) : Exception(message)
    /** Ring won't talk to the internet address this TV is using, which on a VPN is one shared with strangers (it answers 406 to everything). */
    class Refused(val vpn: Boolean) : Problem(if (vpn) "Ring is turning away the address your VPN gave this TV. Open the VPN app, choose Change City, then try again."
        else "Ring is turning this TV away for now. Try again in an hour.")
    class SignedOut : Exception("signed out")

    class Camera(val id: Long, val name: String, val bell: Boolean, val battery: Boolean, val offline: Boolean, val liveOff: Boolean)

    private const val AGENT = "android:com.ringapp"
    private const val API = "https://api.ring.com/clients_api/"

    // Kept on this TV only.
    private val vault = Vault(Vault.RING)
    private fun prefs(c: Context) = vault.prefs(c)
    internal fun keep(c: Context, name: String, value: String?) = vault.keep(c, name, value)
    internal fun kept(c: Context, name: String): String? = vault.kept(c, name)

    fun signedIn(c: Context) = prefs(c).contains("pass")

    /** The pop-up when someone presses the doorbell. */
    fun bellOn(c: Context) = prefs(c).getBoolean("bell", true)
    fun setBell(c: Context, on: Boolean) { prefs(c).edit().putBoolean("bell", on).apply() }
    /**
     * How live video is asked for: the only format to take ("h264", "h265" or "" for any) and how long to hold it, in ms, so late pieces can still arrive.
     * Left to choose, Ring sends H.265 and drops to a small H.264 picture when too much goes missing. Asking for H.264 alone gave no picture at all
     * (29 Dec, twice), so any is the default.
     */
    fun video(c: Context): Pair<String, Int> = prefs(c).let { (it.getString("format", "") ?: "") to it.getInt("hold", 0) }
    fun setVideo(c: Context, format: String, hold: Int) { prefs(c).edit().putString("format", format.filter { it.isLetterOrDigit() }).putInt("hold", hold.coerceIn(0, 4000)).apply() }
    /** Who turns the doorbell's video into pictures: our page (own), or the TV's web engine, told not to hold any back (eager) or left alone (plain). */
    fun decoder(c: Context): String = prefs(c).getString("decoder", null) ?: "own"
    fun setDecoder(c: Context, d: String) { if (d in listOf("own", "eager", "plain")) prefs(c).edit().putString("decoder", d).apply() }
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

    private class Reply(val code: Int, val body: ByteArray, val takenAt: Long = 0L) {
        val text get() = String(body)
        fun json() = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
    }

    private fun ask(c: Context, method: String, url: String, json: JSONObject?, headers: Map<String, String>, wait: Int = 20_000, form: String? = null): Reply {
        val body = form ?: json?.toString()
        val conn = java.net.URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000; conn.readTimeout = wait
            conn.setRequestProperty("User-Agent", AGENT)
            conn.setRequestProperty("Accept", "application/json")          // Ring turns some requests away without it
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", if (form != null) "application/x-www-form-urlencoded" else "application/json")
            } else if (method != "GET") { conn.doOutput = true; conn.setFixedLengthStreamingMode(0) }
            if (body != null) conn.outputStream.use { it.write(body.toByteArray()) } else if (method != "GET") conn.outputStream.close()
            val code = conn.responseCode
            if (code == 406) throw Refused(Xtream.vpnOn(c))
            return Reply(code, (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0), conn.getHeaderField("X-Time-Millis")?.toLongOrNull() ?: 0L)
        } finally { conn.disconnect() }
    }

    /** A fresh sign-in for this TV. */
    internal fun visit(c: Context) = RingVisit(device(c))

    /** You're in: swap the code Ring gave your phone for this TV's pass. */
    internal fun finish(c: Context, visit: RingVisit, code: String) {
        val r = ask(c, "POST", "${RingVisit.SITE}/oauth/token", null, mapOf("hardware_id" to device(c)), form = visit.swap(code))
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
        val r = ask(c, "POST", "https://oauth.ring.com/oauth/token", JSONObject().put("client_id", "ring_official_android").put("scope", "client")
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
            val r = ask(c, method, url, json, headers + mapOf("Authorization" to "Bearer $k", "hardware_id" to device(c)), wait)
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
    /** [at] is when it was taken: Ring's own can be from hours ago, and never replaces a newer one. */
    @Synchronized fun savePicture(c: Context, id: Long, jpg: ByteArray, at: Long = System.currentTimeMillis()) {
        if (jpg.size < 1000 || at < picture(c, id).lastModified()) return
        val tmp = File(dir(c), "$id.${Thread.currentThread().id}.part")
        try { tmp.writeBytes(jpg); tmp.setLastModified(at); tmp.renameTo(picture(c, id)) } catch (_: Exception) { tmp.delete() }
    }

    /** A new still from the camera: true if one came. A battery doorbell isn't woken for it unless [wake]. */
    fun snapshot(c: Context, cam: Camera, wake: Boolean = !cam.battery): Boolean {
        if (cam.offline) return false
        val r = try { call(c, "GET", "https://app-snaps.ring.com/snapshots/next/${cam.id}" + if (wake) "?extras=force" else "", headers = mapOf("Accept" to "image/jpeg"), wait = 16_000) }
            catch (e: SignedOut) { throw e } catch (e: Exception) { return false }
        if (r.code !in 200..299 || r.body.size < 1000) return false
        savePicture(c, cam.id, r.body, if (r.takenAt in 1..System.currentTimeMillis()) r.takenAt else if (wake) System.currentTimeMillis() else 1L)
        return true
    }

    /** The picture from a press at [pressed]: Ring's own for it if the alert named one ([uuid]), or else a new one. False if there's only an older one. */
    fun pressPicture(c: Context, cam: Camera, uuid: String, pressed: Long): Boolean {
        if (cam.offline) return false
        val named = uuid.substringBefore(':').takeIf { u -> u.length in 8..64 && u.all { it.isLetterOrDigit() || it == '-' } && u.any { it != '0' && it != '-' } }
        for (ask in listOfNotNull(named?.let { "?uuid=$it" }, "?extras=force", "?extras=force")) {
            val r = try { call(c, "GET", "https://app-snaps.ring.com/snapshots/next/${cam.id}$ask", headers = mapOf("Accept" to "image/jpeg"), wait = 10_000) }
                catch (e: SignedOut) { throw e } catch (e: Exception) { continue }
            val now = System.currentTimeMillis()
            val mine = ask.startsWith("?uuid")
            val good = r.code in 200..299 && r.body.size >= 1000 && (r.takenAt >= pressed - 5_000 || (mine && r.takenAt == 0L))
            Diag.send(c, "ring", "bell: picture ${if (mine) "named" else "new"}, ${r.code}, ${if (r.takenAt > 0) "taken ${(r.takenAt - pressed) / 1000} s after the press" else "no time"}${if (good) "" else ", not used"}")
            if (good) { savePicture(c, cam.id, r.body, if (r.takenAt in 1..now) r.takenAt else now); return true }
        }
        return false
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
            val r = call(c, method, API + path, JSONObject().put("device", device)); "$what: ${r.code} ${if (r.code in 200..299) "" else r.why()}"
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
            list.joinToString { (if (it.battery) "battery" else "wired") + (if (it.offline) " offline" else "") + (if (it.liveOff) " live view off" else "") } + " · pop-ups ${if (bellOn(c)) RingBell.state else "off"}" + signal(c, list)
    }

    /** How well each one in use hears your Wi-Fi: about -50 is strong, below -70 is weak. Never the network's name. */
    private fun signal(c: Context, list: List<Camera>) = list.filter { !it.offline }.joinToString("") { cam ->
        try {
            val h = call(c, "GET", API + (if (cam.bell) "doorbots/" else "cameras/") + cam.id + "/health").ok("health").json().optJSONObject("device_health")
            " · Wi-Fi ${h?.opt("latest_signal_strength")} (${h?.opt("latest_signal_category")}), usually ${h?.opt("average_signal_strength")}, battery ${h?.opt("battery_percentage")}"
        } catch (e: Exception) { " · Wi-Fi unknown" }
    }
}
