package com.morgan.minimallauncher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Puts the TV on the Xbox, turning it on first if it's off. Seen for the few seconds that takes, and says what to do if it can't. */
class XboxActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var note: TextView
    @Volatile private var gone = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // On any TV but the one it's plugged into, it plays here over Wi-Fi instead.
        if (XboxPlay.overWifi(this)) { gone = true; startActivity(android.content.Intent(this, XboxPlayActivity::class.java)); finish(); return }
        title = GlassUi.text(this, "Opening your Xbox", 24f, R.font.inter_semibold).apply { gravity = Gravity.CENTER }
        note = GlassUi.text(this, "", 14f, R.font.inter_regular, 0x99FFFFFF.toInt()).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) }
        val d = resources.displayMetrics.density
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF000000.toInt())
            addView(Mark(this@XboxActivity), LinearLayout.LayoutParams((84 * d).toInt(), (84 * d).toInt()))
            addView(title, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (28 * d).toInt() })
            addView(note, LinearLayout.LayoutParams((440 * d).toInt(), -2).apply { topMargin = (10 * d).toInt() })
        })
        Thread({ work() }, "xbox").start()
    }

    /** Only an Xbox that's on answers. One that already is doesn't call the TV over, so the TV itself is asked. */
    private fun work() {
        if (Xbox.find(1_400) != null) {
            if (!switched()) say("Your Xbox is already on", BY_HAND)
            return
        }
        say("Turning on your Xbox", "The TV will switch over by itself.")
        var on = false
        for (go in 0 until 14) {
            if (gone) return
            Xbox.wake(this)
            if (go > 1 && Xbox.find(900) != null) { on = true; break }
            Thread.sleep(500)
        }
        if (on) {
            if (switched()) return
            Thread.sleep(12_000)
            say("Your Xbox is on", BY_HAND)
        } else say("Couldn’t wake your Xbox", "On the Xbox, open Settings, General, Power options and choose Sleep. Fully shut down, it can’t be woken from here.")
    }

    /** True once the TV has changed over. The first time, it wants someone to say yes with its own remote. */
    private fun switched(): Boolean {
        if (gone) return true
        val said = Xbox.show(this) { say("Allow this on your TV", "Your LG TV is asking for permission. Choose Yes with the TV’s own remote. It only asks once.") }
        if (said != LgTv.Said.DONE) return false
        Thread.sleep(1_500)
        runOnUiThread { if (!gone) finish() }              // Home is waiting when the TV comes back
        return true
    }

    private fun say(t: String, n: String) = runOnUiThread { if (!gone) { title.text = t; note.text = n } }

    override fun onStop() { super.onStop(); finish() }
    override fun onDestroy() { gone = true; super.onDestroy() }

    private companion object {
        const val BY_HAND = "If the TV hasn’t switched, press the input button on its own remote and choose the Xbox."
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
