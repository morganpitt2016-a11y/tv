package com.morgan.minimallauncher

import android.content.Context
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Philips WiZ lights, driven directly over the home Wi-Fi (UDP port 38899) - no cloud, no app, and fast enough to
 * follow the picture (measured on Morgan's two bulbs: 20 changes a second each, none lost).
 *
 * The bulbs only obey commands signed with the home's own WiZ key. It's given to the TV once, through [giveKey], and
 * kept sealed by the TV's hardware keystore: never shown, logged, synced or copied to another TV.
 */
object PhilipsLights {
    private const val KEY_LIGHTS = "philips_lights"      // "mac=ip,mac=ip"
    private const val KEY_SECRET = "wiz_key"             // sealed (see [seal])
    private const val KEY_SYNC = "lights_sync"
    private const val KEY_LIT = "philips_lit"            // which were on when Lights Down switched them off
    private const val KEY_MAIN = "philips_main"          // the main (ceiling) light's hardware id, told to us by My Room
    private const val PORT = 38899
    private const val GET = """{"method":"getPilot","params":{}}"""
    private const val OFF = "\"state\":false"
    private const val DARK = "\"r\":1,\"g\":1,\"b\":1,\"c\":0,\"w\":0,\"dimming\":10"
    /** The green and blue in the warm white LED's light (2700 K), next to its red. */
    private const val WARM_G = 0.66f
    private const val WARM_B = 0.32f
    /** The main light lights the whole room, so while following the picture it's dimmer and slower than the lamp. */
    private const val MAIN_LEVEL = 0.6f
    private const val MAIN_MS = 700f

    /** Someone picked a colour: whatever is following the picture leaves the lights alone until TV mode is chosen again. */
    @Volatile var handsOff = false

    /** The lights in this room and the key they obey. */
    class Room internal constructor(internal val app: Context, @Volatile internal var ips: List<String>, internal val key: ByteArray) {
        /** The main light's address, if we've been told which it is. */
        @Volatile internal var main: String? = saved(app)[Prefs.string(app, KEY_MAIN).orEmpty()]
        private var lookedAt = 0L
        override fun toString() = ips.joinToString()      // never the key

        /** A light didn't answer: the router may have given it a new address. */
        @Synchronized internal fun lookAgain() {
            val now = SystemClock.uptimeMillis()
            if (lookedAt != 0L && now - lookedAt < 60_000L) return
            lookedAt = now
            Bg.run {
                val known = saved(app); val seen = discover()
                val moved = known.mapValues { (mac, ip) -> seen[mac] ?: ip }
                if (moved != known) { save(app, moved); ips = moved.values.toList(); main = moved[Prefs.string(app, KEY_MAIN).orEmpty()] }
            }
        }
    }

    @Volatile private var cached: Room? = null

    /** The lights, once they've been found and the TV has their key; otherwise null. */
    fun room(c: Context): Room? {
        cached?.let { return it }
        val app = c.applicationContext
        val ips = saved(app).values.toList()
        if (ips.isEmpty()) return null
        return Room(app, ips, unseal(app) ?: return null).also { cached = it }
    }

    fun summary(c: Context): String {
        val n = saved(c).size
        return when { n == 0 -> "Not found yet"; room(c) == null -> "Key needed"; n == 1 -> "1 light"; else -> "$n lights" }
    }

    fun syncOn(c: Context) = Prefs.bool(c, KEY_SYNC, false) && room(c) != null
    fun setSync(c: Context, on: Boolean) = Prefs.setBool(c, KEY_SYNC, on)
    /** Night Mode has switched the lights off: nothing turns them back on until it ends. */
    fun allowed(c: Context) = !RoomLights.isDown(c)

    // ---------- My Room (the page on the Mac) ----------

    private var lastAsk = 0L

    /** What My Room signs with the lights' key, which both of us hold: nothing secret crosses the Wi-Fi. */
    internal fun request(mode: String, main: String, at: Long) = "my-room\n$mode\n$main\n$at"

    internal fun genuine(mode: String, main: String, at: Long, sig: String, key: ByteArray, now: Long, last: Long) =
        at in (now - 60_000)..(now + 60_000) && at > last &&
            java.security.MessageDigest.isEqual(signature(request(mode, main, at), key).toByteArray(), sig.toByteArray())

    /** My Room asks for the lights to follow the TV ("tv") or to be left alone ("room"), or just what they're doing ("?").
     *  The mode they're now in; null if it isn't really My Room. */
    @Synchronized fun fromMyRoom(c: Context, o: JSONObject): String? {
        val room = room(c) ?: return null
        val mode = o.optString("mode"); val main = o.optString("main"); val at = o.optLong("at")
        val asking = mode == "?"
        if (!asking && mode != LightsMode.TV && mode != LightsMode.ROOM) return null
        if (!genuine(mode, main, at, o.optString("sig"), room.key, System.currentTimeMillis(), if (asking) 0L else lastAsk)) return null
        if (asking) return LightsMode.mode(c)
        lastAsk = at
        if (main.isNotEmpty()) { Prefs.setString(c, KEY_MAIN, main); room.main = saved(c)[main] }
        LightsMode.setMode(c, mode)
        return mode
    }

    // ---------- Setting up ----------

    /** Look for lights on the Wi-Fi and remember them (blocking, about 3 seconds). How many are known now. */
    fun find(c: Context): Int {
        val all = saved(c) + discover()
        if (all.isNotEmpty()) { save(c, all); cached = null }
        return all.size
    }

    /** Take the WiZ key, but only if a light proves it's the right one. Null when it worked, otherwise what's wrong. */
    fun giveKey(c: Context, text: String): String? {
        val hex = text.trim().lowercase()
        if (!Regex("[0-9a-f]{32}").matches(hex)) return "That isn't a WiZ key"
        if (find(c) == 0) return "No Philips lights found"
        val key = bytes(hex)
        if (saved(c).values.none { proves(it, key) }) return "The lights didn't accept that key"
        Prefs.setString(c, KEY_SECRET, seal(key))
        cached = null
        return null
    }

    /** The old Magic Hue strip is gone: carry its on/off choice over and forget the rest. */
    fun retireOldLights(c: Context) {
        val p = c.getSharedPreferences("launcher_settings", Context.MODE_PRIVATE)
        val old = listOf("magichue_ip", "magichue_sync", "mh_before", "lights_wb")
        if (old.none { p.contains(it) }) return
        val e = p.edit()
        if (p.contains("magichue_sync") && !p.contains(KEY_SYNC)) e.putBoolean(KEY_SYNC, p.getBoolean("magichue_sync", false))
        old.forEach { e.remove(it) }
        e.apply()
    }

    private fun saved(c: Context): Map<String, String> =
        Prefs.string(c, KEY_LIGHTS).orEmpty().split(",").filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    private fun save(c: Context, lights: Map<String, String>) = Prefs.setString(c, KEY_LIGHTS, lights.entries.joinToString(",") { "${it.key}=${it.value}" })

    /** Every WiZ light answering on this network: hardware id to address. Asked several times, as broadcasts get lost. */
    private fun discover(): Map<String, String> {
        val found = sortedMapOf<String, String>()
        try {
            DatagramSocket().use { s ->
                s.broadcast = true; s.soTimeout = 250
                val ask = """{"method":"getSystemConfig","params":{}}""".toByteArray()
                val everyone = InetAddress.getByName("255.255.255.255")
                val end = SystemClock.uptimeMillis() + 3000
                var next = 0L
                while (SystemClock.uptimeMillis() < end) {
                    if (SystemClock.uptimeMillis() >= next) { next = SystemClock.uptimeMillis() + 500; s.send(DatagramPacket(ask, ask.size, everyone, PORT)) }
                    val (ip, text) = hear(s) ?: continue
                    val mac = try { JSONObject(text).optJSONObject("result")?.optString("mac") } catch (_: Exception) { null }
                    if (mac != null && Regex("[0-9a-fA-F]{12}").matches(mac)) found[mac] = ip
                }
            }
        } catch (_: Exception) {}
        return found
    }

    // ---------- The key, sealed by the TV's own keystore ----------

    private fun vault(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("philips-lights", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("philips-lights", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun seal(key: ByteArray): String {
        val x = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, vault()) }
        return Base64.getEncoder().encodeToString(x.iv + x.doFinal(key))
    }

    private fun unseal(c: Context): ByteArray? = try {
        Prefs.string(c, KEY_SECRET)?.let {
            val all = Base64.getDecoder().decode(it)
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, vault(), GCMParameterSpec(128, all, 0, 12)) }.doFinal(all, 12, all.size - 12)
        }
    } catch (_: Exception) { null }

    // ---------- Talking to the lights ----------

    internal fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    internal fun signature(part: String, key: ByteArray): String =
        Base64.getEncoder().encodeToString(Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(part.toByteArray()))

    /** A command as the bulbs want it: [params] is the inside of the JSON object. */
    internal fun command(params: String, key: ByteArray, seconds: Long = System.currentTimeMillis() / 1000): String {
        val p = "{$params,\"sigTs\":$seconds}"
        return "{\"method\":\"setPilot\",\"env\":\"pro\",\"params\":$p,\"hmac\":\"${signature(p, key)}\"}"
    }

    private fun hear(s: DatagramSocket): Pair<String, String>? = try {
        val p = DatagramPacket(ByteArray(2048), 2048)
        s.receive(p)
        p.address.hostAddress?.let { it to String(p.data, 0, p.length) }
    } catch (_: java.net.SocketTimeoutException) { null }

    /** Send to each light until it answers (up to three times): the raw replies of those that did. */
    private fun ask(ips: Collection<String>, message: String): Map<String, String> {
        val got = linkedMapOf<String, String>()
        try {
            DatagramSocket().use { s ->
                val b = message.toByteArray()
                repeat(3) {
                    val quiet = ips.filter { it !in got }
                    if (quiet.isEmpty()) return got
                    for (ip in quiet) s.send(DatagramPacket(b, b.size, InetAddress.getByName(ip), PORT))
                    val end = SystemClock.uptimeMillis() + 500
                    while (got.size < ips.size) {
                        val left = end - SystemClock.uptimeMillis()
                        if (left <= 0) break
                        s.soTimeout = left.toInt()
                        val (ip, text) = hear(s) ?: break
                        if (ip in ips) got[ip] = text
                    }
                }
            }
        } catch (_: Exception) {}
        return got
    }

    private fun states(ips: Collection<String>): Map<String, JSONObject> = ask(ips, GET).mapNotNull { (ip, text) ->
        try { JSONObject(text).optJSONObject("result")?.let { ip to it } } catch (_: Exception) { null }
    }.toMap()

    /** Lights sign their answers too, so a key can be checked without changing anything. */
    private fun proves(ip: String, key: ByteArray): Boolean {
        val t = ask(listOf(ip), GET)[ip] ?: return false
        val from = t.indexOf("\"result\":"); val to = t.lastIndexOf(",\"hmac\"")
        if (from < 0 || to < from) return false
        return try { JSONObject(t).optString("hmac") == signature(t.substring(from + 9, to), key) } catch (_: Exception) { false }
    }

    /** Is at least one light answering? (Blocking, up to 1.5 s.) */
    fun answering(room: Room) = ask(room.ips, GET).isNotEmpty()

    /** Lights Down: remember which are on, then switch them off. The bulbs keep their own colour. */
    fun switchOff(c: Context) {
        val room = room(c) ?: return
        val app = c.applicationContext
        Thread {
            val on = states(room.ips).filterValues { it.optBoolean("state") }.keys
            Prefs.setString(app, KEY_LIT, on.joinToString(","))
            if (on.isNotEmpty()) ask(on, command(OFF, room.key))
        }.start()
    }

    /** Lights Down over: the ones that were on come back as they were. */
    fun switchBackOn(c: Context) {
        val room = room(c) ?: return
        val on = Prefs.string(c, KEY_LIT).orEmpty().split(",").filter { it.isNotBlank() }
        Prefs.setString(c, KEY_LIT, null)
        if (on.isNotEmpty()) Thread { ask(on, command("\"state\":true", room.key)) }.start()
    }

    /** The lights have been told what to do since Lights Down: nothing to bring back when it ends. */
    fun forgetLit(c: Context) = Prefs.setString(c, KEY_LIT, null)

    // ---------- Colours ----------

    /**
     * A colour with its brightness in it (what [ColourEngine] sends) as a bulb takes it: red, green, blue, cool white,
     * warm white and brightness %. The part common to all three colours goes to the bulb's real white LEDs, so whites look
     * white: the cool one, which is the screen's own white (6500 K), and for warm colours the lamp-like one (2700 K). They
     * used to share every white equally, which made the room yellower than the picture. Below 10 %, the least the bulbs dim to, the LEDs themselves are turned down. Null: dark, so off.
     */
    internal fun bulb(r: Int, g: Int, b: Int): IntArray? {
        val m = maxOf(r, g, b)
        if (m < 3) return null
        val level = m / 255f
        val k = 255f / m * min(1f, level / 0.1f)
        val (cool, warm) = whites(r * k, g * k, b * k)
        fun led(v: Float) = v.roundToInt().coerceIn(0, 255)
        return intArrayOf(led(r * k - cool - warm), led(g * k - cool - warm * WARM_G), led(b * k - cool - warm * WARM_B), led(cool), led(warm),
            (level * 100).roundToInt().coerceIn(10, 100))
    }

    /** How the white in a colour is shared between the cool and warm LEDs: the warmer the colour, the more from the warm one. */
    private fun whites(r: Float, g: Float, b: Float): Pair<Float, Float> {
        val white = minOf(r, g, b)
        val warm = min((r - g) / (1 - WARM_G), (r - b) / (1 - WARM_B)).coerceIn(0f, white)
        return white - warm to warm
    }

    /** The other way round: what a bulb is showing, as a colour with its brightness in it. */
    internal fun shown(r: Int, g: Int, b: Int, cool: Int, warm: Int, percent: Int): IntArray =
        floatArrayOf(r + cool + warm.toFloat(), g + cool + warm * WARM_G, b + cool + warm * WARM_B)
            .map { (it * percent / 100f).roundToInt().coerceIn(0, 255) }.toIntArray()

    private fun params(c: IntArray): String {
        val v = bulb(c[0], c[1], c[2]) ?: return OFF
        return "\"r\":${v[0]},\"g\":${v[1]},\"b\":${v[2]},\"c\":${v[3]},\"w\":${v[4]},\"dimming\":${v[5]}"
    }

    /** Following a film: black is the lowest the bulbs go, never off. They fade in over most of a second when they're
     *  switched on (their own setting), so a flash out of the dark would never arrive. */
    private fun lit(c: IntArray) = params(c).let { if (it == OFF) DARK else it }

    private fun shown(o: JSONObject): IntArray {
        val dim = o.optInt("dimming", 100)
        if (!o.optBoolean("state")) return intArrayOf(0, 0, 0)
        if (o.has("r")) return shown(o.optInt("r"), o.optInt("g"), o.optInt("b"), o.optInt("c"), o.optInt("w"), dim)
        return if (o.optInt("temp", 2700) < 4000) shown(255, 170, 95, 0, 0, dim) else shown(255, 240, 225, 0, 0, dim)
    }

    /** The settings that put a light back exactly as [o] says it was. */
    private fun asItWas(o: JSONObject): String {
        val dim = "\"dimming\":${o.optInt("dimming", 100)}"
        return when {
            !o.optBoolean("state") -> OFF
            o.optInt("sceneId") > 0 -> "\"sceneId\":${o.optInt("sceneId")}," + (if (o.has("speed")) "\"speed\":${o.optInt("speed")}," else "") + dim
            o.has("temp") -> "\"temp\":${o.optInt("temp")},$dim"
            else -> listOf("r", "g", "b", "c", "w").joinToString(",") { "\"$it\":${o.optInt(it)}" } + ",$dim"
        }
    }

    /** The main light's own version of the colours: dimmer, and gliding, so cuts and flashes don't make it jump. */
    internal class Softly(private var at: FloatArray) {
        fun next(to: IntArray, ms: Long): IntArray {
            val k = 1f - kotlin.math.exp(-ms.coerceIn(0, 60) / MAIN_MS)   // after a still scene it must glide too, not jump
            val aim = dimmed(to)
            for (i in 0..2) at[i] += (aim[i] - at[i]) * k
            if (there(to)) at = FloatArray(3) { aim[it].toFloat() }
            return now()
        }
        fun now() = IntArray(3) { at[it].roundToInt() }
        fun there(to: IntArray) = dimmed(to).let { aim -> (0..2).all { kotlin.math.abs(aim[it] - at[it]) < 1.5f } }
        companion object { fun dimmed(c: IntArray) = IntArray(3) { (c[it] * MAIN_LEVEL).roundToInt() } }
    }

    /** A moment lit by 4D Mode: the [film]'s own colour, turned down to [dim], with [mix] of it covered by [light]. */
    class Hit(val film: IntArray, val light: IntArray, val mix: Float, val dim: Float) {
        /** What the main light shows, from the film colour it has glided to: it stays calm for the film, but a gunshot, a bang or a blackout has to fill the room. */
        fun over(glided: IntArray) = IntArray(3) { (glided[it] * dim * (1 - mix) + light[it] * MAIN_LEVEL * mix).roundToInt().coerceIn(0, 255) }
    }

    /** Anything colours can be sent to. */
    interface Sink {
        fun colour(r: Int, g: Int, b: Int)
        fun colour(r: Int, g: Int, b: Int, hit: Hit?) = colour(r, g, b)
    }
    private class Say(val c: IntArray, val hit: Hit?) { val film get() = hit?.film ?: c }

    /**
     * One user of the lights (a film, the wallpaper, a soundscape...). Everything happens on its own thread, in order.
     * [follows]: it follows the picture or the sound, rather than showing a colour someone picked.
     */
    class Link(private val room: Room, private val follows: Boolean = false, private val log: (String) -> Unit = {}) : Sink {
        private var soft: Softly? = null
        private val exec = Executors.newSingleThreadScheduledExecutor()
        @Volatile private var pending: Say? = null
        @Volatile private var busy = false
        /** Set the moment the lights are handed back: late colours from a picture read already under way are dropped. */
        @Volatile private var closed = false
        private var sock: DatagramSocket? = null
        private var was: Map<String, JSONObject> = emptyMap()
        private var last: Say? = null
        /** The colour the room was last given. */
        val now: IntArray? get() = last?.film?.copyOf()
        private var sentAt = 0L
        private var failed = false

        /** The colour the lights had before we started. */
        @Volatile var before: IntArray? = null
            private set

        /** You fell asleep watching: when this lets go, the lights switch off instead of going back as they were. */
        @Volatile var asleep = false

        /** False when this has already let go of the lights. */
        private fun later(job: () -> Unit): Boolean = try {
            exec.execute { try { job() } catch (e: Exception) { if (!failed) { failed = true; log("Philips lights: ${e.javaClass.simpleName}: ${e.message}") } } }
            true
        } catch (_: RejectedExecutionException) { false }

        /** Remember how the lights are now. */
        fun begin() {
            later {
                was = states(room.ips)
                if (was.size < room.ips.size) room.lookAgain()
                before = (was.values.firstOrNull { it.optBoolean("state") } ?: was.values.firstOrNull())?.let { shown(it) }
                log("Philips lights: ${was.size} of ${room.ips.size} answering (colour before: ${before?.joinToString(",")})")
            }
        }

        /** The next colour to show. Only the newest is sent if the lights fall behind - never a queue of old ones. */
        override fun colour(r: Int, g: Int, b: Int) = colour(r, g, b, null)
        override fun colour(r: Int, g: Int, b: Int, hit: Hit?) = say(Say(intArrayOf(r, g, b), hit))
        private fun say(what: Say) {
            if (closed || letGo()) return
            pending = what
            if (busy) return
            busy = true
            val taken = later {
                try {
                    while (!closed && !letGo()) {
                        val c = pending ?: break
                        pending = null
                        val wait = 50L - (SystemClock.uptimeMillis() - sentAt)      // the 20 a second they were measured at
                        if (wait > 0) Thread.sleep(wait)
                        send(c)
                    }
                } finally { busy = false }
                // A colour that arrived while we were finishing: send it too.
                pending?.let { say(it) }
                last?.let { settle(it) }
            }
            if (!taken) busy = false
        }

        /** Whatever follows the picture stops for a picked colour, and for Night Mode: it used to light the room again a moment after. */
        private fun letGo() = follows && (handsOff || !allowed(room.app))
        private fun isMain(ip: String) = follows && ip == room.main

        /** No new colour: let the main light finish gliding, then say it once more, as these messages can get lost. */
        private fun settle(c: Say) {
            if (closed || letGo()) return
            val gliding = soft?.there(c.film) == false
            exec.schedule(Runnable {
                try { if (!closed && !letGo() && last === c) { send(c); if (gliding) settle(c) } } catch (_: Exception) {}
            }, if (gliding) 50L else 250L, TimeUnit.MILLISECONDS)
        }

        private fun send(say: Say) {
            val now = SystemClock.uptimeMillis(); val gap = now - sentAt
            last = say; sentAt = now
            val c = say.c; val film = say.film
            val main = room.ips.firstOrNull { isMain(it) }?.let { ip ->
                val s = soft ?: Softly((was[ip]?.let { shown(it) } ?: Softly.dimmed(film)).let { from -> FloatArray(3) { from[it].toFloat() } }).also { soft = it }
                s.next(film, gap).let { say.hit?.over(it) ?: it }
            }
            val s = sock ?: DatagramSocket().also { sock = it }
            for (ip in room.ips) {
                val b = command((if (main != null && isMain(ip)) main else c).let { if (follows) lit(it) else params(it) }, room.key).toByteArray()
                s.send(DatagramPacket(b, b.size, InetAddress.getByName(ip), PORT))
            }
        }

        /** Settle on the colour [to], or put every light back exactly as it was; then let go. */
        fun end(to: IntArray? = null) {
            closed = true
            later {
                try {
                    if (letGo()) return@later                  // the colour someone picked stays
                    if (asleep) ask(room.ips, command(OFF, room.key))
                    else {
                        // Switched off by someone else meanwhile ("All off" in My Room, the WiZ app): leave them off.
                        val lit = last?.let { params(it.c) != OFF } == true
                        val off = if (lit) states(room.ips).filterValues { !it.optBoolean("state") }.keys else emptySet()
                        room.ips.filter { it !in off }.mapNotNull { ip -> (to?.let { params(if (isMain(ip)) Softly.dimmed(it) else it) } ?: was[ip]?.let { asItWas(it) })?.let { ip to it } }
                            .groupBy({ it.second }, { it.first }).forEach { (p, ips) -> ask(ips, command(p, room.key)) }
                    }
                } finally { close() }
            }
        }

        /** Let go without changing the lights (the next thing to use them carries on from here). */
        fun hangUp() {
            later {
                closed = true
                try {
                    if (!letGo()) last?.film?.let { c ->
                        room.ips.groupBy { ip -> params(if (isMain(ip)) soft?.now() ?: Softly.dimmed(c) else c) }
                            .forEach { (p, ips) -> ask(ips, command(p, room.key)) }
                    }
                } finally { close() }
            }
        }

        private fun close() { sock?.close(); sock = null; exec.shutdown() }
    }
}
