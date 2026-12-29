package com.morgan.minimallauncher

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Playing your own Xbox on a TV it isn't plugged into: the Xbox sends its picture over the home network and the TV sends
 * back the controller. It's Xbox's own Remote Play, the unofficial way: Microsoft makes no app for most TVs, so this talks
 * to the servers their web page does, and they could change it any day. How it works comes from Greenlight and xal-node by
 * Jim Kroon (UnknownSKL) and contributors (MIT licence, github.com/unknownskl).
 *
 * You sign in on Microsoft's own page on your phone, so the TV never sees your email or password. What it keeps is the pass
 * Microsoft hands back, in a [Vault] that never leaves this TV.
 *
 * Everything here blocks: call it off the main thread.
 */
internal object XboxPlay {
    /** Something to tell the person, in plain words. */
    class Problem(message: String, val log: String = message) : Exception(message)
    class SignedOut : Exception("signed out")

    /** Xbox's own public app id, the same for everybody who signs in on their page. Not a secret. */
    private const val APP = "1f907974-e22b-4810-a9de-d9647380c97e"
    private const val SCOPE = "xboxlive.signin openid profile offline_access"
    private const val LOGIN = "https://login.microsoftonline.com/consumers/oauth2/v2.0/"
    private const val PASS = "pass"
    private val vault = Vault(Vault.XBOX)

    fun signedIn(c: Context) = vault.prefs(c).contains(PASS)

    /** Forgets everything: the sign-in and the PIN. */
    fun signOut(c: Context) { access = null; home = null; vault.prefs(c).edit().clear().commit() }

    // ---------- Which way this TV opens the Xbox ----------

    /** "wifi" to use Wi-Fi even on the Xbox's own TV; nothing means that one changes its input instead. */
    const val HOW = "xbox_how"

    /** Over Wi-Fi on every TV but the one it's plugged into (an LG), unless Settings says otherwise. */
    fun overWifi(c: Context) = overWifi(Prefs.string(c, HOW), LgTv.maybeOurs(c))
    internal fun overWifi(chosen: String?, itsOwnTv: Boolean) = !itsOwnTv || chosen == "wifi"

    /** Everywhere but its own TV, you can't set this up without choosing a PIN. */
    fun needsPin(c: Context) = !LgTv.maybeOurs(c) || hasPin(c)

    // ---------- The PIN ----------

    private const val PIN = "pin"; private const val WRONG = "wrong"; private const val WAIT = "wait"
    private const val TRIES = 5
    private const val REST = 5 * 60_000L

    fun hasPin(c: Context) = vault.prefs(c).contains(PIN)
    fun goodPin(s: String) = s.length in 4..8 && s.all { it in '0'..'9' }

    fun setPin(c: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        vault.keep(c, PIN, Base64.encodeToString(salt, Base64.NO_WRAP) + ":" + Base64.encodeToString(mash(pin, salt), Base64.NO_WRAP))
        vault.prefs(c).edit().remove(WRONG).remove(WAIT).commit()
    }

    private fun mash(pin: String, salt: ByteArray) = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(PBEKeySpec(pin.toCharArray(), salt, 20_000, 256)).encoded

    /** How long until another PIN may be tried, or 0. */
    fun resting(c: Context, now: Long = System.currentTimeMillis()): Long = restLeft(vault.prefs(c).getLong(WAIT, 0), now)
    /** Never longer than one rest, even if the clock was wrong when it began. */
    internal fun restLeft(until: Long, now: Long) = (until - now).coerceIn(0, REST)

    /** True if it's right. The count of wrong ones is on the disk before the answer is given, so turning the TV off doesn't clear it. */
    @Synchronized fun tryPin(c: Context, pin: String): Boolean {
        if (resting(c) > 0) return false
        val p = vault.prefs(c); val wrong = p.getInt(WRONG, 0) + 1
        p.edit().putInt(WRONG, wrong).apply { if (wrong >= TRIES) { putLong(WAIT, System.currentTimeMillis() + REST); putInt(WRONG, 0) } }.commit()
        val (salt, want) = vault.kept(c, PIN)?.split(':')?.map { Base64.decode(it, Base64.NO_WRAP) } ?: return false
        if (!MessageDigest.isEqual(mash(pin, salt), want)) return false
        p.edit().remove(WRONG).remove(WAIT).commit()
        return true
    }
    fun triesLeft(c: Context) = TRIES - vault.prefs(c).getInt(WRONG, 0)

    // ---------- Asking Microsoft ----------

    private class Reply(val code: Int, val text: String) {
        val ok get() = code in 200..299
        fun json() = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
        fun ok(what: String) = also { if (!ok) throw Problem("Xbox didn’t answer properly. Try again.", "$what: $code ${clean(text)}") }
    }

    /** What went wrong, for the TV's log, with anything that could be a key, an id or a name taken out. */
    internal fun clean(s: String) = s.replace(Regex("[A-Za-z0-9_:.@+/=-]{24,}"), "…").replace(Regex("[0-9A-Fa-f]{12,}"), "…").replace(Regex("\\S+@\\S+"), "…").replace(Regex("\\s+"), " ").take(200)

    private fun ask(method: String, url: String, body: String? = null, headers: Map<String, String> = emptyMap(), type: String = "application/json"): Reply {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000; conn.readTimeout = 25_000
            conn.setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", type)
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            return Reply(code, (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { String(it.readBytes()) }.orEmpty())
        } finally { conn.disconnect() }
    }

    private fun form(url: String, vararg p: Pair<String, String>) =
        ask("POST", url, p.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }, type = "application/x-www-form-urlencoded")

    // ---------- Signing in, on your phone ----------

    /** One go at signing in: [words] is typed on (or carried by the QR code to) Microsoft's page. */
    class Code(internal val device: String, val words: String, private val page: String, var every: Long, private val until: Long) {
        val link get() = page + (if ('?' in page) "&" else "?") + "otc=" + words
        val short get() = page.removePrefix("https://").removePrefix("www.")
        val over get() = SystemClock.elapsedRealtime() > until
    }

    fun code(): Code {
        val j = form(LOGIN + "devicecode", "client_id" to APP, "scope" to SCOPE).ok("code").json()
        val words = j.optString("user_code"); val page = j.optString("verification_uri")
        if (words.isBlank() || !page.startsWith("https://")) throw Problem("Microsoft’s answer didn’t make sense. Try again.")
        return Code(j.optString("device_code"), words, page, j.optLong("interval", 5).coerceIn(2, 30) * 1000, SystemClock.elapsedRealtime() + j.optLong("expires_in", 900) * 1000)
    }

    /** True once you've signed in on your phone; false while it's still waiting. */
    fun signedInYet(c: Context, code: Code): Boolean {
        val r = form(LOGIN + "token", "grant_type" to "urn:ietf:params:oauth:grant-type:device_code", "client_id" to APP, "device_code" to code.device)
        if (r.ok) { take(c, r.json()); home = null; return true }
        when (val why = r.json().optString("error")) {
            "authorization_pending" -> return false
            "slow_down" -> { code.every += 5000; return false }
            "authorization_declined", "access_denied" -> throw Problem("You said no on your phone. Press OK to try again.", why)
            "expired_token", "code_expired" -> throw Problem("That code has run out. Press OK for a new one.", why)
            else -> throw Problem("Microsoft didn’t accept that. Press OK to try again.", "token: ${r.code} $why")
        }
    }

    private fun take(c: Context, j: JSONObject) {
        val pass = j.optString("refresh_token"); val key = j.optString("access_token")
        if (pass.isBlank() || key.isBlank()) throw Problem("Microsoft’s answer didn’t make sense. Try again.")
        vault.keep(c, PASS, pass)
        access = key; accessUntil = SystemClock.elapsedRealtime() + (j.optLong("expires_in", 3600) - 120).coerceAtLeast(60) * 1000
    }

    @Volatile private var access: String? = null
    private var accessUntil = 0L

    /** The hour-long key, renewed with the saved pass when it runs out. */
    @Synchronized private fun key(c: Context): String {
        access?.takeIf { SystemClock.elapsedRealtime() < accessUntil }?.let { return it }
        val pass = vault.kept(c, PASS) ?: throw SignedOut()
        val r = form(LOGIN + "token", "client_id" to APP, "grant_type" to "refresh_token", "refresh_token" to pass, "scope" to SCOPE)
        if (r.ok) { take(c, r.json()); return access!! }
        // Only when Microsoft says the pass itself is no good is it thrown away (the PIN stays); anything else may be a bad moment.
        if (r.code == 400 && r.json().optString("error") == "invalid_grant") { vault.keep(c, PASS, null); access = null; throw SignedOut() }
        throw Problem("Microsoft didn’t answer. Try again.", "renewal: ${r.code}")
    }

    // ---------- Your Xbox ----------

    /** Where this account's consoles answer, and the key for it. */
    private class Home(val key: String, val bases: List<String>, val until: Long)
    @Volatile private var home: Home? = null

    private fun xbl(url: String, props: JSONObject, party: String) = ask("POST", url,
        JSONObject().put("Properties", props).put("RelyingParty", party).put("TokenType", "JWT").toString(), mapOf("x-xbl-contract-version" to "1"))

    private fun home(c: Context): Home {
        home?.takeIf { SystemClock.elapsedRealtime() < it.until }?.let { return it }
        val user = xbl("https://user.auth.xboxlive.com/user/authenticate",
            JSONObject().put("AuthMethod", "RPS").put("RpsTicket", "d=" + key(c)).put("SiteName", "user.auth.xboxlive.com"), "http://auth.xboxlive.com").ok("user").json().optString("Token")
        val r = xbl("https://xsts.auth.xboxlive.com/xsts/authorize", JSONObject().put("SandboxId", "RETAIL").put("UserTokens", JSONArray().put(user)), "http://gssv.xboxlive.com/")
        if (r.code == 401) throw Problem(refused(r.json().optLong("XErr")), "xsts: 401 ${r.json().optLong("XErr")}")
        val token = r.ok("xsts").json().optString("Token")
        val j = ask("POST", "https://xhome.gssv-play-prod.xboxlive.com/v2/login/user", JSONObject().put("token", token).put("offeringId", "xhome").toString(), mapOf("x-gssv-client" to "XboxComBrowser"))
            .ok("home").json()
        val bases = regions(j)
        if (bases.isEmpty()) throw Problem("Xbox didn’t answer properly. Try again.", "home: no regions")
        return Home(j.optString("gsToken"), bases, SystemClock.elapsedRealtime() + (j.optLong("durationInSeconds", 3600) - 300).coerceAtLeast(60) * 1000).also { home = it }
    }

    /** Their servers, the usual one first. */
    internal fun regions(j: JSONObject): List<String> {
        val a = j.optJSONObject("offeringSettings")?.optJSONArray("regions") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.sortedByDescending { it.optBoolean("isDefault") }
            .map { it.optString("baseUri").trimEnd('/') }.filter { it.startsWith("https://") }
    }

    internal fun refused(why: Long) = when (why) {
        2148916233L -> "That Microsoft account has no Xbox profile. Sign in with the one you use on your Xbox."
        2148916238L -> "That’s a child’s account. A parent has to allow it in Xbox family settings first."
        else -> "Xbox wouldn’t let that account in."
    }

    /** A game being sent here. */
    class Session internal constructor(internal val base: String, internal val path: String)

    private fun gs(c: Context, method: String, url: String, body: String? = null) = home(c).let { h ->
        ask(method, url, body, mapOf("Authorization" to "Bearer ${h.key}", "X-Gssv-Client" to "XboxComBrowser", "X-MS-Device-Info" to about(picture(c))))
    }

    /** What this is. The system named here is how you ask for the size of the picture: 1080 for "windows", 720 for "android". */
    private fun about(p: Picture): String = JSONObject()
        .put("appInfo", JSONObject().put("env", JSONObject().put("clientAppId", "www.xbox.com").put("clientAppType", "browser").put("clientAppVersion", "21.1.98")
            .put("clientSdkVersion", "8.5.3").put("httpEnvironment", "prod").put("sdkInstallId", "")))
        .put("dev", JSONObject().put("hw", JSONObject().put("make", Build.MANUFACTURER).put("model", Build.MODEL).put("sdktype", "web"))
            .put("os", JSONObject().put("name", p.name).put("ver", Build.VERSION.RELEASE).put("platform", "desktop"))
            .put("displayInfo", JSONObject().put("dimensions", JSONObject().put("widthInPixels", p.wide).put("heightInPixels", p.high)).put("pixelDensity", JSONObject().put("dpiX", 1).put("dpiY", 1)))).toString()
    /** How the picture is asked for: the system named, the most it may use in kbps, its size, and two ways of saying so. Kept for this TV. */
    data class Picture(val name: String = "windows", val kbps: Int = 10_000, val wide: Int = 1920, val high: Int = 1080, val custom: Boolean = true, val limit: Boolean = false) {
        override fun toString() = "$name $kbps ${wide}x$high ${if (custom) 1 else 0} ${if (limit) 1 else 0}"
    }
    internal fun picture(words: String?): Picture {
        val d = Picture(); val a = words.orEmpty().trim().split(' ')
        val size = a.getOrNull(2)?.split('x')?.mapNotNull { it.toIntOrNull()?.coerceIn(320, 3840) }?.takeIf { it.size == 2 } ?: listOf(d.wide, d.high)
        return Picture(a[0].filter { it.isLetter() }.ifEmpty { d.name }, a.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 40_000) ?: d.kbps, size[0], size[1],
            a.getOrNull(3)?.let { it == "1" } ?: d.custom, a.getOrNull(4)?.let { it == "1" } ?: d.limit)
    }
    fun picture(c: Context) = picture(Prefs.string(c, PICTURE))
    const val PICTURE = "xbox_picture"

    /** Asks your Xbox to start sending. It wakes if it's asleep, which can take most of a minute: see [state]. */
    fun start(c: Context): Session {
        var found: Pair<String, String>? = null
        for (base in home(c).bases) {
            val r = gs(c, "GET", "$base/v6/servers/home?mr=50"); if (!r.ok) continue
            val id = pick(r.json(), Prefs.string(c, "xbox_id")) ?: continue
            found = base to id; break
        }
        val (base, id) = found ?: throw Problem("There’s no Xbox set up for this on that account. On the Xbox, open Settings, Devices & connections, Remote features and turn them on.", "no console")
        val r = gs(c, "POST", "$base/v5/sessions/home/play", JSONObject().put("clientSessionId", "").put("titleId", "").put("systemUpdateGroup", "").put("serverId", id)
            .put("fallbackRegionNames", JSONArray()).put("settings", JSONObject().put("nanoVersion", "V3;WebrtcTransport.dll").put("enableOptionalDataCollection", false)
                .put("enableTextToSpeech", false).put("highContrast", 0).put("locale", java.util.Locale.getDefault().toLanguageTag()).put("useIceConnection", false)
                .put("timezoneOffsetMinutes", java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000).put("sdkType", "web").put("osName", picture(c).name)).toString()).ok("play")
        val path = r.json().optString("sessionPath").trim('/')
        if (!path.startsWith("v5/sessions/home/")) throw Problem("Xbox didn’t answer properly. Try again.", "play: no session")
        return Session(base, path)
    }

    /** The one found on this network, or else the first. */
    internal fun pick(j: JSONObject, near: String?): String? {
        val a = j.optJSONArray("results") ?: return null
        val all = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("serverId")?.ifBlank { null } }
        return all.firstOrNull { it.equals(near, true) } ?: all.firstOrNull()
    }

    /** Waits for the Xbox to be ready. [still] says whether anyone's still waiting. */
    fun ready(c: Context, s: Session, still: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + 100_000; var vouched = false; var last = ""
        while (still()) {
            val r = gs(c, "GET", "${s.base}/${s.path}/state"); val j = r.json()
            if (r.code == 404) throw Problem("Your Xbox stopped answering. Press OK to try again.", "state: 404 after $last")
            last = j.optString("state", last)
            when (last) {
                "Provisioned" -> return true
                "ReadyToConnect" -> if (!vouched) { vouched = true; vouch(c, s) }
                "Failed" -> j.optJSONObject("errorDetails").let { e -> throw Problem(failed("${e?.optString("code")} ${e?.optString("message")}"), "failed: ${clean("${e?.optString("code")} ${e?.optString("message")}")}") }
            }
            if (SystemClock.elapsedRealtime() > end) throw Problem(NO_ANSWER, "still $last after 100 s")
            Thread.sleep(1000)
        }
        return false
    }

    /** Tells the Xbox it's really you, with a key that's only for this. */
    private fun vouch(c: Context, s: Session) {
        key(c)
        val r = form("https://login.live.com/oauth20_token.srf", "client_id" to APP, "scope" to "service::http://Passport.NET/purpose::PURPOSE_XBOX_CLOUD_CONSOLE_TRANSFER_TOKEN",
            "grant_type" to "refresh_token", "refresh_token" to (vault.kept(c, PASS) ?: throw SignedOut())).ok("transfer")
        gs(c, "POST", "${s.base}/${s.path}/connect", JSONObject().put("userToken", r.json().optString("access_token")).toString()).ok("connect")
    }

    private const val NO_ANSWER = "Your Xbox didn’t answer. On the Xbox, open Settings, General, Power options and choose Sleep, and turn on Remote features under Devices & connections."
    internal fun failed(why: String) = when {
        why.contains("WaitingForServerToRegister", true) || why.contains("WNS", true) -> NO_ANSWER
        why.contains("NeverRegistered", true) || why.contains("ProvisioningTimedOut", true) ->
            "Your Xbox is on, but it isn’t letting other screens play. On the Xbox, sign in, open Settings, Devices & connections, Remote features and turn them on."
        why.contains("InUse", true) || why.contains("Conflict", true) -> "Your Xbox is already playing on another screen. Stop it there first."
        else -> "Your Xbox couldn’t start. Press OK to try again."
    }

    /** Swaps call details: what this TV's player offers, for what the Xbox answers. */
    fun swap(c: Context, s: Session, offer: String): String {
        fun range(a: Int, b: Int) = JSONObject().put("minVersion", a).put("maxVersion", b)
        val r = trade(c, s, "sdp", JSONObject().put("messageType", "offer").put("sdp", offer).put("configuration", JSONObject()
            .put("chatConfiguration", JSONObject().put("bytesPerSample", 2).put("expectedClipDurationMs", 20).put("format", JSONObject().put("codec", "opus").put("container", "webm")).put("numChannels", 1).put("sampleFrequencyHz", 24000))
            .put("chat", range(1, 1)).put("control", range(1, 3)).put("input", range(1, 8)).put("message", range(1, 1))))
        return JSONObject(r).optString("sdp").ifBlank { throw Problem("Your Xbox’s answer didn’t make sense. Press OK to try again.", "sdp: ${clean(r)}") }
    }

    /** Swaps the ways each can be reached. */
    fun paths(c: Context, s: Session, ours: String): String = trade(c, s, "ice", JSONObject().put("messageType", "iceCandidate").put("candidate", JSONArray(ours)))

    private fun trade(c: Context, s: Session, what: String, body: JSONObject): String {
        gs(c, "POST", "${s.base}/${s.path}/$what", body.toString()).ok("$what sent")
        for (go in 0 until 40) {
            val r = gs(c, "GET", "${s.base}/${s.path}/$what").ok(what)
            r.json().optString("exchangeResponse").takeIf { it.isNotBlank() }?.let { return it }
            Thread.sleep(500)
        }
        throw Problem(NO_ANSWER, "$what: no answer")
    }

    fun beat(c: Context, s: Session) { gs(c, "POST", "${s.base}/${s.path}/keepalive", "{}") }
    fun stop(c: Context, s: Session) { gs(c, "DELETE", "${s.base}/${s.path}") }
}
