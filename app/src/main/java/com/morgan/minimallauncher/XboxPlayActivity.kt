package com.morgan.minimallauncher

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.morgan.minimallauncher.GlassUi.dp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Your Xbox on this TV over Wi-Fi. A PIN first (on any TV but the Xbox's own), then the game. Controllers paired with this
 * TV work as they do on the Xbox, and so does the TV's remote: arrows, OK for A, Back for B. Hold Back for the options.
 */
class XboxPlayActivity : AppCompatActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var front: LinearLayout
    private lateinit var title: TextView
    private lateinit var note: TextView
    private var web: WebView? = null
    private var session: XboxPlay.Session? = null
    @Volatile private var go = 0                    // which attempt this is, so a late answer to an old one is ignored
    private var playing = false
    private var again: (() -> Unit)? = null         // what OK does while nothing is playing
    private var focus: AudioFocusRequest? = null
    private var box: android.app.Dialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 30) window.setPreferMinimalPostProcessing(true)       // the TV's own game mode, if it has one
        title = GlassUi.text(this, "", 24f, R.font.inter_semibold).apply { gravity = Gravity.CENTER }
        note = GlassUi.text(this, "", 14f, R.font.inter_regular, 0x99FFFFFF.toInt()).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) }
        front = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(XboxActivity.Mark(this@XboxPlayActivity), LinearLayout.LayoutParams(dp(context, 84f), dp(context, 84f)))
            addView(title, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(context, 28f) })
            addView(note, LinearLayout.LayoutParams(dp(context, 460f), -2).apply { topMargin = dp(context, 10f) })
        }
        root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()); isFocusable = true; isFocusableInTouchMode = true; addView(front, FrameLayout.LayoutParams(-1, -1)) }
        setContentView(root)
        root.requestFocus()
        if (Build.VERSION.SDK_INT >= 30) root.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_JOYSTICK)
        getSystemService(android.hardware.input.InputManager::class.java).registerInputDeviceListener(unplugged, main)
        gate()
    }

    private fun say(t: String, n: String = "", ok: (() -> Unit)? = null) {
        front.animate().cancel(); front.alpha = 1f; front.visibility = View.VISIBLE
        title.text = t; note.text = n; again = ok
    }
    private fun ui(mine: Int = go, block: () -> Unit) = main.post { if (mine == go && !isDestroyed && !isFinishing) block() }

    // ---------- Getting in ----------

    private fun gate() {
        val app = applicationContext
        val rest = XboxPlay.resting(app)
        when {
            rest > 0 -> say("Locked for now", "There were too many wrong PINs. Try again in ${(rest + 59_999) / 60_000} min.") { gate() }
            XboxPlay.hasPin(app) -> askPin()
            // Signed in but left before choosing a PIN: whoever's here now mightn't be the owner.
            XboxPlay.signedIn(app) && XboxPlay.needsPin(app) -> Bg.run { XboxPlay.signOut(app); ui { signIn() } }
            XboxPlay.signedIn(app) -> begin()
            else -> signIn()
        }
    }

    /** A box over this screen; leaving it without choosing anything leaves the screen too. */
    private fun GlassDialog.open(after: () -> Unit = {}): android.app.Dialog = show().also { d ->
        box = d
        d.setOnDismissListener { if (box === d) { box = null; GlassUi.blurBehind(this@XboxPlayActivity, false) }; after() }
    }

    private fun askPin(problem: String? = null) {
        say("")
        var next = false
        val d = GlassDialog(this).title("Enter PIN").message(problem ?: "To play this Xbox here, enter its PIN.").input("PIN", secret = true).guarded(dots = true, numbers = true)
        d.button("Play", GlassDialog.Style.BOLD) {
            next = true; val typed = d.inputText; val app = applicationContext
            thread(isDaemon = true) {
                val right = XboxPlay.tryPin(app, typed); val left = XboxPlay.triesLeft(app); val rest = XboxPlay.resting(app)
                ui { if (right) { if (XboxPlay.signedIn(app)) begin() else signIn() } else if (rest > 0) gate() else askPin("That PIN isn’t right. $left ${if (left == 1) "try" else "tries"} left.") }
            }
        }
        d.button("Cancel").open { if (!next) finish() }
    }

    private fun choosePin(changing: Boolean = false, problem: String? = null) {
        if (!changing) say("")
        var next = false
        val d = GlassDialog(this).title("Choose a PIN").message(problem ?: "4 to 8 numbers. Anyone who wants to play your Xbox on this TV will need it.").input("PIN", secret = true).guarded(dots = true, numbers = true)
        d.button("Save", GlassDialog.Style.BOLD) {
            next = true; val typed = d.inputText; val app = applicationContext
            if (!XboxPlay.goodPin(typed)) ui { choosePin(changing, "It has to be 4 to 8 numbers.") }
            else thread(isDaemon = true) { XboxPlay.setPin(app, typed); ui { if (changing) GlassUi.toast(this, "PIN changed") else begin() } }
        }
        d.button("Cancel").open { if (!next && !changing) finish() }
    }

    private fun signIn(problem: String? = null) {
        val app = applicationContext; val mine = ++go
        say("Getting a code")
        thread(isDaemon = true, name = "xbox-signin") {
            try {
                val code = XboxPlay.code()
                var next = false
                ui(mine) {
                    say("")
                    GlassDialog(this).title("Sign In to Xbox")
                        .message((problem ?: "Point your phone’s camera at this and sign in with the account you use on your Xbox.") + "\n\nOr go to ${code.short} and enter ${code.words}")
                        .image(RemoteService.qr(code.link, 480), 200f)
                        .button("Cancel", GlassDialog.Style.BOLD) {}
                        .open { if (!next) finish() }
                }
                while (mine == go) {
                    Thread.sleep(code.every)
                    if (mine != go) return@thread
                    if (code.over) throw XboxPlay.Problem("That code has run out. Press OK for a new one.")
                    if (XboxPlay.signedInYet(app, code)) {
                        Diag.send(app, "xbox", "sign-in: done")
                        if (mine != go) { if (XboxPlay.needsPin(app) && !XboxPlay.hasPin(app)) XboxPlay.signOut(app); return@thread }
                        ui(mine) { next = true; box?.dismiss(); if (XboxPlay.needsPin(app) && !XboxPlay.hasPin(app)) choosePin() else begin() }
                        return@thread
                    }
                }
            } catch (e: Exception) { ui(mine) { box?.apply { setOnDismissListener { GlassUi.blurBehind(this@XboxPlayActivity, false) }; dismiss() }; failed(e) { signIn() } } }
        }
    }

    private fun failed(e: Exception, retry: () -> Unit = { begin() }) {
        if (e is XboxPlay.SignedOut) { hangUp(); signIn("Microsoft has signed this TV out. Scan this with your phone to sign in again."); return }
        Diag.send(this, "xbox", "stopped: ${(e as? XboxPlay.Problem)?.log ?: "${e.javaClass.simpleName} ${XboxPlay.clean(e.message.orEmpty())}"}")
        hangUp()
        say("Can’t play right now", (e as? XboxPlay.Problem)?.message ?: "The TV couldn’t reach Xbox. Check the internet, then press OK to try again.", retry)
    }

    // ---------- Playing ----------

    private var startedAt = 0L

    private fun begin() {
        hangUp()
        val app = applicationContext; val mine = go
        startedAt = android.os.SystemClock.uptimeMillis()
        say("Finding your Xbox")
        thread(isDaemon = true, name = "xbox-start") {
            var opened: XboxPlay.Session? = null
            try {
                val on = Xbox.find(1_400) != null
                ui(mine) { if (on) say("Connecting to your Xbox") else say("Turning on your Xbox", "This can take up to a minute.") }
                if (!on) repeat(4) { Xbox.wake(app); Thread.sleep(250) }
                val s = XboxPlay.start(app); opened = s
                if (XboxPlay.ready(app, s) { mine == go }) main.post { if (mine == go && !isDestroyed) { session = s; page(mine, s) } else drop(s) }
                else drop(s)
            } catch (e: Exception) { opened?.let { drop(it) }; ui(mine) { failed(e) } }
        }
    }

    /** Tells the Xbox nobody's watching any more, so it can go back to sleep. */
    private fun drop(s: XboxPlay.Session) { val app = applicationContext; Bg.run { XboxPlay.stop(app, s) } }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun page(mine: Int, s: XboxPlay.Session) {
        say("Connecting to your Xbox")
        quietOthers()
        // The TV's own web engine plays the call; the page is ours, and it only ever sees the picture, never the sign-in.
        val w = try { WebView(this) } catch (e: Exception) { failed(XboxPlay.Problem("This TV can’t play games over Wi-Fi.", "no web engine")); return }
        web = w
        w.isFocusable = false; w.isFocusableInTouchMode = false
        w.setBackgroundColor(0xFF000000.toInt()); w.alpha = 0f
        w.settings.javaScriptEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.addJavascriptInterface(Page(mine, s), "tv")
        w.webViewClient = object : android.webkit.WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                if (mine == go) failed(XboxPlay.Problem("The picture stopped. Press OK to start it again.", "web engine gone, crashed ${detail.didCrash()}")); return true
            }
        }
        root.addView(w, 0, FrameLayout.LayoutParams(-1, -1))
        w.loadDataWithBaseURL("https://localhost/", assets.open("xbox.html").use { String(it.readBytes()) }.let { page ->
            val p = XboxPlay.picture(this)
            page.replace("const CAP = 0", "const CAP = ${p.kbps}").replace("WIDE = 1920, HIGH = 1080, CUSTOM = true, LIMIT = false", "WIDE = ${p.wide}, HIGH = ${p.high}, CUSTOM = ${p.custom}, LIMIT = ${p.limit}")
        }, "text/html", "utf-8", null)
        main.postDelayed({ if (mine == go && !playing) failed(XboxPlay.Problem("Your Xbox answered, but no picture came. Press OK to try again.", "no picture after 40 s")) }, 40_000)
    }

    /** What the page can tell us. Called off the main thread. */
    private inner class Page(private val mine: Int, private val s: XboxPlay.Session) {
        private fun work(block: () -> Unit) = thread(isDaemon = true, name = "xbox-call") { try { block() } catch (e: Exception) { ui(mine) { failed(e) } } }
        private fun js(code: String) = ui(mine) { web?.evaluateJavascript(code, null) }
        @JavascriptInterface fun offer(sdp: String) { work { val a = XboxPlay.swap(applicationContext, s, sdp); js("answer(${JSONObject.quote(a)})") } }
        @JavascriptInterface fun ways(ours: String) { work { val a = JSONArray(XboxPlay.paths(applicationContext, s, ours)); js("ways($a)") } }
        @JavascriptInterface fun playing(w: Int, h: Int) { ui(mine) { if (!playing) started(mine, s, w, h) } }
        @JavascriptInterface fun lost(why: String) { ui(mine) { failed(XboxPlay.Problem("Your Xbox stopped sending. Press OK to start it again.", "page: ${XboxPlay.clean(why)}")) } }
        @JavascriptInterface fun health(line: String) { ui(mine) { Diag.send(this@XboxPlayActivity, "xbox", "health: ${line.take(400)}") } }
        @JavascriptInterface fun shake(pad: Int, strength: Int, ms: Int) { ui(mine) { rumble(pad, strength, ms) } }
    }

    private fun started(mine: Int, s: XboxPlay.Session, w: Int, h: Int) {
        playing = true; again = null
        Diag.send(this, "xbox", "playing: first picture after ${android.os.SystemClock.uptimeMillis() - startedAt} ms, ${w}x$h, ${pads.size} controllers")
        web?.animate()?.alpha(1f)?.setDuration(260)?.start()
        front.animate().alpha(0f).setDuration(260).withEndAction { front.visibility = View.INVISIBLE }.start()
        GlassUi.toast(this, if (pads.isEmpty() && controllers().isEmpty()) "Hold Back for options. Pair a controller with this TV to play" else "Hold Back for options")
        val app = applicationContext
        main.postDelayed(object : Runnable { override fun run() { if (mine != go) return; Bg.run { XboxPlay.beat(app, s) }; main.postDelayed(this, 30_000) } }, 30_000)
        push(0)
    }

    private fun hangUp() {
        go++; playing = false
        session?.let { drop(it) }; session = null
        web?.let { w -> root.removeView(w); w.loadUrl("about:blank"); w.destroy() }; web = null
        main.removeCallbacks(held); backDown = false
        for (i in 0 until PADS) { keys[i] = 0; hat[i] = 0; moves[i].fill(0) }
    }

    /** Anything else playing pauses while you play, and carries on after. */
    private fun quietOthers() {
        if (focus != null) return
        val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()).build()
        focus = f; getSystemService(AudioManager::class.java).requestAudioFocus(f)
    }

    private fun options() {
        if (!playing || box != null) return
        letGo()
        val app = applicationContext
        val d = GlassDialog(this).title("Xbox")
            .button("Carry On", GlassDialog.Style.BOLD) {}
            .button("Xbox Button") { tap(XboxPad.GUIDE) }
            .button("Menu Button") { tap(XboxPad.MENU) }
            .button("View Button") { tap(XboxPad.VIEW) }
            .button("Stop Playing") { finish() }
        if (XboxPlay.hasPin(app)) d.button("Change PIN") { ui { choosePin(changing = true) } }
        d.button("Sign Out of Xbox", GlassDialog.Style.DESTRUCTIVE) { hangUp(); Bg.run { XboxPlay.signOut(app) }; GlassUi.toast(this, "Signed out of Xbox on this TV"); finish() }
        d.open()
    }

    // ---------- Controllers ----------

    private val pads = LinkedHashMap<Int, Int>()                   // which controller is which player
    private val keys = IntArray(PADS); private val hat = IntArray(PADS); private val moves = Array(PADS) { IntArray(6) }

    private fun controllers() = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }.filter { isPad(it) }
    private fun isPad(d: InputDevice?) = d != null && !d.isVirtual && d.sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
    private fun player(device: Int) = pads[device] ?: (0 until PADS).firstOrNull { it !in pads.values }?.also { pads[device] = it }

    private val unplugged = object : android.hardware.input.InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(id: Int) {}
        override fun onInputDeviceChanged(id: Int) {}
        override fun onInputDeviceRemoved(id: Int) {
            val i = pads.remove(id) ?: return
            keys[i] = 0; hat[i] = 0; moves[i].fill(0); push(i); web?.evaluateJavascript("unplug($i)", null)
        }
    }

    private val waiting = BooleanArray(PADS)
    /** Sends how that controller is now. Several changes at once go as one. */
    private fun push(i: Int) {
        if (waiting[i]) return
        waiting[i] = true
        main.postAtFrontOfQueue { waiting[i] = false; val m = moves[i]; web?.evaluateJavascript("pad($i,${keys[i] or hat[i]},${m.joinToString(",")})", null) }
    }
    private fun press(i: Int, bit: Int, down: Boolean) { val was = keys[i]; keys[i] = if (down) was or bit else was and bit.inv(); if (keys[i] != was) push(i) }
    private fun tap(bit: Int) { press(0, bit, true); main.postDelayed({ press(0, bit, false) }, 120) }
    private fun letGo() { for (i in 0 until PADS) if (keys[i] or hat[i] != 0 || moves[i].any { it != 0 }) { keys[i] = 0; hat[i] = 0; moves[i].fill(0); push(i) } }

    private var backDown = false
    private val held = Runnable { backDown = false; options() }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (VoiceActivity.isVoiceKey(e)) return VoiceActivity.key(this, e)
        val down = e.action == KeyEvent.ACTION_DOWN
        val pad = isPad(e.device)
        if (!playing) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_BUTTON_B) { if (!down) finish(); return true }
            val ok = e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER || e.keyCode == KeyEvent.KEYCODE_BUTTON_A
            if (ok) { if (!down) again?.also { again = null }?.invoke(); return true }
            return super.dispatchKeyEvent(e)
        }
        if (e.keyCode == KeyEvent.KEYCODE_BACK && !pad) {          // a press is B, holding it is the options
            if (down && e.repeatCount == 0) { backDown = true; main.postDelayed(held, 600) }
            if (!down) { main.removeCallbacks(held); if (backDown) { backDown = false; if (!e.isCanceled) tap(XboxPad.B) } }
            return true
        }
        val bit = XboxPad.bit(e.keyCode, pad)
        val i = if (pad) player(e.deviceId) ?: return true else 0
        if (bit != 0) {
            press(i, bit, down)
            // On a controller: Menu and View together, held.
            main.removeCallbacks(both); if (keys[i] and CHORD == CHORD) main.postDelayed(both, 800)
            return true
        }
        when (e.keyCode) {                                          // triggers that only click
            KeyEvent.KEYCODE_BUTTON_L2 -> if (e.device?.let { lever(it, true) } == null) { moves[i][4] = if (down) 65535 else 0; push(i) }
            KeyEvent.KEYCODE_BUTTON_R2 -> if (e.device?.let { lever(it, false) } == null) { moves[i][5] = if (down) 65535 else 0; push(i) }
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }
    private val both = Runnable { options() }

    /** Which of the two names Android has for a trigger this controller uses. */
    private fun lever(d: InputDevice, left: Boolean) =
        (if (left) intArrayOf(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE) else intArrayOf(MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)).firstOrNull { d.getMotionRange(it) != null }

    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        if (!playing || e.action != MotionEvent.ACTION_MOVE || !isPad(e.device)) return super.dispatchGenericMotionEvent(e)
        val i = player(e.deviceId) ?: return true
        val now = intArrayOf(XboxPad.stick(e.getAxisValue(MotionEvent.AXIS_X)), XboxPad.stick(-e.getAxisValue(MotionEvent.AXIS_Y)),
            XboxPad.stick(e.getAxisValue(MotionEvent.AXIS_Z)), XboxPad.stick(-e.getAxisValue(MotionEvent.AXIS_RZ)),
            lever(e.device, true)?.let { XboxPad.trigger(e.getAxisValue(it)) } ?: moves[i][4], lever(e.device, false)?.let { XboxPad.trigger(e.getAxisValue(it)) } ?: moves[i][5])
        val h = XboxPad.hat(e.getAxisValue(MotionEvent.AXIS_HAT_X), e.getAxisValue(MotionEvent.AXIS_HAT_Y))
        if (h != hat[i] || !now.contentEquals(moves[i])) { hat[i] = h; now.copyInto(moves[i]); push(i) }
        return true
    }

    private fun rumble(player: Int, strength: Int, ms: Int) {
        val d = pads.entries.firstOrNull { it.value == player }?.let { InputDevice.getDevice(it.key) } ?: return
        @Suppress("DEPRECATION") val v = d.vibrator
        if (!v.hasVibrator()) return
        if (strength <= 0 || ms <= 0) v.cancel() else v.vibrate(VibrationEffect.createOneShot(ms.toLong().coerceAtMost(5_000), (strength * 255 / 100).coerceIn(1, 255)))
    }

    override fun onStop() {
        super.onStop()
        // Never left running where you can't see it.
        hangUp()
        box?.apply { setOnDismissListener(null); dismiss() }; box = null
        GlassUi.blurBehind(this, false)
        focus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }; focus = null
        if (!isFinishing) finish()
    }

    override fun onDestroy() { getSystemService(android.hardware.input.InputManager::class.java).unregisterInputDeviceListener(unplugged); super.onDestroy() }

    private companion object {
        const val PADS = 4
        const val CHORD = XboxPad.MENU or XboxPad.VIEW
    }
}

/** The Xbox's names for a controller's buttons, and how far things are pushed. */
internal object XboxPad {
    const val GUIDE = 2; const val MENU = 4; const val VIEW = 8; const val A = 16; const val B = 32; const val X = 64; const val Y = 128
    const val UP = 256; const val DOWN = 512; const val LEFT = 1024; const val RIGHT = 2048
    const val LB = 4096; const val RB = 8192; const val L3 = 16384; const val R3 = 32768

    /** The button for a key, or 0. [pad]: from a controller, whose Back is the View button. */
    fun bit(key: Int, pad: Boolean): Int = when (key) {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> A
        KeyEvent.KEYCODE_BUTTON_B -> B
        KeyEvent.KEYCODE_BUTTON_X -> X
        KeyEvent.KEYCODE_BUTTON_Y -> Y
        KeyEvent.KEYCODE_DPAD_UP -> UP
        KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
        KeyEvent.KEYCODE_BUTTON_L1 -> LB
        KeyEvent.KEYCODE_BUTTON_R1 -> RB
        KeyEvent.KEYCODE_BUTTON_THUMBL -> L3
        KeyEvent.KEYCODE_BUTTON_THUMBR -> R3
        KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> MENU
        KeyEvent.KEYCODE_BUTTON_SELECT -> VIEW
        KeyEvent.KEYCODE_BACK -> if (pad) VIEW else 0
        KeyEvent.KEYCODE_BUTTON_MODE -> GUIDE
        else -> 0
    }

    /** A stick at rest is never quite still: the middle tenth counts as not moved. */
    fun stick(v: Float): Int = if (v.isNaN() || kotlin.math.abs(v) < 0.1f) 0 else (v * 32767).toInt().coerceIn(-32767, 32767)
    fun trigger(v: Float): Int = if (v.isNaN()) 0 else (v * 65535).toInt().coerceIn(0, 65535)
    fun hat(x: Float, y: Float): Int = (if (x < -0.5f) LEFT else if (x > 0.5f) RIGHT else 0) or (if (y < -0.5f) UP else if (y > 0.5f) DOWN else 0)
}
