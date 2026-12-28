package com.morgan.minimallauncher

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * The LG TV this box is plugged into, over the home network: LG lets an app that the TV's owner has accepted (once, on
 * the TV itself) change the input. It asks for what that takes and nothing else. Everything here blocks, so call it off the main thread.
 */
object LgTv {
    /** One of the TV's sockets, as the TV describes it. */
    class Input(val id: String, val label: String, val port: Int, val connected: Boolean, val app: String = "")

    enum class Said {
        DONE,
        /** There's no LG to ask on this network (or this box isn't plugged into one). */
        NOT_HERE,
        /** Nobody accepted on the TV, or they said no. */
        REFUSED,
        FAILED
    }

    private const val KEY = "lg_key"
    private const val IP = "lg_ip"
    private const val CERT = "lg_cert"
    private const val ALLOWED = "lg_allowed"
    /** What the owner is asked to allow. To an LG, changing input is opening that input's own app, so it wants LAUNCH too. */
    private val WANTS = listOf("LAUNCH", "CONTROL_INPUT_TV", "READ_INPUT_DEVICE_LIST")
    private const val SEARCH = "urn:lge-com:service:webos-second-screen:1"

    /** False only when the screen says it's some other make: another room's LG mustn't be switched from here. */
    fun maybeOurs(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val maker = try {
            (c.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)?.deviceProductInfo?.manufacturerPnpId
        } catch (_: Exception) { null }
        return maker.isNullOrBlank() || maker == "GSM"          // GSM is LG's maker code
    }

    /**
     * Puts the TV on whichever input [pick] chooses. The first time, the TV asks its owner whether that's all right:
     * [asking] runs as the question comes up.
     */
    fun switchTo(c: Context, asking: () -> Unit, pick: (List<Input>) -> Input?): Said {
        if (!maybeOurs(c)) return Said.NOT_HERE
        val saved = Prefs.string(c, IP)
        var link = saved?.let { open(c, it) }
        if (link == null) {
            val ip = find(2_500) ?: return Said.NOT_HERE
            link = open(c, ip) ?: return Said.FAILED
            Prefs.setString(c, IP, ip)
        }
        return try {
            if (!link.register(asking)) return Said.REFUSED
            val inputs = link.ask("ssap://tv/getExternalInputList")?.optJSONArray("devices") ?: return Said.FAILED
            val to = pick(read(inputs)) ?: return Said.FAILED
            val went = link.ask("ssap://tv/switchInput", JSONObject().put("inputId", to.id)) != null ||
                to.app.isNotBlank() && link.ask("ssap://system.launcher/launch", JSONObject().put("id", to.app)) != null
            if (went) Said.DONE else Said.FAILED
        } finally { link.shut() }
    }

    private fun read(a: JSONArray) = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
        Input(it.optString("id"), it.optString("label") + " " + it.optString("icon").substringAfterLast('/'), it.optInt("port"), it.optBoolean("connected"), it.optString("appId"))
    }

    private fun find(ms: Long): String? = try {
        DatagramSocket().use { s ->
            s.soTimeout = 500
            val ask = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: $SEARCH\r\n\r\n".toByteArray()
            val end = SystemClock.uptimeMillis() + ms
            var ip: String? = null
            while (ip == null && SystemClock.uptimeMillis() < end) {
                s.send(DatagramPacket(ask, ask.size, InetAddress.getByName("239.255.255.250"), 1900))
                val p = DatagramPacket(ByteArray(2048), 2048)
                try { s.receive(p); if (isLg(String(p.data, 0, p.length))) ip = p.address.hostAddress } catch (_: SocketTimeoutException) {}
            }
            ip
        }
    } catch (_: Exception) { null }

    internal fun isLg(answer: String) = answer.startsWith("HTTP/1.1 200") && answer.contains(SEARCH, true)

    private fun open(c: Context, ip: String): Link? = Link(c, ip).takeIf { it.connect() }

    /** One conversation with the TV: a question, then its answer. */
    private class Link(private val app: Context, private val ip: String) : WebSocketListener() {
        private val inbox = LinkedBlockingQueue<String>()
        private val certs = OneCert(Prefs.string(app, CERT))
        private val client = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS)
            .sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(certs), null) }.socketFactory, certs)
            .hostnameVerifier { _, _ -> true }                // it's reached by its address, and [OneCert] knows it
            .build()
        private var ws: WebSocket? = null
        private var n = 0

        override fun onOpen(webSocket: WebSocket, response: Response) { inbox.put(OPEN) }
        override fun onMessage(webSocket: WebSocket, text: String) { inbox.put(text) }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); inbox.put(OVER) }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { inbox.put(OVER) }

        fun connect(): Boolean {
            ws = client.newWebSocket(Request.Builder().url("wss://$ip:3001/").build(), this)
            val open = inbox.poll(5, TimeUnit.SECONDS) == OPEN
            if (!open) shut()
            // Not the TV that was accepted (or its software was updated): start again, and let whoever is there be asked.
            if (certs.wrong) { Prefs.setString(app, KEY, null); Prefs.setString(app, CERT, null) }
            return open
        }

        fun register(asking: () -> Unit): Boolean {
            val hello = JSONObject().put("forcePairing", false).put("pairingType", "PROMPT")
                .put("manifest", JSONObject().put("manifestVersion", 1).put("appVersion", "1.0").put("permissions", JSONArray(WANTS))
                    // Without a name the TV has nothing to put in its question, and never shows it.
                    .put("appId", app.packageName).put("vendorId", "com.morgan")
                    .put("localizedAppNames", JSONObject().put("", "TV Launcher")).put("localizedVendorNames", JSONObject().put("", "Home")))
            // Accepted for less than it needs now: ask again.
            if (Prefs.string(app, ALLOWED) == WANTS.toString()) Prefs.string(app, KEY)?.let { hello.put("client-key", it) }
            ws?.send(JSONObject().put("type", "register").put("id", "register").put("payload", hello).toString())
            val end = SystemClock.uptimeMillis() + 60_000
            while (true) {
                val m = next(end) ?: run { why = "register: no answer"; return false }
                val p = m.optJSONObject("payload")
                when (m.optString("type")) {
                    "registered" -> {
                        p?.optString("client-key")?.takeIf { it.isNotBlank() }?.let { Prefs.setString(app, KEY, it); Prefs.setString(app, ALLOWED, WANTS.toString()) }
                        certs.seen?.let { Prefs.setString(app, CERT, it) }
                        return true
                    }
                    "error" -> { Prefs.setString(app, KEY, null); why = "register: ${m.optString("error")}"; return false }
                    else -> if (p?.optString("pairingType") == "PROMPT") asking()
                }
            }
        }

        /** The TV's answer, or null if it said no or nothing. */
        fun ask(uri: String, payload: JSONObject = JSONObject()): JSONObject? {
            val id = "q${++n}"
            ws?.send(JSONObject().put("type", "request").put("id", id).put("uri", uri).put("payload", payload).toString())
            val end = SystemClock.uptimeMillis() + 5_000
            while (true) {
                val m = next(end) ?: return null
                if (m.optString("id") != id) continue
                val p = m.optJSONObject("payload") ?: JSONObject()
                if (m.optString("type") == "error" || !p.optBoolean("returnValue", true)) {
                    why = listOfNotNull(why, "$uri: ${m.optString("error")} ${p.optString("errorText")}").joinToString("; ")
                    return null
                }
                return p
            }
        }

        private fun next(end: Long): JSONObject? {
            val t = inbox.poll((end - SystemClock.uptimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS) ?: return null
            if (t == OVER) return null
            return try { JSONObject(t) } catch (_: Exception) { JSONObject() }
        }

        fun shut() {
            ws?.close(1000, null); ws = null
            client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll()
        }
    }

    /** What the TV said the last time it wouldn't do something (for the diagnostics). */
    @Volatile var why: String? = null

    private const val OPEN = "open"
    private const val OVER = "over"

    /** The TV signs its own certificate, so there's nobody to vouch for it: the one it had when it was accepted is the only one taken after that. */
    @SuppressLint("CustomX509TrustManager")
    private class OneCert(private val known: String?) : X509TrustManager {
        @Volatile var seen: String? = null
        @Volatile var wrong = false
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val print = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(chain[0].encoded), Base64.NO_WRAP)
            wrong = known != null && known != print
            if (wrong) throw CertificateException("Not the TV that was accepted")
            seen = print
        }
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }
}
