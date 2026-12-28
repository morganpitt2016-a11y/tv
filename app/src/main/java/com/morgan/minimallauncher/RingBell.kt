package com.morgan.minimallauncher

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.morgan.minimallauncher.GlassUi.dp
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Hears the doorbell. Ring only announces a press by sending an alert, the way it does to its phone app, so this TV
 * registers for alerts and keeps one quiet line open to the server that delivers them (nothing is sent or fetched while
 * it waits). When someone presses the bell a glass card slides in over whatever is on: OK shows them live, Back puts it
 * away. How the line works follows push-receiver by Matthieu Lemoine and contributors (MIT licence).
 */
object RingBell {
    // Which app the alerts are for: Ring's own public app details, the same in every copy of their app. Not secrets.
    private const val PROJECT = "ring-17770"
    private const val APP = "1:876313859327:android:e10ec6ddb3c81f39"
    private const val WEB_KEY = "AIzaSyCv-hdFBmmdBBJadNy-TFwB-xN_H5m3Bk8"
    private const val SENDER = "BDOU99-h67HcA6JeFXHbSNMu7e2yNNu3RzoMj8TM4W88jITfq7ZmPvIM1Iv-4_l2LxQcYwhqby2xGpWwzjfAnG4"
    private const val CHROME = "94.0.4606.51"
    private const val BEAT_MS = 5 * 60_000

    @Volatile var state = "not started"; private set
    @Volatile private var thread: Thread? = null
    @Volatile private var socket: SSLSocket? = null
    private val main = Handler(Looper.getMainLooper())

    /** Start listening, if you're signed in and want the pop-ups. Safe to call again. */
    @Synchronized fun start(c: Context) {
        val app = c.applicationContext
        if (thread?.isAlive == true || !Ring.signedIn(app) || !Ring.bellOn(app)) return
        thread = Thread({ loop(app) }, "ring-bell").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    @Synchronized fun stop() { drop(); state = "stopped"; main.post { hide() } }

    /** Lets go of the line. Closed off to the side: closing says goodbye over the network, which Android refuses on the main thread. */
    private fun drop() {
        val t = thread; val s = socket; thread = null; socket = null
        t?.interrupt()
        if (s != null) Thread { try { s.close() } catch (_: Exception) {} }.apply { isDaemon = true; start() }
    }

    /** The TV has just come on. The line may have died while it slept, which could take five minutes to notice: start a fresh one. */
    @Synchronized fun woke(c: Context) {
        if (thread == null || (state == ON && android.os.SystemClock.elapsedRealtime() - heardAt < BEAT_MS + 30_000L)) return
        drop(); start(c)
    }
    /** When anything last came down the line (counting time asleep). */
    @Volatile private var heardAt = 0L

    private fun loop(app: Context) {
        val me = Thread.currentThread(); var fails = 0
        while (thread === me && Ring.signedIn(app)) {
            val began = System.currentTimeMillis(); var refused = false
            try { listen(app) { fails = 0 } }
            catch (e: InterruptedException) { return }
            catch (e: Ring.SignedOut) { state = "signed out"; return }
            catch (e: Throwable) {
                if (thread !== me) return
                val s = "${e.javaClass.simpleName} ${e.message.orEmpty().take(200)}"
                if (s != state) Diag.send(app, "ring", "bell: $s after ${(System.currentTimeMillis() - began) / 1000} s")
                state = s
                if (e is Ring.Refused) { refused = e.vpn; fails = 7 }                  // straight to the longest wait: asking again soon only makes it worse
            }
            // Try again soon, then less and less often (up to ten minutes), or as soon as the VPN that Ring turned away is off.
            val until = android.os.SystemClock.elapsedRealtime() + minOf(600_000L, 5_000L shl minOf(fails++, 7))
            try { do Thread.sleep(5_000) while (android.os.SystemClock.elapsedRealtime() < until && !(refused && !Xtream.vpnOn(app))) } catch (e: InterruptedException) { return }
        }
    }

    // ---------- Registering this TV for alerts (once) ----------

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    private fun un64(s: String): ByteArray = Base64.decode(s.trim('='), Base64.URL_SAFE)

    private fun post(url: String, type: String, body: ByteArray, headers: Map<String, String> = emptyMap()): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"; conn.doOutput = true; conn.connectTimeout = 15_000; conn.readTimeout = 20_000
            conn.setRequestProperty("Content-Type", type)
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.outputStream.use { it.write(body) }
            if (conn.responseCode !in 200..299) throw java.io.IOException("${URL(url).host.substringBefore('.')} ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally { conn.disconnect() }
    }

    private fun checkIn(id: Long?, token: Long?): Pair<Long, Long> {
        val m = PushCodec.Out().apply {
            if (id != null) int(2, id)
            sub(4) { int(2, 0); int(12, 3); sub(13) { int(1, 3); text(2, CHROME); int(3, 1) } }
            text(12, java.util.TimeZone.getDefault().id)
            if (token != null) fixed64(13, token)
            int(14, 3); int(20, 0); int(22, 0)
        }.bytes()
        val r = PushCodec.read(post("https://android.clients.google.com/checkin", "application/x-protobuf", m))
        return (r.firstOrNull { it.number == 7 }?.value ?: throw java.io.IOException("check-in: no id")) to (r.firstOrNull { it.number == 8 }?.value ?: throw java.io.IOException("check-in: no token"))
    }

    private fun register(app: Context): JSONObject {
        state = "registering"
        val keys = PushCodec.newKeys()
        val (id, token) = checkIn(null, null)
        val form = mapOf("app" to "org.chromium.linux", "X-subtype" to "wp:receiver.push.com#${UUID.randomUUID()}", "device" to java.lang.Long.toUnsignedString(id), "sender" to SENDER)
            .entries.joinToString("&") { "${it.key}=${java.net.URLEncoder.encode(it.value, "UTF-8")}" }
        var line = ""
        for (i in 1..5) {
            val r = String(post("https://android.clients.google.com/c2dm/register3", "application/x-www-form-urlencoded", form.toByteArray(),
                mapOf("Authorization" to "AidLogin ${java.lang.Long.toUnsignedString(id)}:${java.lang.Long.toUnsignedString(token)}")))
            if (r.startsWith("token=")) { line = r.removePrefix("token=").trim(); break }
            if (i == 5) throw java.io.IOException("register: ${r.take(40)}")
            Thread.sleep(1_500)
        }
        val beat = Base64.encodeToString("{\"heartbeats\":[],\"version\":2}".toByteArray(), Base64.NO_WRAP)
        val fid = b64(ByteArray(17).also { java.security.SecureRandom().nextBytes(it); it[0] = (0x70 or (it[0].toInt() and 0x0F)).toByte() }).take(22)
        val inst = JSONObject(String(post("https://firebaseinstallations.googleapis.com/v1/projects/$PROJECT/installations", "application/json",
            JSONObject().put("appId", APP).put("authVersion", "FIS_v2").put("fid", fid).put("sdkVersion", "w:0.6.6").toString().toByteArray(),
            mapOf("x-firebase-client" to beat, "x-goog-api-key" to WEB_KEY)))).getJSONObject("authToken").getString("token")
        val address = JSONObject(String(post("https://fcmregistrations.googleapis.com/v1/projects/$PROJECT/registrations", "application/json",
            JSONObject().put("web", JSONObject().put("auth", b64(keys.auth)).put("p256dh", b64(keys.pub)).put("endpoint", "https://fcm.googleapis.com/fcm/send/$line")).toString().toByteArray(),
            mapOf("x-goog-api-key" to WEB_KEY, "x-goog-firebase-installations-auth" to inst)))).getString("token")
        return JSONObject().put("id", id.toString()).put("token", token.toString()).put("address", address)
            .put("priv", b64(keys.priv)).put("pub", b64(keys.pub)).put("auth", b64(keys.auth)).also { Ring.keep(app, "line", it.toString()) }
    }

    // ---------- The open line ----------

    private fun listen(app: Context, connected: () -> Unit) {
        val had = Ring.kept(app, "line")?.let { try { JSONObject(it) } catch (e: Exception) { null } }
        val reg = had ?: register(app)
        val id = reg.getString("id").toLong(); val token = reg.getString("token").toLong()
        if (had != null) try { checkIn(id, token) } catch (_: java.io.IOException) {}
        val keys = PushCodec.Keys(un64(reg.getString("priv")), un64(reg.getString("pub")), un64(reg.getString("auth")))
        val seen = ArrayDeque(Ring.kept(app, "seen").orEmpty().split('\n').filter { it.isNotBlank() })
        state = "telling Ring"
        // Ring won't take this from a VPN, but it only needs telling once: after that the presses come through Google, VPN or not.
        val address = reg.getString("address")
        try { Ring.sendAlertsTo(app, address); Ring.keep(app, "told", address) }
        catch (e: Ring.Refused) { if (Ring.kept(app, "told") != address) throw e }
        state = "connecting"
        val s = SSLSocketFactory.getDefault().createSocket() as SSLSocket
        synchronized(this) { if (thread !== Thread.currentThread()) return; socket = s }
        s.use {
            s.connect(java.net.InetSocketAddress("mtalk.google.com", 5228), 15_000)
            // A socket made this way doesn't check who answered unless it's told to.
            s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            s.keepAlive = true
            s.soTimeout = 30_000
            s.startHandshake()
            val out = s.outputStream; val inp = DataInputStream(s.inputStream.buffered())
            val name = java.lang.Long.toUnsignedString(id)
            val login = PushCodec.Out().apply {
                text(1, "chrome-$CHROME"); text(2, "mcs.android.com"); text(3, name); text(4, name); text(5, java.lang.Long.toUnsignedString(token))
                text(6, "android-${java.lang.Long.toHexString(id)}"); sub(8) { text(1, "new_vc"); text(2, "1") }
                seen.forEach { text(10, it) }
                bool(12, false); sub(13) { text(1, ""); bool(2, true); int(3, BEAT_MS.toLong()) }; bool(14, true); int(16, 2); int(17, 1)
            }.withLength()
            out.write(byteArrayOf(41, 2) + login); out.flush()
            inp.readByte()                                            // their version of the format
            var got = 0; var told = -1; var quiet = 0
            fun beat(tag: Int) { val m = PushCodec.Out().apply { if (got != told) { int(2, got.toLong()); told = got } }.withLength(); out.write(byteArrayOf(tag.toByte()) + m); out.flush() }
            while (true) {
                val tag = try { inp.readByte().toInt() } catch (e: java.net.SocketTimeoutException) {
                    // Nothing for five minutes: check the line is still there; nothing back within half a minute, start again.
                    if (state != ON || quiet++ > 0) throw java.io.IOException("line went quiet")
                    beat(0); s.soTimeout = 30_000; continue
                }
                s.soTimeout = 30_000
                var size = 0; var shift = 0
                while (true) { val x = inp.readByte().toInt(); size = size or ((x and 0x7F) shl shift); if (x and 0x80 == 0) break; shift += 7; if (shift > 28) throw java.io.IOException("odd size") }
                if (size < 0 || size > 1_000_000) throw java.io.IOException("odd size")
                val body = ByteArray(size); inp.readFully(body)
                if (thread !== Thread.currentThread()) throw java.io.IOException("stopped")
                quiet = 0; got++; heardAt = android.os.SystemClock.elapsedRealtime()
                when (tag) {
                    3 -> {
                        if (PushCodec.read(body).any { it.number == 3 }) { Ring.keep(app, "line", null); throw java.io.IOException("line refused") }      // register afresh next time
                        state = ON; connected(); seen.clear(); Ring.keep(app, "seen", null)
                        Diag.send(app, "ring", "bell: listening")
                    }
                    0 -> beat(1)
                    4 -> throw java.io.IOException("line closed")
                    8 -> {
                        val f = PushCodec.read(body)
                        f.firstOrNull { it.number == 9 }?.text?.let { p -> seen.addLast(p); while (seen.size > 20) seen.removeFirst(); Ring.keep(app, "seen", seen.joinToString("\n")) }
                        try { alert(app, f, keys) } catch (e: Exception) { Diag.send(app, "ring", "bell: alert not read, ${e.javaClass.simpleName} ${e.message.orEmpty().take(60)}") }
                    }
                }
                s.soTimeout = BEAT_MS
            }
        }
    }
    private const val ON = "listening"

    private fun alert(app: Context, f: List<PushCodec.Field>, keys: PushCodec.Keys) {
        val more = f.filter { it.number == 7 }.map { PushCodec.read(it.bytes) }.associate { p -> p.first { it.number == 1 }.text to p.first { it.number == 2 }.text }
        val sender = PushCodec.param(more["crypto-key"].orEmpty(), "dh") ?: return
        val salt = PushCodec.param(more["encryption"].orEmpty(), "salt") ?: return
        val raw = f.firstOrNull { it.number == 21 }?.bytes ?: return
        val data = JSONObject(String(PushCodec.open(raw, keys, un64(sender), un64(salt)))).optJSONObject("data") ?: return
        fun part(name: String) = data.optString(name).let { try { JSONObject(it) } catch (e: Exception) { JSONObject() } }
        val kind = part("android_config").optString("category")
        val d = part("data"); val dev = d.optJSONObject("device")
        val sent = part("analytics").let { a -> a.optLong("triggered_at").takeIf { it > 0 } ?: a.optLong("sent_at") }.let { if (it in 1..99_999_999_999L) it * 1000 else it }
        val age = if (sent > 0) System.currentTimeMillis() - sent else 0L
        Diag.send(app, "ring", "bell: alert ${kind.substringAfterLast('.')}, ${age / 1000} s old")
        if (kind != "com.ring.pn.live-event.ding" || age > 90_000L) return           // motion isn't a visitor; an old press is nobody at the door now
        val id = dev?.optLong("id") ?: 0L
        val photo = part("img").optString("snapshot_uuid")
        main.post { show(app, id, dev?.optString("name").orEmpty().ifBlank { Ring.main(app)?.second ?: "Doorbell" }, photo = photo, pressed = if (sent > 0) sent else System.currentTimeMillis()) }
    }

    // ---------- The card ----------

    private var card: View? = null
    private var shownAt = 0L
    private var forCamera = 0L
    private var isTest = false
    private var lastDown = false
    private val away = Runnable { hide() }

    /** "Someone's at the door", over whatever is on. Main thread. */
    fun show(app: Context, camera: Long, name: String, test: Boolean = false, photo: String = "", pressed: Long = 0L) {
        val s = HomeRedirectService.instance ?: return
        if ((!test && Prefs.bool(app, "dnd", false)) || !s.getSystemService(android.os.PowerManager::class.java).isInteractive) return
        // Ring often sends one press twice, a few seconds apart.
        if (!test && !isTest && camera == forCamera && shownAt > 0 && android.os.SystemClock.uptimeMillis() - shownAt < 10_000) return
        hide(now = true)
        val wm = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val box = LinearLayout(s).apply { gravity = Gravity.CENTER_VERTICAL; background = GlassUi.panel(s, 24f, 0xE6); setPadding(dp(s, 10f), dp(s, 10f), dp(s, 20f), dp(s, 10f)) }
        val round = GradientDrawable().apply { cornerRadius = dp(s, 15f).toFloat(); setColor(0x1FFFFFFF) }
        val pic = ImageView(s).apply { background = round; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND; clipToOutline = true; scaleType = ImageView.ScaleType.CENTER_INSIDE; setImageResource(R.drawable.ic_lucide_bell) }
        box.addView(pic, LinearLayout.LayoutParams(dp(s, 142f), dp(s, 80f)))
        val text = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
        text.addView(GlassUi.text(s, name, 11.5f, R.font.inter_medium, 0x99FFFFFF.toInt()))
        text.addView(GlassUi.text(s, "Someone’s at the door", 16f, R.font.inter_semibold), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(s, 2f) })
        text.addView(GlassUi.text(s, "Press OK to see them", 12f, R.font.inter_medium, 0xB3FFFFFF.toInt()), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(s, 5f) })
        box.addView(text, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(s, 15f) })
        val holder = FrameLayout(s).apply { setPadding(dp(s, 30f), 0, 0, 0); addView(box) }
        val lp = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT)
            .apply { gravity = Gravity.TOP or Gravity.END; x = dp(s, 28f); y = dp(s, 24f) }
        try { wm.addView(holder, lp) } catch (e: Exception) { return }
        card = holder; shownAt = android.os.SystemClock.uptimeMillis(); forCamera = camera; isTest = test
        box.translationX = dp(s, 60f).toFloat(); box.alpha = 0f
        box.animate().translationX(0f).alpha(1f).setDuration(380).setInterpolator(Motion.focusEase).start()
        main.removeCallbacks(away); main.postDelayed(away, 25_000)
        fun put() { val id = if (camera != 0L) camera else Ring.main(app)?.first ?: return
            val b = BitmapFactory.decodeFile(Ring.picture(app, id).path, BitmapFactory.Options().apply { inSampleSize = 2 }) ?: return
            main.post { if (card === holder) { pic.scaleType = ImageView.ScaleType.CENTER_CROP; pic.setImageBitmap(b) } } }
        // Who it is: a new picture (the press has woken the doorbell already), never an old one passed off as now.
        Bg.run { try { Ring.cameras(app).firstOrNull { it.id == camera || camera == 0L }?.let { if (if (test) Ring.snapshot(app, it, wake = false) else Ring.pressPicture(app, it, photo, pressed)) put() } } catch (_: Exception) {} }
    }

    private fun hide(now: Boolean = false) {
        val v = card ?: return
        card = null; main.removeCallbacks(away)
        val wm = v.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val gone = { try { wm.removeView(v) } catch (_: Exception) {} }
        if (now) gone() else v.animate().alpha(0f).setDuration(260).withEndAction { gone() }.start()
    }

    /** While the card is up: OK shows them, Back puts it away. Every other button carries on as normal. */
    fun key(e: KeyEvent): Boolean {
        val ok = e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER
        if (!ok && e.keyCode != KeyEvent.KEYCODE_BACK) return false
        if (e.action == KeyEvent.ACTION_UP) { if (lastDown) { lastDown = false; return true }; return false }
        if (lastDown) return true
        // A press already on its way as the card slid in was meant for what's underneath.
        if (card == null || android.os.SystemClock.uptimeMillis() - shownAt < 700) return false
        lastDown = true
        val c = card!!.context
        hide()
        if (ok) try { c.startActivity(Intent(c, RingActivity::class.java).putExtra(RingActivity.EXTRA_CAMERA, forCamera).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        return true
    }
}
