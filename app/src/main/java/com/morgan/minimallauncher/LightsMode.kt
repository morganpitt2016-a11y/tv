package com.morgan.minimallauncher

import android.content.Context
import android.graphics.Color

/**
 * What the Magic Hue lights are doing, chosen in the Control Centre (hold Home → Lights):
 *  - TV: they follow the picture during films and the wallpaper on the home screen (TV Colour Lights);
 *  - Colour: one colour you picked (a preset or the colour wheel) - films leave it alone;
 *  - Off: off, and films leave them off.
 */
object LightsMode {
    const val TV = "tv"
    const val COLOUR = "colour"
    const val OFF = "off"
    const val EFFECT = "effect"

    /** The light box's own effects (they run on the box, so they carry on with the TV off). */
    data class Effect(val key: String, val name: String)
    val EFFECTS = listOf(Effect("rainbow", "Rainbow"), Effect("jump", "Colour Jump"), Effect("pulse", "Pulse"), Effect("party", "Party"))
    fun effect(c: Context) = Prefs.string(c, "lights_effect") ?: "rainbow"
    fun effectName(c: Context) = EFFECTS.firstOrNull { it.key == effect(c) }?.name ?: "Effect"

    /** Start an effect. Pulse breathes in the colour you picked (the nearest the box has). */
    fun playEffect(c: Context, key: String) {
        val app = c.applicationContext
        Prefs.setString(app, "lights_effect", key)
        Prefs.setString(app, KEY, EFFECT)
        MagicHue.setSync(app, false)
        val ip = MagicHue.ip(app) ?: return
        if (RoomLights.isDown(app)) return
        val (mode, speed) = when (key) {
            "jump" -> 0x38 to 18
            "party" -> 0x30 to 6
            "pulse" -> pulseFor(hue(app), strength(app)) to 12
            else -> 0x25 to 22               // rainbow: a slow fade through every colour
        }
        val l = MagicHue.Link(ip)
        l.begin()
        l.pattern(mode, speed)
        l.hangUp()
    }

    /** The box's breathing effects come in seven colours: the nearest to the picked one. */
    private fun pulseFor(hue: Int, strength: Int): Int {
        if (strength < 25) return 0x2C                                    // white
        val stops = listOf(0 to 0x26, 60 to 0x29, 120 to 0x27, 180 to 0x2A, 240 to 0x28, 300 to 0x2B, 360 to 0x26)
        return stops.minByOrNull { kotlin.math.abs(it.first - hue) }!!.second
    }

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
    fun mode(c: Context): String = Prefs.string(c, KEY) ?: if (MagicHue.syncOn(c)) TV else OFF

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
        MagicHue.ip(c) == null -> "Not set up"
        RoomLights.isDown(c) -> "Off for Cinema/Night"
        else -> when (mode(c)) { TV -> "TV mode"; COLOUR -> colourName(c) + " · " + brightness(c) + "%"; EFFECT -> effectName(c); else -> "Off" }
    }

    /** Switch mode. TV turns TV Colour Lights on; Colour shows the picked colour; Off switches the lights off. */
    fun setMode(c: Context, m: String) {
        val app = c.applicationContext
        Prefs.setString(app, KEY, m)
        MagicHue.setSync(app, m == TV)
        when (m) {
            COLOUR -> show(app)
            OFF -> switchOff(app)
            TV -> afterFilm(app)?.let { show(app, it) }        // ends any effect; films take over from this soft white
        }
    }

    fun setColour(c: Context, hue: Int, strength: Int) {
        Prefs.setInt(c, "lights_h", hue.coerceIn(0, 359)); Prefs.setInt(c, "lights_s", strength.coerceIn(0, 100))
    }
    fun setBrightness(c: Context, v: Int) = Prefs.setInt(c, "lights_v", v.coerceIn(5, 100))

    /** Show the picked colour once (and leave the lights on it). */
    fun show(c: Context, col: IntArray = rgb(c)) {
        val ip = MagicHue.ip(c) ?: return
        if (RoomLights.isDown(c)) return
        val l = MagicHue.Link(ip)
        l.begin()
        l.end(col)          // sent on the link's own thread after begin(), then hang up (colour() + hangUp() dropped it)
    }

    private fun switchOff(c: Context) {
        val ip = MagicHue.ip(c) ?: return
        val l = MagicHue.Link(ip)
        l.begin(powerOn = false)
        l.asleep = true
        l.end()
    }
}
