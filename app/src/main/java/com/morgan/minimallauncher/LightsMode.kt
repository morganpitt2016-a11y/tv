package com.morgan.minimallauncher

import android.content.Context
import android.graphics.Color

/**
 * What the Philips lights are doing, chosen in the Control Centre (hold Home → Lights):
 *  - TV: they follow the picture during films and the wallpaper on the home screen (TV Colour Lights);
 *  - Colour: one colour you picked (a preset or the colour wheel) - films leave it alone;
 *  - Off: off, and films leave them off;
 *  - Room: My Room (the page on the Mac) has set them - films and the wallpaper leave them alone.
 */
object LightsMode {
    const val TV = "tv"
    const val COLOUR = "colour"
    const val OFF = "off"
    const val ROOM = "room"

    // ---------- Sleep timer ----------

    /** When the lights switch off by themselves (wall-clock ms), or null. */
    fun offAt(c: Context): Long? = Prefs.string(c, "lights_off_at")?.toLongOrNull()?.takeIf { it > System.currentTimeMillis() }

    /** Switch the lights off in [minutes] (0 cancels). Runs on the TV, so it needs the TV plugged in - not switched on. */
    fun setTimer(c: Context, minutes: Int) {
        val app = c.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
        val pi = android.app.PendingIntent.getBroadcast(app, 7101, android.content.Intent(app, LightsTimerReceiver::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        am.cancel(pi)
        if (minutes <= 0) { Prefs.setString(app, "lights_off_at", null); return }
        val inMs = minutes * 60_000L
        Prefs.setString(app, "lights_off_at", (System.currentTimeMillis() + inMs).toString())
        am.setWindow(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + inMs, 60_000L, pi)
    }

    private const val KEY = "lights_mode"

    /** The mode; before anyone chose one, TV if TV Colour Lights is on, otherwise off. */
    fun mode(c: Context): String = Prefs.string(c, KEY) ?: if (PhilipsLights.syncOn(c)) TV else OFF

    fun hue(c: Context) = Prefs.int(c, "lights_h", 30).coerceIn(0, 359)
    fun strength(c: Context) = Prefs.int(c, "lights_s", 60).coerceIn(0, 100)
    fun brightness(c: Context) = Prefs.int(c, "lights_v", 80).coerceIn(5, 100)

    /** Films, the home screen and the wallpaper may only drive the lights in TV mode. */
    fun followsTv(c: Context) = mode(c) == TV

    data class Preset(val name: String, val hue: Int, val strength: Int)
    val PRESETS = listOf(
        Preset("Warm White", 30, 45), Preset("Cool White", 210, 8), Preset("Amber", 38, 92), Preset("Red", 0, 100),
        Preset("Orange", 20, 100), Preset("Green", 120, 90), Preset("Teal", 175, 85), Preset("Blue", 222, 95),
        Preset("Purple", 275, 85), Preset("Pink", 322, 72),
    )

    /** The picked colour as the LEDs should show it: through the lights' calibration, at the chosen brightness. */
    fun rgb(c: Context, hue: Int = hue(c), strength: Int = strength(c), brightness: Int = brightness(c)): IntArray {
        val col = Color.HSVToColor(floatArrayOf(hue.toFloat(), strength / 100f, 1f))
        val wb = ColourEngine.wb
        val k = brightness / 100f * 255f
        return intArrayOf(
            (Color.red(col) / 255f * wb[0] * k).toInt().coerceIn(0, 255),
            (Color.green(col) / 255f * wb[1] * k).toInt().coerceIn(0, 255),
            (Color.blue(col) / 255f * wb[2] * k).toInt().coerceIn(0, 255),
        )
    }

    /**
     * Where the lights settle when a film closes in TV mode: a soft warm white. (Going "back to how they were" kept
     * whatever colour an earlier film had left up - the blue ceiling over the menus.)
     */
    fun afterFilm(c: Context): IntArray? = if (mode(c) == TV) rgb(c, 30, 45, 60) else null

    /** Name of the colour if it's a preset, otherwise "Custom". */
    fun colourName(c: Context): String =
        PRESETS.firstOrNull { it.hue == hue(c) && it.strength == strength(c) }?.name ?: "Custom"

    /** One line for the Control Centre tile. */
    fun summary(c: Context): String = when {
        PhilipsLights.room(c) == null -> "Not set up"
        RoomLights.isDown(c) -> "Off for Night Mode"
        else -> when (mode(c)) { TV -> "TV mode"; COLOUR -> colourName(c) + " · " + brightness(c) + "%"; ROOM -> "Set in My Room"; else -> "Off" }
    }

    /** Switch mode. TV turns TV Colour Lights on; Colour shows the picked colour; Off switches the lights off. */
    fun setMode(c: Context, m: String) {
        val app = c.applicationContext
        Prefs.setString(app, KEY, m)
        PhilipsLights.setSync(app, m == TV)
        PhilipsLights.handsOff = m != TV
        val night = RoomLights.isDown(app)
        // Chosen by hand, so it beats Night Mode; and lights switched off by hand stay off when Night Mode ends.
        if (m == TV || m == COLOUR) RoomLights.wake(app) else if (m == OFF) PhilipsLights.forgetLit(app)
        Diag.send(app, "lights", "lights set to $m" + if (night) " (Night Mode had them off)" else "")
        when (m) {
            COLOUR -> show(app)
            OFF -> switchOff(app)
            // A film that's playing, or the wallpaper, takes over at once; anywhere else, a soft white until one does.
            TV -> android.os.Handler(android.os.Looper.getMainLooper()).post {
                val film = PlayerActivity.onScreen?.get()
                val home = WallpaperLights.onHome
                if (home != null && Prefs.bool(app, "wallpaper_lights", true)) home()      // only set while Home is the page showing
                else if (film != null) film.lightsFollow()
                else afterFilm(app)?.let { show(app, it, follows = true) }
            }
        }
    }

    fun setColour(c: Context, hue: Int, strength: Int) {
        Prefs.setInt(c, "lights_h", hue.coerceIn(0, 359)); Prefs.setInt(c, "lights_s", strength.coerceIn(0, 100))
    }
    fun setBrightness(c: Context, v: Int) = Prefs.setInt(c, "lights_v", v.coerceIn(5, 100))

    /** Show the picked colour once (and leave the lights on it). */
    fun show(c: Context, col: IntArray = rgb(c), follows: Boolean = false) {
        val lights = PhilipsLights.room(c) ?: return
        if (RoomLights.isDown(c)) return
        val l = PhilipsLights.Link(lights, follows)
        l.begin()
        l.end(col)          // sent on the link's own thread after begin(), then hang up (colour() + hangUp() dropped it)
    }

    private fun switchOff(c: Context) {
        val lights = PhilipsLights.room(c) ?: return
        val l = PhilipsLights.Link(lights)
        l.begin()
        l.asleep = true
        l.end()
    }
}
