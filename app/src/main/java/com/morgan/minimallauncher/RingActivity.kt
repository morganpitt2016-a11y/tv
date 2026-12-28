package com.morgan.minimallauncher

import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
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
    private var live: RingLive? = null
    private var camera: Ring.Camera? = null
    private var all: List<Ring.Camera> = emptyList()
    private var playing = false
    private var go = 0                        // which attempt this is, so a late answer to an old one is ignored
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
        bar = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; addView(name, LinearLayout.LayoutParams(-2, -2)); addView(status, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 4f) }) }
        root.addView(still, FrameLayout.LayoutParams(-1, -1))
        root.addView(shade, FrameLayout.LayoutParams(-1, dp(c, 150f), Gravity.BOTTOM))
        root.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(c, 48f), 0, dp(c, 48f), dp(c, 34f)) })
        setContentView(root)
        root.requestFocus()
        if (Ring.signedIn(this)) find() else askPhone()
    }

    // ---------- Signing in ----------

    /** Sign in on your phone: a QR code opens a page there that sends you to Ring's own, then passes the TV the code Ring gives back. */
    private var note: PhoneNote? = null

    private fun askPhone(problem: String? = null) {
        note?.stop()
        say("")
        val visit = Ring.visit(applicationContext)
        var next = false
        var shown: android.app.Dialog? = null
        lateinit var mine: PhoneNote
        fun ui(block: () -> Unit) = runOnUiThread { if (!isDestroyed && !isFinishing && note === mine) block() }
        mine = PhoneNote(visit.phone, answer = { m ->
            val code = visit.code(m.optString("back").trim())
            val sorry = if (code == null) "That isn’t the address Ring finished on. Sign in again from step 1, then copy the whole address." else try {
                Ring.finish(applicationContext, visit, code); null
            } catch (e: Ring.Problem) { e.message } catch (e: Exception) { "The TV couldn’t reach Ring. Try again." }
            Diag.send(applicationContext, "ring", "sign-in: ${sorry ?: "done"}")
            if (sorry == null) { main.post { RingBell.start(applicationContext) }; ui { note = null; next = true; shown?.dismiss(); find() }; JSONObject().put("done", true) }
            else JSONObject().put("problem", sorry)
        }, ended = { opened -> ui {
            note = null; next = true; shown?.dismiss()
            say(if (opened) "That code has run out. Press OK for a new one." else "The TV couldn’t make a code. Check the internet, then press OK to try again.")
        } })
        note = mine
        shown = GlassDialog(this).title("Sign In to Ring")
            .message(problem ?: "Point your phone’s camera at this code. You’ll sign in on Ring’s own page there.")
            .image(RemoteService.qr(mine.link, 480), 240f)      // a long link: bigger, so it reads from the sofa
            .button("Cancel", GlassDialog.Style.BOLD) {}
            .show().also { it.whenClosed { if (!next) finish() } }
        mine.start()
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
                if (e != null) { Diag.send(this, "ring", "cameras: ${e.javaClass.simpleName} ${e.message}"); stopped((e as? Ring.Refused)?.message ?: "Couldn’t reach Ring. Press OK to try again."); return@runOnUiThread }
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

    private fun watch(cam: Ring.Camera) {
        hangUp(); ++go
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        camera = cam; name.text = cam.name; playing = false
        bar.animate().cancel(); shade.animate().cancel(); bar.alpha = 1f; shade.alpha = 1f
        quietOthers()
        // Already playing in Control Centre: that one carries on here.
        val l = RingLive.take(cam.id) ?: try { RingLive(this, cam, null) } catch (e: Exception) { stopped("This TV can’t play live video from Ring."); return }
        if (!l.playing) { say("Connecting…"); showStill(cam.id) }
        live = l
        l.fill(false)
        root.addView(l.view, 1, FrameLayout.LayoutParams(-1, -1))
        l.watchedBy(object : RingLive.Events {
            override fun onPlaying(width: Int, height: Int) { if (live === l) started(l) }
            override fun onOver(e: Exception?, log: String) {
                if (live !== l) return
                if (e is Ring.SignedOut) { hangUp(); go++; askPhone(problem = "Ring has signed this TV out. Scan this with your phone to sign in again."); return }
                stopped((e as? Ring.Refused)?.message ?: when { playing -> "Live view ended. Press OK to start it again."; e != null -> "Ring didn’t answer. Press OK to try again."; else -> "${cam.name} didn’t answer. Press OK to try again." }, log)
            }
        })
    }

    private fun started(l: RingLive) {
        playing = true
        l.sound(Ring.soundOn(this))
        l.view.animate().alpha(1f).setDuration(260).start()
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
        live?.end(); live = null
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
        d.toggle("Sound", Ring.soundOn(this)) { val on = !Ring.soundOn(this); Ring.setSound(this, on); live?.sound(on) }
        d.toggle("Show Me When Someone Rings", Ring.bellOn(this)) { val on = !Ring.bellOn(this); Ring.setBell(this, on); if (on) RingBell.start(applicationContext) else RingBell.stop() }
        for (o in all) if (o.id != camera?.id) d.button("Show ${o.name}") { intent.removeExtra(EXTRA_CAMERA); camera = o; find() }
        d.button("Sign Out of Ring", GlassDialog.Style.DESTRUCTIVE) { hangUp(); go++; Bg.run { Ring.signOut(applicationContext) }; GlassUi.toast(this, "Signed out of Ring"); finish() }
        d.button("Done") {}
        d.show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (VoiceActivity.isVoiceKey(event)) return VoiceActivity.key(this, event)
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) {
            if (event.action == KeyEvent.ACTION_UP) { if (playing || live != null) options() else if (Ring.signedIn(this)) find() else askPhone() }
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

}
