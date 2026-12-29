package com.morgan.minimallauncher

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.morgan.minimallauncher.GlassUi.dp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Tune to This Room. Two sweeps play and the remote's microphone hears them from where you sit; [RoomTune] works out what
 * the room does to them. A third sweep plays with the corrections in it, and they're only kept if it came back more even.
 */
class RoomCalibrationActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var step: TextView
    private lateinit var graph: Graph
    private lateinit var buttons: LinearLayout
    @Volatile private var running = true
    @Volatile private var measuring = false
    @Volatile private var track: AudioTrack? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(c).apply { setBackgroundColor(0xFF000000.toInt()) }
        GlassUi.installBackdrop(root)
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
        title = GlassUi.text(c, "", 30f, R.font.inter_semibold).apply { gravity = Gravity.CENTER }
        step = GlassUi.text(c, "", 15f, R.font.inter_medium, 0xCCFFFFFF.toInt()).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f); minLines = 2 }
        graph = Graph(c).apply { background = GlassUi.panel(c, 22f) }
        buttons = LinearLayout(c).apply { gravity = Gravity.CENTER; clipChildren = false; clipToPadding = false }
        col.addView(title)
        col.addView(step, LinearLayout.LayoutParams(dp(c, 620f), -2).apply { topMargin = dp(c, 10f) })
        col.addView(graph, LinearLayout.LayoutParams(dp(c, 700f), dp(c, 220f)).apply { topMargin = dp(c, 22f) })
        col.addView(buttons, LinearLayout.LayoutParams(-2, dp(c, 48f)).apply { topMargin = dp(c, 24f) })
        root.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        root.clipChildren = false
        setContentView(root)
        UiSounds.attach(this)
        intro()
    }

    override fun onStop() { super.onStop(); running = false; stopSound(); if (!isFinishing) finish() }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (VoiceActivity.isVoiceKey(event)) return if (measuring) true else VoiceActivity.key(this, event)     // the microphone's busy
        return super.dispatchKeyEvent(event)
    }

    private fun intro() {
        say("Tune to This Room", "Sit where you normally watch, with the volume where you usually have it.\nHold the remote up in front of you and keep the room quiet. It takes under a minute.")
        choices("Start" to { begin() }, "Not Now" to { finish() })
    }

    private fun begin() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7); return }
        choices()
        measuring = true; loudness = 0.22f
        Thread({ measure() }, "room-tune").start()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, granted: IntArray) {
        if (granted.firstOrNull() == PackageManager.PERMISSION_GRANTED) begin()
        else failed("The remote’s microphone isn’t allowed yet, so there’s nothing to listen with.")
    }

    // ---------- Measuring ----------

    private fun measure() {
        val notes = StringBuilder()
        fun end(show: () -> Unit) { measuring = false; Diag.send(applicationContext, "sound", "room tune: $notes"); ui(show) }
        var a = sweep("Listening", "Hold the remote still. This is the first of three sweeps.", emptyList()) ?: return end { failed("The remote’s microphone didn’t come on. Press any button on it, then try again.") }
        if (!running) return
        notes.append("first ${show(a)}")
        if (a.clear < 10) {
            loudness = 0.45f
            if (!pressOk("Once More, a Little Louder", "Not enough of that was heard. Hold the remote up in front of you and press OK.")) return end { failed("Nothing was pressed, so the test stopped.") }
            a = sweep("Once More, a Little Louder", "Hold the remote up in front of you and keep still.", emptyList()) ?: a
            if (!running) return
            notes.append("\nlouder ${show(a)}")
        }
        if (a.clear < 10) return end { failed("The microphone couldn’t hear enough of the sweep. Turn the volume up a little and hold the remote in front of you.") }
        val b = sweep("Listening Again", "The same sweep, to make sure of what it heard.", emptyList())
        if (!running) return
        val apart = b?.let { RoomTune.apart(a, it) }
        notes.append("\nsecond ${b?.let { show(it) }}\napart $apart dB")
        if (b == null || apart == null || apart > 3.0) return end { failed("The two sweeps didn’t match, so something else was making a noise. Keep the room quiet and the remote still.") }
        val r = RoomTune.work(a, b)
        notes.append("\nuneven ${r.uneven} dB, corrections ${RoomTune.encode(r.peaks)}")
        ui { graph.before = RoomTune.standsOut(r.levels) }
        if (r.peaks.isEmpty()) return end { finished("Your Room Is Already Even", "Nothing stood out from where you sit, so nothing needed changing.", kept = false) }
        // The remote turns its microphone off about 20 seconds after its last button press, which is as long as two sweeps take.
        val after = if (pressOk("One More to Go", "Press OK on the remote, then hold it still where it was for the last sweep."))
            sweep("Checking", "The last sweep, with your room evened out.", r.peaks) else null
        if (!running) return
        // Compared only where all the sweeps were heard clearly.
        val both = r.levels.indices.filter { r.levels[it] != null && after?.levels?.get(it) != null }
        val was = RoomTune.uneven(r.levels.mapIndexed { i, v -> v.takeIf { i in both } })
        val now = RoomTune.uneven(after?.levels.orEmpty().mapIndexed { i, v -> v.takeIf { i in both } })
        notes.append("\nafter ${after?.let { show(it) }}\nwas $was dB, now $now dB over ${both.size} bands")
        if (after == null || both.size < 10) return end { failed("The last sweep wasn’t heard clearly, so nothing has been changed.") }
        if (now > was - 0.2) return end { finished("Left as It Was", "The corrections didn’t make it any more even where you sit, so your sound hasn’t been changed.", kept = false) }
        RoomTune.save(applicationContext, r.peaks)
        VirtualSurround.settings = SoundProfile.get(applicationContext)
        end {
            graph.after = RoomTune.standsOut(after.levels)
            finished("Tuned to This Room", r.peaks.take(3).joinToString(". ") { inWords(it) } + ".\nMeasured from where you sit: ${((1 - now / was) * 100).roundToInt()}% more even.", kept = true)
        }
    }

    /** One sweep, asking for a press of the remote and going again if its microphone had gone to sleep. */
    private fun sweep(heading: String, words: String, fix: List<RoomTune.Peak>): RoomTune.Heard? =
        listen(heading, words, fix)
            ?: if (running && pressOk("The Microphone Went to Sleep", "Press OK on the remote to wake it, then hold it still where it was.")) listen(heading, words, fix) else null

    /** Waits for a press of the remote, which wakes its microphone. False: nobody pressed for a minute and a half, or they've left. */
    private fun pressOk(heading: String, words: String): Boolean {
        val pressed = CountDownLatch(1)
        measuring = false
        ui { say(heading, words); graph.live.clear(); graph.invalidate(); choices("Continue" to { choices(); pressed.countDown() }) }
        val yes = pressed.await(90, TimeUnit.SECONDS)
        measuring = true
        return yes && running
    }

    private fun show(h: RoomTune.Heard) = h.levels.joinToString(" ") { it?.roundToInt()?.toString() ?: "-" } + " (${h.how}; $mic)"

    /** How loud the sweep plays, out of 1. */
    private var loudness = 0.22f
    /** Which microphone it was and how loud it heard things, for the TV's log. */
    private var mic = ""

    private fun inWords(p: RoomTune.Peak): String {
        val what = when { p.hz < 180 -> "bass"; p.hz < 450 -> "warmth"; p.hz < 1_000 -> "boxiness"; p.hz < 4_200 -> "voices"; else -> "sharpness" }
        val hz = if (p.hz >= 1_000) "${(p.hz / 100).roundToInt() / 10f} kHz" else "${(p.hz / 10).roundToInt() * 10} Hz"
        return (if (p.db < 0) "Turned down" else "Lifted") + " the $what around $hz"
    }

    /** Plays one sweep and records it. Null: no microphone. */
    private fun listen(heading: String, words: String, fix: List<RoomTune.Peak>): RoomTune.Heard? {
        ui { say(heading, words); graph.live.clear() }
        val rate = 48_000
        val x = RoomTune.corrected(RoomTune.sweep(rate), fix, rate)
        val pcm = ShortArray(x.size * 2) { (x[it / 2] * loudness * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort() }
        val secs = RoomTune.LEAD_SECS + RoomTune.SWEEP_SECS
        val all = FloatArray(((secs + 2.0) * RoomTune.RATE).toInt()); var got = 0; var from = ""
        val min = AudioRecord.getMinBufferSize(RoomTune.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RoomTune.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RoomTune.RATE * 4))
        } catch (e: Exception) { return null }
        try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) return null
            rec.startRecording()
            val buf = ShortArray(800)
            val began = SystemClock.uptimeMillis()
            var played = 0L; var remote = 0L
            while (running && got < all.size && SystemClock.uptimeMillis() - began < (secs + 8) * 1000) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) { if (n < 0) return null; continue }
                // The TV listens to its own empty microphone first and changes to the remote's about half a second in, with a
                // thump and a gap. Nothing is kept or played until that's over (or 2.5 seconds, where there's no change).
                if (played == 0L) {
                    val now = SystemClock.uptimeMillis()
                    if (remote == 0L && rec.routedDevice?.type == AudioDeviceInfo.TYPE_REMOTE_SUBMIX) remote = now
                    if (now - began < 2_500 && (remote == 0L || now - remote < 900)) continue
                    play(pcm, rate); played = now
                }
                var sum = 0.0
                for (i in 0 until minOf(n, all.size - got)) { val v = buf[i] / 32768f; all[got + i] = v; sum += v * v }
                got += minOf(n, all.size - got)
                if (from.isEmpty()) from = "${rec.routedDevice?.type}, ready after ${played - began} ms"
                val at = ((SystemClock.uptimeMillis() - played) / 1000.0 - RoomTune.LEAD_SECS) / RoomTune.SWEEP_SECS
                val db = 10 * log10(sum / n + 1e-9)
                if (at in 0.0..1.0) ui { graph.live += at.toFloat() to ((db + 70) / 60).toFloat().coerceIn(0.02f, 1f); graph.invalidate() }
            }
        } catch (e: Exception) { return null } finally { stopSound(); try { rec.stop() } catch (_: Exception) {}; rec.release() }
        // Silence all the way through means the remote never opened its microphone.
        if (got < all.size / 2 || all.all { abs(it) < 1e-4f }) return null
        val quarter = RoomTune.RATE / 4
        mic = "microphone $from, by quarter second " + (0 until got / quarter).joinToString(" ") { q ->
            (10 * log10((0 until quarter).sumOf { (all[q * quarter + it] * all[q * quarter + it]).toDouble() } / quarter + 1e-9)).roundToInt().toString()
        }
        return RoomTune.hear(all.copyOf(got))
    }

    private fun play(pcm: ShortArray, rate: Int) {
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
        t.write(pcm, 0, pcm.size)
        track = t
        t.play()
    }

    private fun stopSound() { val t = track; track = null; try { t?.stop() } catch (_: Exception) {}; try { t?.release() } catch (_: Exception) {} }

    private fun ui(f: () -> Unit) = runOnUiThread { if (running) f() }

    // ---------- What's on screen ----------

    private fun say(t: String, s: String) { title.text = t; step.text = s }

    private fun failed(why: String) {
        say("That Didn’t Work", "$why\nYour sound hasn’t been changed.")
        graph.live.clear(); graph.before = null; graph.after = null; graph.invalidate()
        choices("Try Again" to { begin() }, "Done" to { finish() })
    }

    private fun finished(t: String, s: String, kept: Boolean) {
        say(t, s); graph.live.clear(); graph.invalidate()
        if (kept) choices("Done" to { finish() }, "Undo" to { RoomTune.setOn(this, false); VirtualSurround.settings = SoundProfile.get(this); finish() })
        else choices("Done" to { finish() })
    }

    private fun choices(vararg b: Pair<String, () -> Unit>) {
        buttons.removeAllViews()
        b.forEachIndexed { i, (label, click) ->
            buttons.addView(GlassUi.text(this, label, 15f, R.font.inter_semibold).apply {
                gravity = Gravity.CENTER; setPadding(dp(context, 30f), 0, dp(context, 30f), 0); minWidth = dp(context, 130f)
                setTextColor(GlassUi.primaryText()); background = GlassUi.rowBackground(context, 22f, 0x2BFFFFFF)
                isFocusable = true; isClickable = true
                setOnClickListener { click() }
                GlassUi.focusLift(this, 1.05f)
            }, LinearLayout.LayoutParams(-2, dp(this, 44f)).apply { if (i > 0) marginStart = dp(this@RoomCalibrationActivity, 14f) })
        }
        buttons.getChildAt(0)?.requestFocus()
    }

    /** While it listens: how loud the microphone hears the sweep. Afterwards: the room before (grey) and after (white). */
    private class Graph(c: Context) : View(c) {
        val live = ArrayList<Pair<Float, Float>>()
        var before: DoubleArray? = null
        var after: DoubleArray? = null
        private val d = c.resources.displayMetrics.density
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val rule = Paint().apply { color = 0x24FFFFFF; strokeWidth = d }
        private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GlassUi.SECONDARY; textSize = 13f * d; typeface = GlassUi.font(c, R.font.inter_medium); textAlign = Paint.Align.CENTER }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val l = 28f * d; val r = width - 28f * d; val t = 24f * d; val b = height - 44f * d; val mid = (t + b) / 2
            canvas.drawLine(l, mid, r, mid, rule)
            listOf("Bass" to 0.12f, "Warmth" to 0.37f, "Voices" to 0.65f, "Detail" to 0.9f).forEach { (w, x) -> canvas.drawText(w, l + (r - l) * x, height - 16f * d, words) }
            fun curve(v: DoubleArray, colour: Int) {
                path.reset(); var px = 0f; var py = 0f; var first = true
                for (i in v.indices) if (!v[i].isNaN()) {
                    val x = l + (r - l) * i / (v.size - 1); val y = (mid - v[i] / 12.0 * (b - t) / 2).toFloat().coerceIn(t, b)
                    if (first) path.moveTo(x, y) else path.cubicTo((px + x) / 2, py, (px + x) / 2, y, x, y)
                    first = false; px = x; py = y
                }
                line.color = colour; canvas.drawPath(path, line)
            }
            if (live.isNotEmpty()) {
                path.reset()
                live.forEachIndexed { i, (x, y) -> val px = l + (r - l) * x; val py = b - (b - t) * y; if (i == 0) path.moveTo(px, py) else path.lineTo(px, py) }
                line.color = 0xFFFFFFFF.toInt(); canvas.drawPath(path, line)
            } else {
                before?.let { curve(it, if (after != null) 0x66FFFFFF else 0xFFFFFFFF.toInt()) }
                after?.let { curve(it, 0xFFFFFFFF.toInt()) }
            }
        }
    }
}
