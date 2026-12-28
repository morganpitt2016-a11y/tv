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

    /** Sign in on your phone: a QR code opens a page there, what you type comes back locked (see [PhoneNote]) and is filled in on Ring's page here. */
    private var note: PhoneNote? = null
    private var page: RingPage? = null
    private var tellPhone: ((JSONObject) -> Unit)? = null
    private var finishing = false

    private fun askPhone(problem: String? = null) {
        note?.stop(); closePage()
        say("")
        var next = false
        var shown: android.app.Dialog? = null
        lateinit var mine: PhoneNote
        fun ui(block: () -> Unit) = runOnUiThread { if (!isDestroyed && !isFinishing && note === mine) block() }
        mine = PhoneNote(answer = { m ->
            val code = m.optString("code").takeIf { it.isNotBlank() }
            val email = m.optString("email").trim(); val password = m.optString("password")
            if (!email.contains('@') || password.isEmpty()) JSONObject().put("problem", "That doesn’t look like an email address and password.")
            else if (note !== mine) JSONObject().put("done", Ring.signedIn(applicationContext))          // finished here in the meantime
            else {
                val said = java.util.concurrent.ArrayBlockingQueue<JSONObject>(1)
                ui { next = true; shown?.dismiss(); tellPhone = { said.offer(it) }; codeSent = code != null; openPage(); page?.fill(email, password, code) }
                // Waiting for you to press OK on Ring's page. The phone gives up a little after this does.
                said.poll(45, java.util.concurrent.TimeUnit.SECONDS)
                    ?: JSONObject().put("code", "Press OK on the TV’s remote to carry on there. When Ring sends you a code, type it here.")
            }
        }, ended = { opened -> ui {
            note = null; next = true; shown?.dismiss()
            if (page != null) return@ui
            if (opened) say("That code has run out. Press OK for a new one.") else openPage()
        } })
        note = mine
        shown = GlassDialog(this).title("Sign In to Ring")
            .message(problem ?: "Point your phone’s camera at this code and type your details there. Then press OK on the remote.")
            .image(RemoteService.qr(mine.link, 480))
            .button("Use the Remote", GlassDialog.Style.BOLD) { next = true; note = null; mine.stop(); openPage() }
            .show().also { it.whenClosed { if (!next) finish() } }
        mine.start()
    }

    /** Ring's own sign-in page, here on the TV. */
    private fun openPage() {
        if (page != null || finishing) return
        say("Opening Ring…")
        val visit = Ring.visit(applicationContext)
        page = try { RingPage(this, root, root.indexOfChild(bar), visit, object : RingPage.Events {
            override fun onStep(step: String, problem: String) {
                Diag.send(applicationContext, "ring", "sign-in page: ${step.ifEmpty { "something else" }}" + if (problem.isNotEmpty() && problem.none { it == '@' || it.isDigit() }) ", says: $problem" else "")
                val phone = note != null
                say(when {
                    step == "code" && phone -> "Type Ring’s code on your phone, then press OK here"
                    step.isEmpty() -> ""
                    phone -> "Press OK to carry on"
                    else -> "Press OK on the box to type"
                })
                if (problem.isNotEmpty()) tell(JSONObject().put(if (step == "code") "code" else "problem", problem))
                else if (step == "code") tell(JSONObject().put("code", "Ring has sent you a code. Type it here, then press OK on the TV’s remote."), unlessSent = true)
            }
            override fun onBack(code: String?) {
                closePage(); finishing = true; say("Signing in…")
                Bg.run {
                    val result = try { Ring.finish(applicationContext, visit, code ?: throw Ring.Problem("Ring’s answer didn’t make sense. Try again.")); null } catch (e: Exception) { e }
                    Diag.send(applicationContext, "ring", "sign-in: " + when (result) { null -> "done"; is Ring.Problem -> result.message; else -> result.javaClass.simpleName })
                    runOnUiThread {
                        finishing = false
                        if (isDestroyed) return@runOnUiThread
                        val sorry = (result as? Ring.Problem)?.message ?: "The TV couldn’t reach Ring. Try again."
                        tell(if (result == null) JSONObject().put("done", true) else JSONObject().put("problem", sorry))
                        if (result == null) { note = null; RingBell.start(applicationContext); find() } else say("$sorry Press OK to start again.")
                    }
                }
            }
            override fun onBroken(why: String) {
                Diag.send(applicationContext, "ring", "sign-in page: broken, $why")
                closePage(); tell(JSONObject().put("problem", "Ring’s page didn’t open on the TV. Try again."))
                say("Ring’s page didn’t open. Press OK to try again.")
            }
        }) } catch (e: Exception) { say("This TV can’t show Ring’s sign-in page."); null }
    }

    /** Answer the phone, if it's waiting. A code it has already sent isn't asked for again ([unlessSent]). */
    private fun tell(o: JSONObject, unlessSent: Boolean = false) {
        if (unlessSent && codeSent) return
        tellPhone?.invoke(o); tellPhone = null
    }
    private var codeSent = false

    private fun closePage() { page?.close(); page = null; root.requestFocus() }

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
        if (page != null) {          // the page has the remote; Back leaves
            if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP) finish()
            return true
        }
        if (finishing && event.keyCode != KeyEvent.KEYCODE_BACK) return true
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) {
            if (event.action == KeyEvent.ACTION_UP) { if (playing || web != null) options() else if (Ring.signedIn(this)) find() else askPhone() }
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
        val signingIn = note != null || page != null
        note?.stop(); note = null; tellPhone = null; closePage()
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
