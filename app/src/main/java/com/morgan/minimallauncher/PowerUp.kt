package com.morgan.minimallauncher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Opening the Xbox: the room goes black, a ring burns onto the screen while the console wakes, and when it's awake the ring
 * turns into its logo with a bass hit and one burst of green from the lights. The picture, the sound and the lights all
 * read the same [Script], so they stay together however long the Xbox takes.
 */
object PowerUp {
    /** The TV has gone to the Xbox and the lights were left a low green: the home screen underneath leaves them alone. */
    @Volatile var away = false
        set(v) { field = v; if (v) awayAt = SystemClock.uptimeMillis() }
    private var awayAt = 0L
    /** Home coming back this soon is only this page closing underneath the Xbox; any later, someone has come back. */
    fun justLeft() = away && SystemClock.uptimeMillis() - awayAt < 6_000L
    /** The lights are still as this left them. */
    @Volatile var left = false
    /** The home screen is what's on this box's picture. */
    @Volatile var homeShowing = false

    /** Times are milliseconds since the button was pressed. [expect] is how long the Xbox usually takes to wake. */
    class Script(private val expect: Float) {
        private class End(val from: Float, val at: Float, val span: Float) { val hit = at + span + HUSH }
        @Volatile private var end: End? = null

        /** When the ring closes and everything hits; known a moment ahead, so sound and lights can be on time. Null while it's still waking. */
        val hit: Float? get() = end?.hit

        /** It's awake. The ring runs round the rest of the way. */
        @Synchronized fun ready(t: Float) {
            if (end != null) return
            val at = max(t, FADE); val from = waking(at)
            end = End(from, at, 500f + 600f * (1 - from))
        }

        private fun waking(t: Float) = if (t <= FADE) 0f else 0.9f * (1 - exp(-1.9f * (t - FADE) / expect))

        /** How much of the ring has burned on, 0 to 1. It never closes until the Xbox really is awake. */
        fun ring(t: Float): Float {
            val e = end
            if (e == null || t <= e.at) return waking(t)
            val x = ((t - e.at) / e.span).coerceIn(0f, 1f)
            return e.from + (1 - e.from) * x * (0.4f + 0.6f * x)
        }

        /** 1 while it builds, falling to 0 in the held breath before the hit. */
        fun held(t: Float): Float { val e = end ?: return 1f; return 1 - ((t - e.at - e.span) / 120f).coerceIn(0f, 1f) }

        /** How black the room has gone, 0 to 1. */
        fun dark(t: Float) = smooth(t / FADE)

        /** The lights, 0 to 1: a glow creeping in with the ring, one burst, then low. */
        fun light(t: Float): Float {
            val h = hit
            if (h != null && t >= h) return LOW + (1 - LOW) * exp(-max(0f, t - h - 140f) / 420f)
            return 0.13f * ring(t).pow(2.2f) * held(t)
        }

        /** The colour they show then, as LEDs: green, paler at the height of the burst. */
        fun colour(t: Float): IntArray {
            val l = light(t); val pale = ((l - 0.5f) * 1.2f).coerceIn(0f, 1f)
            return IntArray(3) { ((GREEN[it] + (PALE[it] - GREEN[it]) * pale) * l).toInt() }
        }

        companion object {
            const val FADE = 450f
            const val HUSH = 220f
            const val LOW = 0.22f
            /** The hit, its burst and settling down again. */
            const val AFTER = 2_600f
            private val GREEN = floatArrayOf(20f, 255f, 31f)
            private val PALE = floatArrayOf(120f, 255f, 125f)
            fun smooth(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        }
    }

    // ---------- The lights ----------

    /** Runs by itself, so the burst still happens if the Xbox takes the TV away from us first. */
    class Lights(c: Context, private val script: Script, private val start: Long) {
        private val app = c.applicationContext
        @Volatile private var cancelled = false

        init {
            val room = if (LightsMode.followsTv(app) && PhilipsLights.syncOn(app) && PhilipsLights.allowed(app)) PhilipsLights.room(app) else null
            if (room != null) Thread({
                // The box goes to sleep the moment the Xbox takes the TV: it has to stay up long enough to finish.
                val awake = (app.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "launcher:power-up")
                awake.acquire(60_000L)
                try { run(room) } finally { SystemClock.sleep(700); if (awake.isHeld) awake.release() }
            }, "power-up-lights").apply { isDaemon = true }.start()
        }

        /** Called off: they go back as they were. */
        fun cancel() { cancelled = true }

        private fun run(room: PhilipsLights.Room) {
            val link = PhilipsLights.Link(room, follows = true) { Diag.send(app, "lights", it) }
            link.begin()
            val black = IntArray(3)
            while (true) {
                val t = SystemClock.uptimeMillis() - start + 110f            // how long a colour takes to reach them
                val h = script.hit
                if (cancelled || t > 120_000f) { link.end(); return }
                if (h != null && t > h && homeShowing && !away) { link.end(); return }      // they backed out: home's own colours take over
                if (h != null && t > h + Script.AFTER) { left = true; link.hangUp(); return }
                val fade = 1 - script.dark(t)
                val c = if (fade > 0f) (link.before ?: black).let { b -> IntArray(3) { (b[it] * fade).toInt() } }
                    else script.colour(t).let { g -> IntArray(3) { (g[it] * ColourEngine.wb[it]).toInt().coerceIn(0, 255) } }
                // All of it straight to the main light too: on its own it only glides.
                link.colour(c[0], c[1], c[2], PhilipsLights.Hit(c, c, 1f, 1f))
                SystemClock.sleep(45)
            }
        }
    }

    // ---------- The sound ----------

    /** Bass that climbs with the ring, the crackle of it burning, a held breath, then the hit. */
    class Bass(private val script: Script, private val rate: Int) {
        private var phase = 0.0; private var beat = 0.0; private var noise = 0f; private var spit = 0f; private var seed = 7

        private fun hiss(): Float { seed = seed * 1103515245 + 12345; return ((seed ushr 16) and 0x7FFF) / 16383.5f - 1f }

        /** The next sample, which will be heard at [t]: into [out], left then right. */
        fun next(t: Float, out: FloatArray) {
            var l = 0f; var r = 0f
            val w = hiss(); val h = script.hit
            if (h != null && t >= h) {
                val a = (t - h) / 1000f
                val b = tanh(2.4f * sin(2 * PI * (44 * a + 5.2 * (1 - exp(-a / 0.055f)))).toFloat()) * exp(-a / 0.75f)
                noise += (w - noise) * (0.05f + 0.6f * exp(-a / 0.05f))
                val ring = 0.13f * exp(-a / 1.3f) * (sin(2 * PI * 174.6 * a) + 0.7 * sin(2 * PI * 261.6 * a) + 0.5 * sin(2 * PI * 349.2 * a)).toFloat()
                val end = ((LENGTH - (t - h)) / 500f).coerceIn(0f, 1f)
                l = (0.78f * b + 0.7f * noise * exp(-a / 0.13f) + ring) * end
                r = (0.78f * b + 0.7f * noise * exp(-a / 0.16f) + ring) * end
            } else if (t > Script.FADE) {
                val p = script.ring(t); val held = script.held(t)
                phase = (phase + 2 * PI * (38 + 44 * p * p) / rate) % (2 * PI)
                beat = (beat + 2 * PI * (2 + 5 * p) / rate) % (2 * PI)
                val s = tanh(1.6f * (sin(phase) + 0.5 * p * sin(2 * phase) + 0.34 * p * sin(3 * phase + 0.4) + 0.2 * p * sin(5 * phase)).toFloat())
                noise += (w - noise) * (0.02f + 0.22f * p * p)
                val body = p.pow(1.5f) * held * (0.55f * (0.75f + 0.25f * sin(beat).toFloat()) * s + 0.2f * noise)
                spit = spit * 0.86f + if (abs(w) > 0.9985f) w * 0.5f else 0f
                val crackle = 0.4f * held * min(1f, (t - Script.FADE) / 300f) * spit
                l = body + crackle; r = body + crackle * 0.7f
            }
            out[0] = tanh(l); out[1] = tanh(r)
        }
        companion object { const val LENGTH = 3_000f }
    }

    class Sound(c: Context, private val script: Script, private val start: Long) {
        @Volatile private var stopped = false
        // A bang at full volume belongs in a film, not on a button; at night it's quieter still.
        private val gain = if (NightDim.isOn(c)) 0.25f else 0.55f
        /** For the log. */
        @Volatile var said = "not started"; private set

        // Not under Sound Effects, which is the menus' clicks: with those off this was silent too.
        init { Thread({ try { run() } catch (e: Exception) { said = "failed: ${e.javaClass.simpleName} ${e.message}" } }, "power-up-sound").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }.start() }

        fun stop() { stopped = true }

        private fun run() {
            val rate = 48_000
            val least = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(max(least, rate / 10 * 4)).setTransferMode(AudioTrack.MODE_STREAM).build()
            try {
                val bass = Bass(script, rate); val two = FloatArray(2); val buf = ShortArray(960)
                val at = AudioTimestamp()
                val began = (SystemClock.uptimeMillis() - start).toFloat()
                var shift = 60f; var sent = 0L; var fade = 1f
                track.play(); said = "playing"
                while (true) {
                    val h = script.hit
                    val now = began + shift + sent * 1000f / rate
                    // When a sample is really heard, going by the TV's own clock. Not moved once the hit has begun: that would click.
                    if ((h == null || now < h - 60) && track.getTimestamp(at) && at.framePosition > 0) {
                        val heard = at.nanoTime / 1_000_000.0 - start + (sent - at.framePosition) * 1000.0 / rate
                        shift += ((heard - now).toFloat().coerceIn(-300f, 300f)) * 0.2f
                    }
                    val from = began + shift + sent * 1000f / rate
                    for (i in 0 until 480) {
                        bass.next(from + i * 1000f / rate, two)
                        if (stopped) fade = max(0f, fade - 1f / (rate * 0.15f))
                        buf[2 * i] = (two[0] * gain * fade * 32767).toInt().toShort()
                        buf[2 * i + 1] = (two[1] * gain * fade * 32767).toInt().toShort()
                    }
                    val wrote = track.write(buf, 0, buf.size)
                    if (wrote < 0) { said = "stopped: $wrote"; break }
                    sent += 480
                    said = "${sent / 48} ms played, ${shift.toInt()} ms behind"
                    if (fade <= 0f || (h != null && from > h + Bass.LENGTH) || from > 120_000f) break
                }
                track.stop()
            } finally { track.release() }
        }
    }

    // ---------- The picture ----------

    @SuppressLint("ViewConstructor")
    class Ring(c: Context, private val script: Script, private val start: Long) : View(c) {
        private val d = resources.displayMetrics.density
        private val radius = RADIUS * d
        private val box = RectF()
        private val turn = Matrix()
        private val hot = SweepGradient(0f, 0f, IntArray(STEPS + 1) { shade((STEPS - it) / STEPS.toFloat()) }, null)
        private val strokes = arrayOf(26f to 13, 14f to 31, 7f to 90, 3f to 255).map { (w, a) ->
            Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = w * d; shader = hot; alpha = a } }
        private val head = Paint().apply { shader = RadialGradient(0f, 0f, 36 * d, intArrayOf(0xF2FFFFFF.toInt(), 0xA0B4FFBE.toInt(), 0x3C50DC64, 0x1232B446, 0x0028A03C), floatArrayOf(0f, 0.10f, 0.26f, 0.55f, 1f), Shader.TileMode.CLAMP) }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFA0FFAA.toInt() }
        private val burst = Paint(Paint.DITHER_FLAG); private val haze = Paint(Paint.DITHER_FLAG)
        private val soft = Paint(Paint.FILTER_BITMAP_FLAG)
        private var mark: Bitmap? = null; private var glow: Bitmap? = null
        // Sparks: where each is, where it's going, and how long it has left.
        private val sx = FloatArray(SPARKS); private val sy = FloatArray(SPARKS); private val vx = FloatArray(SPARKS); private val vy = FloatArray(SPARKS)
        private val age = FloatArray(SPARKS) { 9f }; private val life = FloatArray(SPARKS) { 1f }
        private var nextSpark = 0; private var owed = 0f; private var last = 0f
        private val dice = java.util.Random(7)
        /** It couldn't be woken: the ring dies away. */
        private var failedAt = 0f
        /** The slowest frames, for the log. */
        var frames = 0; private set
        var late = 0; private set

        init {
            setBackgroundColor(0xFF000000.toInt())
            BrandTiles.shape(Xbox.PKG)?.let { shape ->
                val size = (radius * 2).toInt(); val room = (44 * d).toInt()
                val path = android.graphics.Path(shape).apply { transform(Matrix().apply { setScale(size / 24f, size / 24f) }) }
                mark = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { Canvas(it).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1 }) }
                // Blurred at a quarter of the size: it's only a glow.
                val g = (size + room * 2) / 4
                glow = Bitmap.createBitmap(g, g, Bitmap.Config.ARGB_8888).also { b ->
                    Canvas(b).apply { scale(0.25f, 0.25f); translate(room.toFloat(), room.toFloat()) }
                        .drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE65AE664.toInt(); maskFilter = BlurMaskFilter(26 * d, BlurMaskFilter.Blur.NORMAL) })
                }
            }
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            box.set(-radius, -radius, radius, radius)
            burst.shader = RadialGradient(0f, 0f, 570 * d, intArrayOf(0xF2E1FFE1.toInt(), 0xB346C850.toInt(), 0x8008460E.toInt()), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
            haze.shader = RadialGradient(0f, 0f, 570 * d, intArrayOf(0x2446C850, 0x1A46C850, 0x0D08460E), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        }

        fun failed() { if (failedAt == 0f) failedAt = now(); invalidate() }
        private fun now() = (SystemClock.uptimeMillis() - start).toFloat()

        override fun onDraw(canvas: Canvas) {
            val t = now(); val step = if (last == 0f) 0f else t - last
            last = t; frames++; if (step > 34f) late++
            val h = script.hit
            canvas.save()
            canvas.translate(width / 2f, height / 2f - 20 * d)
            if (h == null || t < h) {
                val left = if (failedAt == 0f) 1f else 1 - ((t - failedAt) / 700f).coerceIn(0f, 1f)
                burn(canvas, t, min(step, 60f) / 1000f, left)
                canvas.restore()
                if (left > 0f) postInvalidateOnAnimation()
            } else {
                hit(canvas, (t - h) / 1000f)
                canvas.restore()
                if (t < h + 2_500f) postInvalidateOnAnimation()
            }
        }

        private fun burn(canvas: Canvas, t: Float, dt: Float, left: Float) {
            val p = script.ring(t)
            if (p <= 0f) return
            val pull = 1 - script.held(t); val s = 1 - 0.05f * pull
            val angle = -90f + p * 360f
            turn.setRotate(angle); hot.setLocalMatrix(turn)
            canvas.save(); canvas.scale(s, s)
            for ((i, q) in strokes.withIndex()) { q.alpha = (ALPHAS[i] * left).toInt(); q.shader = hot; canvas.drawArc(box, -90f, p * 360f, false, q) }
            val a = angle * PI.toFloat() / 180f; val hx = radius * cos(a); val hy = radius * sin(a)
            if (pull < 1f && left > 0f) {
                canvas.save(); canvas.translate(hx, hy); head.alpha = (255 * (1 - pull) * left).toInt()
                canvas.drawRect(-37 * d, -37 * d, 37 * d, 37 * d, head); canvas.restore()
            }
            canvas.restore()
            if (pull == 0f && failedAt == 0f) {
                owed += dt * 80
                while (owed >= 1f) {
                    owed -= 1f
                    val i = nextSpark; nextSpark = (nextSpark + 1) % SPARKS
                    val way = a - PI.toFloat() / 2 + (dice.nextFloat() - 0.5f) * 1.9f; val v = (52 + 142 * dice.nextFloat()) * d
                    sx[i] = hx; sy[i] = hy; vx[i] = cos(way) * v; vy[i] = sin(way) * v; age[i] = 0f; life[i] = 0.35f + 0.5f * dice.nextFloat()
                }
            }
            for (i in 0 until SPARKS) {
                if (age[i] >= life[i]) continue
                age[i] += dt; vy[i] += 225 * d * dt; sx[i] += vx[i] * dt; sy[i] += vy[i] * dt
                val k = (1 - age[i] / life[i]).coerceIn(0f, 1f)
                dot.color = ((k * 255 * left).toInt() shl 24) or ((170 + 85 * k).toInt() shl 16) or 0xFF00 or (150 + 90 * k).toInt()
                canvas.drawCircle(sx[i], sy[i], (0.6f + 1.1f * k) * d, dot)
            }
        }

        private fun hit(canvas: Canvas, a: Float) {
            val w = width.toFloat(); val hh = height.toFloat()
            canvas.drawRect(-w, -hh, w, hh, haze)
            val f = exp(-a / 0.22f)
            if (f > 0.01f) { burst.alpha = (255 * f).toInt(); canvas.drawRect(-w, -hh, w, hh, burst) }
            val v = exp(-a / 0.26f)
            if (v > 0.01f) { wave.alpha = (178 * v).toInt(); wave.strokeWidth = (4 + 20 * a) * d; canvas.drawCircle(0f, 0f, radius + a * 860 * d, wave) }
            val z = 1 + 0.10f * exp(-a / 0.13f) + 0.015f * min(a, 2.5f); val r = radius * z
            glow?.let { val g = (radius + 44 * d) * z; box2.set(-g, -g, g, g); canvas.drawBitmap(it, null, box2, soft) }
            mark?.let { box2.set(-r, -r, r, r); canvas.drawBitmap(it, null, box2, soft) }
        }
        private val box2 = RectF()

        private companion object {
            const val RADIUS = 112f
            const val STEPS = 48
            const val SPARKS = 90
            val ALPHAS = intArrayOf(13, 31, 90, 255)
            /** White hot where it's burning, cooling to green behind. [old]: how far back round the ring, 0 to 1. */
            fun shade(old: Float): Int {
                val k = exp(-old * 9); val b = 0.55f + 0.45f * k
                fun c(v: Float) = (v * b * 255).toInt().coerceIn(0, 255)
                return (255 shl 24) or (c(0.30f + 0.70f * k) shl 16) or (c(0.80f + 0.20f * k) shl 8) or c(0.34f + 0.60f * k)
            }
        }
    }
}
