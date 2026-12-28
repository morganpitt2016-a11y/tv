package com.morgan.minimallauncher

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.morgan.minimallauncher.GlassUi.dp
import org.json.JSONObject

/**
 * The doorbell, live and full screen. The first time, it signs you in to Ring. OK opens the options (sound, pop-ups,
 * another camera, sign out); Back goes back to what you were doing.
 */
class RingActivity : AppCompatActivity() {
    companion object { const val EXTRA_CAMERA = "camera" }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var still: ImageView
    private lateinit var shade: View
    private lateinit var name: TextView
    private lateinit var status: TextView
    private lateinit var bar: LinearLayout
    private var web: WebView? = null
    private var call: RingCall? = null
    private var camera: Ring.Camera? = null
    private var all: List<Ring.Camera> = emptyList()
    private var playing = false
    private var go = 0                        // which attempt this is, so a late answer to an old one is ignored
    private var startedAt = 0L
    private var focus: AudioFocusRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(c).apply { setBackgroundColor(0xFF000000.toInt()); isFocusable = true; isFocusableInTouchMode = true }
        still = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER; alpha = 0.45f }
        shade = View(c).apply { background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), 0x33000000, 0)) }
        name = GlassUi.text(c, Ring.main(c)?.second ?: "Doorbell", 22f, R.font.inter_semibold)
        status = GlassUi.text(c, "", 13f, R.font.inter_medium, 0xB3FFFFFF.toInt())
        bar = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; addView(name); addView(status, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 4f) }) }
        root.addView(still, FrameLayout.LayoutParams(-1, -1))
        root.addView(shade, FrameLayout.LayoutParams(-1, dp(c, 150f), Gravity.BOTTOM))
        root.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(c, 48f), 0, dp(c, 48f), dp(c, 34f)) })
        setContentView(root)
        root.requestFocus()
        if (Ring.signedIn(this)) find() else askPhone()
    }

    // ---------- Signing in ----------

    /** Sign in on your phone: a QR code opens a page there, and what you type comes back locked (see [PhoneNote]). */
    private var note: PhoneNote? = null

    private fun askPhone(problem: String? = null) {
        note?.stop()
        say("")
        var next = false
        var shown: android.app.Dialog? = null
        lateinit var mine: PhoneNote
        fun ui(block: () -> Unit) = runOnUiThread { if (!isDestroyed && !isFinishing && note === mine) block() }
        fun typing(s: String) = ui { next = true; shown?.dismiss(); say(s) }
        mine = PhoneNote(answer = { m ->
            val code = m.optString("code").takeIf { it.isNotBlank() }
            typing("Signing in…")
            val email = m.optString("email").trim(); val password = m.optString("password")
            val result = if (!email.contains('@') || password.isEmpty()) Ring.Problem("That doesn’t look like an email address and password.")
                else try { Ring.signIn(applicationContext, email, password, code); null } catch (e: Exception) { e }
            Diag.send(applicationContext, "ring", "phone sign-in: " + when (result) { null -> "done"; is Ring.NeedsCode -> "code asked for"; is Ring.Problem -> result.message; else -> result.javaClass.simpleName })
            when (result) {
                null -> { ui { note = null; RingBell.start(applicationContext); find() }; JSONObject().put("done", true) }
                is Ring.NeedsCode -> { typing("Now type Ring’s code on your phone."); JSONObject().put("code", result.how) }
                is Ring.Problem -> {
                    typing("${result.message} Try again on your phone.")
                    if (code != null && result.message!!.startsWith("That code")) JSONObject().put("code", result.message) else JSONObject().put("problem", result.message)
                }
                else -> { typing("Couldn’t reach Ring. Try again on your phone."); JSONObject().put("problem", "The TV couldn’t reach Ring. Try again.") }
            }
        }, ended = { opened -> ui {
            note = null; next = true; shown?.dismiss()
            if (opened) say("That code has run out. Press OK for a new one.") else askEmail(problem = "The phone sign-in isn’t answering, so sign in here instead.")
        } })
        note = mine
        shown = GlassDialog(this).title("Sign In to Ring")
            .message(problem ?: "Point your phone’s camera at this code and sign in there. Only this TV can read what you type.")
            .image(RemoteService.qr(mine.link, 480))
            .button("Use the Remote", GlassDialog.Style.BOLD) { next = true; note = null; mine.stop(); askEmail() }
            .show().also { it.whenClosed { if (!next) finish() } }
        mine.start()
    }

    private fun askEmail(at: String = "", problem: String? = null) {
        var next = false
        val d = GlassDialog(this)
        d.title("Sign In to Ring").message(problem ?: "Use the same email and password as the Ring app. They go straight to Ring and aren’t kept on the TV.")
            .input("Email", at, secret = true).guarded()
            .button("Next", GlassDialog.Style.BOLD) { next = true; val e = d.inputText; if (e.contains('@')) askPassword(e) else askEmail(e, "That doesn’t look like an email address.") }
        d.show().whenClosed { if (!next) finish() }
    }

    private fun askPassword(email: String) {
        var next = false
        val d = GlassDialog(this)
        d.title("Password").message(email).input("Ring password", secret = true).guarded(dots = true)
            .button("Sign In", GlassDialog.Style.BOLD) { next = true; val p = d.inputRaw; if (p.isEmpty()) askPassword(email) else signIn(email, p, null) }
            .toggle("Show Password", false) { d.flipDots() }
        d.show().whenClosed { if (!next) askEmail(email) }
    }

    private fun askCode(email: String, password: String, how: String) {
        var next = false
        val d = GlassDialog(this)
        d.title("Enter the Code").message(how).input("Code", secret = true).guarded(numbers = true)
            .button("Continue", GlassDialog.Style.BOLD) { next = true; val k = d.inputText; if (k.isEmpty()) askCode(email, password, how) else signIn(email, password, k) }
        d.show().whenClosed { if (!next) finish() }
    }

    private fun signIn(email: String, password: String, code: String?) {
        say("Signing in…")
        Bg.run {
            val result = try { Ring.signIn(applicationContext, email, password, code); null } catch (e: Exception) { e }
            Diag.send(applicationContext, "ring", "sign-in: " + when (result) { null -> "done"; is Ring.NeedsCode -> "code asked for"; is Ring.Problem -> result.message; else -> result.javaClass.simpleName })
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                when (result) {
                    null -> { RingBell.start(applicationContext); find() }
                    is Ring.NeedsCode -> askCode(email, password, result.how)
                    is Ring.Problem -> if (code != null && result.message!!.startsWith("That code")) askCode(email, password, result.message!!) else askEmail(email, result.message)
                    else -> askEmail(email, "Couldn’t reach Ring. Check the TV’s Wi-Fi and try again.")
                }
            }
        }
    }

    /** GlassDialog uses the close listener for its blur, so this adds to it rather than replacing it. */
    private fun android.app.Dialog.whenClosed(block: () -> Unit) = setOnDismissListener { GlassUi.blurBehind(this@RingActivity, false); if (!isFinishing && !isDestroyed) block() }

    // ---------- Live ----------

    private fun find() {
        val mine = ++go
        say("Connecting…")
        Ring.main(this)?.let { showStill(it.first) }
        val want = intent.getLongExtra(EXTRA_CAMERA, camera?.id ?: 0L)
        Bg.run {
            val got = try { Result.success(Ring.cameras(applicationContext)) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                if (isDestroyed || mine != go) return@runOnUiThread
                val e = got.exceptionOrNull()
                if (e is Ring.SignedOut) { askPhone(problem = "Ring has signed this TV out. Scan this with your phone to sign in again."); return@runOnUiThread }
                if (e != null) { Diag.send(this, "ring", "cameras: ${e.javaClass.simpleName} ${e.message}"); stopped("Couldn’t reach Ring. Press OK to try again."); return@runOnUiThread }
                all = got.getOrThrow()
                val cam = all.firstOrNull { it.id == want } ?: all.firstOrNull()
                when {
                    cam == null -> stopped("There’s no doorbell on this Ring account.")
                    cam.offline -> { camera = cam; name.text = cam.name; stopped("Ring says it’s offline. Check its battery or Wi-Fi in the Ring app.") }
                    cam.liveOff -> { camera = cam; name.text = cam.name; stopped("Live view is switched off for it in the Ring app.") }
                    else -> watch(cam)
                }
            }
        }
    }

    private fun showStill(id: Long) = Bg.run {
        val b = BitmapFactory.decodeFile(Ring.picture(this, id).path) ?: return@run
        runOnUiThread { if (!isDestroyed && !playing) still.setImageBitmap(b) }
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun watch(cam: Ring.Camera) {
        hangUp()
        val mine = ++go
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        camera = cam; name.text = cam.name; playing = false; startedAt = android.os.SystemClock.uptimeMillis()
        bar.animate().cancel(); shade.animate().cancel(); bar.alpha = 1f; shade.alpha = 1f
        say("Connecting…"); showStill(cam.id)
        quietOthers()
        // The TV's own web engine plays the call; the page is ours, and it only ever sees the video, never the sign-in.
        val w = try { WebView(this) } catch (e: Exception) { stopped("This TV can’t play live video from Ring."); return }
        web = w
        w.isFocusable = false; w.isFocusableInTouchMode = false
        w.setBackgroundColor(0); w.alpha = 0f
        w.settings.javaScriptEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.addJavascriptInterface(Page(mine, cam), "tv")
        w.webViewClient = object : android.webkit.WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean { if (mine == go) stopped("The picture stopped. Press OK to start it again."); return true }
        }
        root.addView(w, 1, FrameLayout.LayoutParams(-1, -1))
        w.loadDataWithBaseURL("https://localhost/", PAGE, "text/html", "utf-8", null)
        main.postDelayed({ if (mine == go && !playing) stopped("${cam.name} didn’t answer. Press OK to try again.", "no picture after 25 s") }, 25_000)
    }

    /** What the page can tell us. Called off the main thread. */
    private inner class Page(private val mine: Int, private val cam: Ring.Camera) {
        private fun ui(block: () -> Unit) = main.post { if (mine == go && !isDestroyed) block() }

        @JavascriptInterface fun offer(sdp: String) = Bg.run {
            val ticket = try { Ring.ticket(applicationContext) } catch (e: Exception) {
                ui { if (e is Ring.SignedOut) { hangUp(); go++; askPhone(problem = "Ring has signed this TV out. Scan this with your phone to sign in again.") } else stopped("Ring didn’t answer. Press OK to try again.", "ticket: ${e.message}") }
                return@run
            }
            ui {
                call = RingCall(ticket, cam.id, sdp, object : RingCall.Events {
                    override fun onAnswer(sdp: String) { if (mine == go) web?.evaluateJavascript("answer(${JSONObject.quote(sdp)})", null) }
                    override fun onIce(candidate: String, line: Int) { if (mine == go) web?.evaluateJavascript("ice(${JSONObject.quote(candidate)},$line)", null) }
                    override fun onEnd(why: String?) { if (mine == go) stopped(if (playing) "Live view ended. Press OK to start it again." else "${cam.name} didn’t answer. Press OK to try again.", "ended: $why") }
                }).also { it.start() }
                early.forEach { (c, l) -> call?.ice(c, l) }; early.clear()
            }
        }
        private val early = ArrayList<Pair<String, Int>>()
        @JavascriptInterface fun ice(candidate: String, line: Int) { ui { call?.ice(candidate, line) ?: early.add(candidate to line) } }
        @JavascriptInterface fun playing(w: Int, h: Int) { ui { if (!playing) started(w, h) } }
        @JavascriptInterface fun picture(jpg: String) = Bg.run { Ring.savePicture(applicationContext, cam.id, Base64.decode(jpg.substringAfter(','), Base64.DEFAULT)) }
        @JavascriptInterface fun lost(state: String) { ui { stopped("The picture stopped. Press OK to start it again.", "page: $state") } }
    }

    private fun started(w: Int, h: Int) {
        playing = true
        Diag.send(this, "ring", "live: first picture after ${android.os.SystemClock.uptimeMillis() - startedAt} ms, ${w}x$h")
        web?.evaluateJavascript("sound(${Ring.soundOn(this)})", null)
        web?.animate()?.alpha(1f)?.setDuration(260)?.start()
        say("Live  ·  Press OK for options")
        val mine = go
        main.postDelayed({ if (mine == go && playing) stopped("Live view stopped to save the doorbell’s battery. Press OK to carry on.", "stopped after 10 min") }, 10 * 60_000L)
        main.postDelayed({ if (playing) { bar.animate().alpha(0f).setDuration(500).start(); shade.animate().alpha(0f).setDuration(500).start() } }, 5_000)
    }

    private fun say(s: String) { bar.animate().cancel(); shade.animate().cancel(); status.text = s; bar.alpha = 1f; shade.alpha = 1f }

    private fun stopped(s: String, log: String? = null) {
        if (log != null) Diag.send(this, "ring", "live: $log")
        hangUp(); go++; playing = false
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)       // nothing to watch: the TV may rest
        say(s)
        camera?.let { showStill(it.id) }
    }

    private fun hangUp() {
        call?.stop(); call = null
        web?.let { w -> root.removeView(w); w.loadUrl("about:blank"); w.destroy() }; web = null
        playing = false
    }

    /** Anything else playing pauses while you look, and carries on after. */
    private fun quietOthers() {
        if (focus != null) return
        val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
        focus = f; getSystemService(AudioManager::class.java).requestAudioFocus(f)
    }

    private fun options() {
        val d = GlassDialog(this).title(camera?.name ?: "Doorbell")
        if (!playing) d.button("Try Again", GlassDialog.Style.BOLD) { find() }
        d.toggle("Sound", Ring.soundOn(this)) { val on = !Ring.soundOn(this); Ring.setSound(this, on); web?.evaluateJavascript("sound($on)", null) }
        d.toggle("Show Me When Someone Rings", Ring.bellOn(this)) { val on = !Ring.bellOn(this); Ring.setBell(this, on); if (on) RingBell.start(applicationContext) else RingBell.stop() }
        for (o in all) if (o.id != camera?.id) d.button("Show ${o.name}") { intent.removeExtra(EXTRA_CAMERA); camera = o; find() }
        d.button("Sign Out of Ring", GlassDialog.Style.DESTRUCTIVE) { hangUp(); go++; Bg.run { Ring.signOut(applicationContext) }; GlassUi.toast(this, "Signed out of Ring"); finish() }
        d.button("Done") {}
        d.show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (VoiceActivity.isVoiceKey(event)) return VoiceActivity.key(this, event)
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) {
            if (event.action == KeyEvent.ACTION_UP) { if (playing || web != null) options() else if (Ring.signedIn(this)) find() else if (note == null) askPhone() }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (playing) { bar.animate().alpha(1f).setDuration(200).start(); shade.animate().alpha(1f).setDuration(200).start()
                main.postDelayed({ if (playing) { bar.animate().alpha(0f).setDuration(500).start(); shade.animate().alpha(0f).setDuration(500).start() } }, 4_000) }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); setIntent(intent); if (Ring.signedIn(this) && !playing) find() }

    override fun onStop() {
        super.onStop()
        // Never left running where you can't see it: it uses the doorbell's battery.
        hangUp(); go++
        focus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }; focus = null
        val signingIn = note != null
        note?.stop(); note = null
        if ((Ring.signedIn(this) || signingIn) && !isFinishing) finish()
    }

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
function sound(on){v.muted=!on;v.play().catch(()=>{})}
function ice(c,i){const x={candidate:c,sdpMLineIndex:i};if(pc.remoteDescription)pc.addIceCandidate(x).catch(()=>{});else late.push(x)}
function answer(s){pc.setRemoteDescription({type:'answer',sdp:s}).then(()=>late.splice(0).forEach(x=>pc.addIceCandidate(x).catch(()=>{}))).catch(e=>tv.lost('answer '+e.name))}
pc.createOffer().then(o=>pc.setLocalDescription(o).then(()=>tv.offer(o.sdp))).catch(e=>tv.lost('offer '+e.name));
</script></body></html>"""
}
