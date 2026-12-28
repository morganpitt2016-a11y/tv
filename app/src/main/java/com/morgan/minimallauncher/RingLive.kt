package com.morgan.minimallauncher

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

/**
 * One live call to a doorbell and the view it plays in. It isn't tied to a screen, so the picture in Control Centre can
 * become the full-screen one without hanging up and ringing again. Main thread only; [end] it when nobody's looking,
 * since it uses the doorbell's battery.
 */
internal class RingLive(c: Context, val cam: Ring.Camera, private var events: Events?) {
    interface Events {
        fun onPlaying(width: Int, height: Int)
        /** It's over. [log] is for the TV's log. */
        fun onOver(e: Exception?, log: String)
    }

    private val app = c.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val startedAt = SystemClock.uptimeMillis()
    private var call: RingCall? = null
    private var over = false
    private var size: Pair<Int, Int>? = null
    val playing get() = size != null && !over
    /** The TV's own web engine plays the call; the page is ours, and it only ever sees the video, never the sign-in. */
    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    val view = WebView(MutableContextWrapper(app)).apply {
        isFocusable = false; isFocusableInTouchMode = false
        setBackgroundColor(0); alpha = 0f
        settings.javaScriptEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        addJavascriptInterface(Page(), "tv")
        webViewClient = object : android.webkit.WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean { stop(null, "web engine gone"); return true }
        }
        loadDataWithBaseURL("https://localhost/", PAGE, "text/html", "utf-8", null)
    }

    init { main.postDelayed({ if (size == null) stop(null, "no picture after 25 s") }, 25_000) }

    /** Whoever's looking now. They hear straight away if it's already playing. */
    fun watchedBy(e: Events?) { events = e; size?.let { (w, h) -> if (!over) e?.onPlaying(w, h) } }
    fun sound(on: Boolean) { if (!over) view.evaluateJavascript("sound($on)", null) }
    /** Fills its space (a small tile), or shows everything (full screen). */
    fun fill(on: Boolean) { if (!over) view.evaluateJavascript("fit('${if (on) "cover" else "contain"}')", null) }

    fun end() {
        if (over) return
        over = true; events = null
        call?.stop(); call = null
        (view.parent as? ViewGroup)?.removeView(view)
        view.loadUrl("about:blank"); view.destroy()
        if (handed === this) handed = null
    }

    private fun stop(e: Exception?, log: String) { if (over) return; val to = events; end(); to?.onOver(e, log) }

    /** What the page can tell us. Called off the main thread. */
    private inner class Page {
        private val early = ArrayList<Pair<String, Int>>()
        private fun ui(block: () -> Unit) = main.post { if (!over) block() }
        @JavascriptInterface fun offer(sdp: String) = Bg.run {
            val ticket = try { Ring.ticket(app) } catch (e: Exception) { ui { stop(e, "ticket: ${e.message}") }; return@run }
            ui {
                call = RingCall(ticket, cam.id, sdp, object : RingCall.Events {
                    override fun onAnswer(sdp: String) { if (!over) view.evaluateJavascript("answer(${JSONObject.quote(sdp)})", null) }
                    override fun onIce(candidate: String, line: Int) { if (!over) view.evaluateJavascript("ice(${JSONObject.quote(candidate)},$line)", null) }
                    override fun onEnd(why: String?) = stop(null, "ended: $why")
                }).also { it.start() }
                early.forEach { (c, l) -> call?.ice(c, l) }; early.clear()
            }
        }
        @JavascriptInterface fun ice(candidate: String, line: Int) { ui { call?.ice(candidate, line) ?: early.add(candidate to line) } }
        @JavascriptInterface fun playing(w: Int, h: Int) { ui {
            if (size != null) return@ui
            size = w to h
            Diag.send(app, "ring", "live: first picture after ${SystemClock.uptimeMillis() - startedAt} ms, ${w}x$h")
            events?.onPlaying(w, h)
        } }
        @JavascriptInterface fun picture(jpg: String) = Bg.run { Ring.savePicture(app, cam.id, Base64.decode(jpg.substringAfter(','), Base64.DEFAULT)) }
        @JavascriptInterface fun lost(state: String) { ui { stop(null, "page: $state") } }
    }

    companion object {
        /** On its way from the tile to the full screen. */
        private var handed: RingLive? = null

        /** Lets go of [live] for the full screen to pick up; if it doesn't, the call ends. */
        fun hand(live: RingLive) {
            handed = live; live.events = null
            (live.view.parent as? ViewGroup)?.removeView(live.view)
            live.main.postDelayed({ if (handed === live) live.end() }, 4_000)
        }
        fun take(camera: Long): RingLive? { val h = handed ?: return null; handed = null; return if (!h.over && h.cam.id == camera) h else { h.end(); null } }

        /** The whole page: one video, and a call that only receives. */
        private val PAGE = """<!doctype html><html><body style="margin:0;background:#000;overflow:hidden">
<video id="v" autoplay playsinline muted style="width:100vw;height:100vh;object-fit:contain"></video><script>
const v=document.getElementById('v'),ms=new MediaStream(),late=[];let said=false;
const pc=new RTCPeerConnection({iceServers:['stun:stun.kinesisvideo.us-east-1.amazonaws.com:443','stun:stun.kinesisvideo.us-east-2.amazonaws.com:443','stun:stun.kinesisvideo.us-west-2.amazonaws.com:443','stun:stun.l.google.com:19302'].map(u=>({urls:u}))});
pc.addTransceiver('audio',{direction:'recvonly'});pc.addTransceiver('video',{direction:'recvonly'});
pc.ontrack=e=>{ms.addTrack(e.track);if(v.srcObject!==ms)v.srcObject=ms;v.play().catch(()=>{})};
pc.onicecandidate=e=>{if(e.candidate&&e.candidate.candidate)tv.ice(e.candidate.candidate,e.candidate.sdpMLineIndex||0)};
pc.onconnectionstatechange=()=>{if(pc.connectionState==='failed')tv.lost('failed')};
function shot(){if(!v.videoWidth)return;const c=document.createElement('canvas');c.width=Math.min(1280,v.videoWidth);c.height=Math.round(c.width*v.videoHeight/v.videoWidth);c.getContext('2d').drawImage(v,0,0,c.width,c.height);tv.picture(c.toDataURL('image/jpeg',.85))}
v.addEventListener('timeupdate',()=>{if(!said&&v.videoWidth){said=true;tv.playing(v.videoWidth,v.videoHeight);setTimeout(shot,1500);setInterval(shot,20000)}});
function fit(x){v.style.objectFit=x}
function sound(on){v.muted=!on;v.play().catch(()=>{})}
function ice(c,i){const x={candidate:c,sdpMLineIndex:i};if(pc.remoteDescription)pc.addIceCandidate(x).catch(()=>{});else late.push(x)}
function answer(s){pc.setRemoteDescription({type:'answer',sdp:s}).then(()=>late.splice(0).forEach(x=>pc.addIceCandidate(x).catch(()=>{}))).catch(e=>tv.lost('answer '+e.name))}
pc.createOffer().then(o=>pc.setLocalDescription(o).then(()=>tv.offer(o.sdp))).catch(e=>tv.lost('offer '+e.name));
</script></body></html>"""
    }
}
