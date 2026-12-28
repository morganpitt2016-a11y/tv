package com.morgan.minimallauncher

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Setting up one live call: passes notes between the TV's video player and Ring until they can talk directly.
 * Follows ring-client-api's webrtc-connection (MIT licence). Callbacks come on the main thread.
 */
class RingCall(private val ticket: String, private val camera: Long, private val offer: String, private val events: Events) {
    interface Events {
        fun onAnswer(sdp: String)
        fun onIce(candidate: String, line: Int)
        /** It's over; [why] is Ring's reason, if it gave one. */
        fun onEnd(why: String?)
    }

    private val main = Handler(Looper.getMainLooper())
    private val dialog = UUID.randomUUID().toString()
    private var session: String? = null
    private var ended = false
    private var offered = false
    private val waiting = ArrayList<JSONObject>()
    private val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build()
    private var ws: WebSocket? = null

    fun start() {
        val url = "https://api.prod.signalling.ring.devices.a2z.com/ws?api_version=4.0&auth_type=ring_solutions&client_id=ring_site-${UUID.randomUUID()}&token=" + java.net.URLEncoder.encode(ticket, "UTF-8")
        ws = client.newWebSocket(Request.Builder().url(url).header("User-Agent", "android:com.ringapp").build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { main.post {
                if (ended) return@post
                send("live_view", JSONObject().put("stream_options", JSONObject().put("audio_enabled", true).put("video_enabled", true)).put("sdp", offer))
                offered = true
                waiting.forEach { send("ice", it) }; waiting.clear()
                main.postDelayed(ping, 5_000)
            } }
            override fun onMessage(webSocket: WebSocket, text: String) { main.post { if (!ended) try { got(JSONObject(text)) } catch (_: Exception) {} } }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); main.post { over(null) } }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { main.post { over("connection ${response?.code ?: t.javaClass.simpleName}") } }
        })
    }

    /** One of the TV's own addresses, for Ring to try. */
    fun ice(candidate: String, line: Int) {
        val b = JSONObject().put("ice", candidate).put("mlineindex", line)
        if (offered) send("ice", b) else waiting += b
    }

    private fun got(m: JSONObject) {
        val b = m.optJSONObject("body") ?: return
        if (b.optLong("doorbot_id") != camera) return
        val method = m.optString("method")
        if (session == null && method in listOf("session_created", "session_started")) session = b.optString("session_id").ifBlank { null }
        b.optString("session_id").let { if (it.isNotBlank() && it != session) return }
        when (method) {
            "sdp" -> {
                events.onAnswer(b.optString("sdp"))
                inSession("activate_session")               // without this it stops after about a minute
                inSession("stream_options", JSONObject().put("audio_enabled", true).put("video_enabled", true))
            }
            "ice" -> events.onIce(b.optString("ice"), b.optInt("mlineindex"))
            "ping" -> inSession("pong")
            "close" -> over(b.optJSONObject("reason")?.let { "${it.optInt("code")} ${it.optString("text")}" })
        }
    }

    private val ping = object : Runnable { override fun run() { if (ended) return; inSession("ping"); main.postDelayed(this, 5_000) } }
    private fun inSession(method: String, body: JSONObject = JSONObject()) { val s = session ?: return; send(method, body.put("session_id", s)) }
    private fun send(method: String, body: JSONObject) { ws?.send(JSONObject().put("method", method).put("dialog_id", dialog).put("body", body.put("doorbot_id", camera)).toString()) }

    private fun over(why: String?) { if (ended) return; shut(); events.onEnd(why) }
    private fun shut() {
        ended = true; main.removeCallbacks(ping)
        ws?.close(1000, null); ws = null
        client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll()
    }

    /** You've finished looking. Main thread. */
    fun stop() {
        if (ended) return
        inSession("close", JSONObject().put("reason", JSONObject().put("code", 0).put("text", "")))
        shut()
    }
}
