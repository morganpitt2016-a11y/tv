package com.morgan.minimallauncher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Puts the TV on the Xbox, turning it on first if it's off, with [PowerUp] on the screen, the lights and the speakers. Says what to do if it can't. */
class XboxActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var note: TextView
    private var ring: PowerUp.Ring? = null
    private var lights: PowerUp.Lights? = null
    private var sound: PowerUp.Sound? = null
    private lateinit var script: PowerUp.Script
    private val start = SystemClock.uptimeMillis()
    @Volatile private var gone = false
    @Volatile private var waking = false
    private var called = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // On any TV but the one it's plugged into, it plays here over Wi-Fi instead.
        if (XboxPlay.overWifi(this) && !intent.hasExtra(REHEARSE)) { gone = true; startActivity(android.content.Intent(this, XboxPlayActivity::class.java)); finish(); return }
        script = PowerUp.Script(Prefs.int(this, WAKE_MS, 9_000).coerceIn(3_000, 25_000).toFloat())
        title = GlassUi.text(this, "", 24f, R.font.inter_semibold).apply { gravity = Gravity.CENTER }
        note = GlassUi.text(this, "", 14f, R.font.inter_regular, 0x99FFFFFF.toInt()).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) }
        val d = resources.displayMetrics.density
        setContentView(FrameLayout(this).apply {
            addView(PowerUp.Ring(this@XboxActivity, script, start).also { ring = it }, FrameLayout.LayoutParams(-1, -1))
            addView(LinearLayout(this@XboxActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(title, LinearLayout.LayoutParams(-2, -2))
                addView(note, LinearLayout.LayoutParams((440 * d).toInt(), -2).apply { topMargin = (8 * d).toInt() })
            }, FrameLayout.LayoutParams(-1, -2).apply { topMargin = (398 * d).toInt() })
        })
        PowerUp.away = false
        lights = PowerUp.Lights(this, script, start)
        sound = PowerUp.Sound(this, script, start)
        Thread({ work() }, "xbox").start()
    }

    private fun since() = SystemClock.uptimeMillis() - start

    /** Only an Xbox that's on answers. One that already is doesn't call the TV over, so the TV itself is asked. */
    private fun work() {
        intent.getIntExtra(REHEARSE, -1).let { if (it >= 0) { rehearse(it); return } }
        if (Xbox.find(1_400) != null) {
            burst()
            if (!switched()) say("Your Xbox is already on", BY_HAND)
            return
        }
        waking = true
        var on = false
        var go = 0
        while (since() < 25_000) {          // as long as the show keeps the ring going
            if (gone) return
            Xbox.wake(this)
            if (go++ > 1 && Xbox.find(900) != null) { on = true; break }
            Thread.sleep(500)
        }
        if (on) {
            woke()
            burst()
            if (switched()) return
            Thread.sleep(12_000)
            say("Your Xbox is on", BY_HAND)
        } else if (!gone) {
            waking = false
            lights?.cancel(); sound?.stop()
            runOnUiThread { ring?.failed() }
            say("Couldn’t wake your Xbox", "On the Xbox, open Settings, General, Power options and choose Sleep. Fully shut down, it can’t be woken from here.")
        }
    }

    /** How long it took, so next time the ring keeps pace with it. */
    private fun woke() {
        if (!waking) return
        waking = false
        val ms = since().toInt()
        Prefs.setInt(this, WAKE_MS, ms)
        Diag.send(this, "xbox", "awake after $ms ms")
    }

    /** The ring closes and everything hits; back just after, so the TV changes over while the logo is up. */
    private fun burst() {
        if (gone) return
        script.ready(since().toFloat())
        Thread.sleep(((script.hit ?: return) + 100 - since()).toLong().coerceIn(0, 5_000))
    }

    /** Only the show, as if the Xbox took [ms] to wake (0: it was already on). Nothing is woken or switched. */
    private fun rehearse(ms: Int) {
        Thread.sleep(ms.toLong())
        burst()
        Thread.sleep(2_600)
        runOnUiThread {
            Diag.send(this, "xbox", "power-up rehearsed: hit at ${script.hit?.toInt()} ms, ${ring?.frames} frames, ${ring?.late} late, sound ${sound?.said}")
            if (!gone) finish()
        }
    }

    /** True once the TV has changed over. The first time, it wants someone to say yes with its own remote. */
    private fun switched(): Boolean {
        if (gone) return true
        val asked = since()
        val said = Xbox.show(this) { say("Allow this on your TV", "Your LG TV is asking for permission. Choose Yes with the TV’s own remote. It only asks once.") }
        Diag.send(this, "xbox", "hit at ${script.hit?.toInt()} ms, TV asked at $asked, answered at ${since()}: $said, sound ${sound?.said}")
        if (said != LgTv.Said.DONE) return false
        PowerUp.away = true
        Thread.sleep(1_500)
        runOnUiThread { if (!gone) finish() }              // Home is waiting when the TV comes back
        return true
    }

    private fun say(t: String, n: String) = runOnUiThread { if (!gone) { title.text = t; note.text = n } }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { called = true; @Suppress("DEPRECATION") super.onBackPressed() }

    /** Gone from the screen. If nobody left (no Back, and home isn't showing), the Xbox has woken and taken the TV: the lights still get their moment. */
    override fun onStop() {
        super.onStop()
        if (::script.isInitialized) {
            if (waking && !called && !PowerUp.homeShowing) { Diag.send(this, "xbox", "it took the TV by itself"); woke(); PowerUp.away = true; script.ready(since().toFloat()) }
            else if (script.hit == null) lights?.cancel()
            sound?.stop()
        }
        finish()
    }
    override fun onDestroy() { gone = true; super.onDestroy() }

    companion object {
        /** Milliseconds to pretend to wake for: the show without the Xbox. */
        const val REHEARSE = "rehearse"
        private const val WAKE_MS = "xbox_wake_ms"
        private const val BY_HAND = "If the TV hasn’t switched, press the input button on its own remote and choose the Xbox."
    }

    internal class Mark(c: Context) : View(c) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1 }
        private val shape = BrandTiles.shape(Xbox.PKG)
        override fun onDraw(canvas: Canvas) {
            val p = android.graphics.Path(shape ?: return)
            p.transform(Matrix().apply { setScale(width / 24f, height / 24f) })
            canvas.drawPath(p, ink)
        }
    }
}
