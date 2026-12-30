package com.morgan.minimallauncher

import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.HandlerThread

/**
 * The room becomes the cinema when a film starts in the launcher's player:
 *  - the Philips lights glide from how they were into the film's own colour (taken from its artwork) while the
 *    "Now Showing" card is up, then the picture takes over (TV Colour Lights) - or, with those off, a dim glow
 *    in the film's colour stays for the whole film;
 *  - notifications go quiet (Do Not Disturb) for the film;
 *  - when the credits roll the "house lights" come up slowly, warm, like a real cinema;
 *  - leaving puts the lights and notifications back exactly as they were.
 *
 * Settings › Philips Lights › Cinema Room (on by default once the lights are found).
 */
class CinemaRoom(private val app: Context, lights: PhilipsLights.Room) {
    companion object {
        /**
         * Do Not Disturb on (remembering how it was under [key]) or back as it was. Returns true if it was already on
         * before turning it on (so the caller shouldn't turn it off afterwards).
         */
        fun setDnd(c: android.content.Context, on: Boolean, key: String): Boolean {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (!nm.isNotificationPolicyAccessGranted) return true
            try {
                if (on) {
                    val now = nm.currentInterruptionFilter
                    Prefs.setInt(c, key, now)
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    return now != NotificationManager.INTERRUPTION_FILTER_ALL && now != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                } else {
                    val before = Prefs.int(c, key, NotificationManager.INTERRUPTION_FILTER_ALL)
                    nm.setInterruptionFilter(if (before == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) NotificationManager.INTERRUPTION_FILTER_ALL else before)
                }
            } catch (e: Exception) {}
            return false
        }

        fun enabled(c: Context) = PhilipsLights.room(c) != null && Prefs.bool(c, "cinema_room", true) && PhilipsLights.allowed(c) &&
            Prefs.string(c, "lights_mode").let { it == null || it == LightsMode.TV }      // a picked colour / Off: films leave the lights alone
        private val HOUSE = intArrayOf(255, 170, 95)      // warm white, as the LEDs show it
    }

    val link = PhilipsLights.Link(lights, follows = true) { Diag.send(app, "lights", it) }
    private val thread = HandlerThread("cinema-room").apply { start() }
    private val bg = Handler(thread.looper)
    private var cur = floatArrayOf(0f, 0f, 0f)
    /** The film's colour, full strength. */
    var palette = intArrayOf(255, 140, 70)
        private set
    private var dndWasOn = false
    @Volatile private var ended = false

    /** Before the picture: lights glide into the film's colour; notifications go quiet. */
    fun begin(artwork: Bitmap?) {
        link.begin()
        artwork?.let { palette = ColourEngine.dominant(it) }
        // Tagged "fade" so the film's own lights can cancel it when they take over (it used to keep fading underneath).
        bg.postAtTime({
            // Start from how the lights were (read by begin() on the link's own thread a moment ago).
            link.before?.let { cur = floatArrayOf(it[0].toFloat(), it[1].toFloat(), it[2].toFloat()) }
            fadeTo(scaled(palette, 0.45f), 3000)
        }, "fade", android.os.SystemClock.uptimeMillis() + 500)
        dndWasOn = setDnd(app, true, "film_dnd_before")
    }

    /** TV Colour Lights off: a dim glow in the film's colour for the whole film. */
    fun hold() = bg.post { fadeTo(scaled(palette, 0.22f), 2500) }

    /** The credits: house lights up, slowly. */
    fun houseLights() = bg.post { fromNow(); fadeTo(scaled(HOUSE, 0.75f), 20_000) }

    /** Following the picture moved the lights since we last did: glide from there, not in a jump from an old colour. */
    private fun fromNow() { link.now?.let { cur = floatArrayOf(it[0].toFloat(), it[1].toFloat(), it[2].toFloat()) } }

    /** Nodded off: fade to dark over a minute; the lights switch off when the film closes. */
    fun sleep() { link.asleep = true; bg.post { fromNow(); fadeTo(intArrayOf(0, 0, 0), 60_000) } }

    /** Leaving: lights and notifications back as they were. */
    fun end() {
        if (ended) return
        ended = true
        bg.removeCallbacksAndMessages(null)
        link.end(LightsMode.afterFilm(app))
        if (!dndWasOn) setDnd(app, false, "film_dnd_before")
        thread.quitSafely()
    }

    // The palette is a screen colour; the lights get it through the same maths (white balance, LED curve) as the film.
    private fun scaled(c: IntArray, k: Float) = ColourEngine.toLed(c, k)

    /** A smooth glide to [to] over [ms], ~30 steps a second, eased in and out. */
    private fun fadeTo(to: IntArray, ms: Long) {
        bg.removeCallbacksAndMessages("fade")
        val from = cur.copyOf()
        val start = android.os.SystemClock.uptimeMillis()
        val step = object : Runnable {
            override fun run() {
                if (ended) return
                val t = ((android.os.SystemClock.uptimeMillis() - start) / ms.toFloat()).coerceIn(0f, 1f)
                val e = t * t * (3 - 2 * t)                    // smoothstep
                for (i in 0..2) cur[i] = from[i] + (to[i] - from[i]) * e
                link.colour(cur[0].toInt(), cur[1].toInt(), cur[2].toInt())
                if (t < 1f) bg.postAtTime(this, "fade", android.os.SystemClock.uptimeMillis() + 33)
            }
        }
        bg.postAtTime(step, "fade", android.os.SystemClock.uptimeMillis())
    }

    /** Where the lights are now (for TV Colour Lights to carry on from, without a dip to black). */
    fun current(): IntArray = intArrayOf(cur[0].toInt(), cur[1].toInt(), cur[2].toInt())

    /** Stop any glide (TV Colour Lights takes over the same connection). */
    fun handOver() = bg.removeCallbacksAndMessages("fade")
}
