package com.morgan.minimallauncher

import android.content.Context
import org.json.JSONObject

/**
 * Lights Down, for Night Mode: the Philips lights switch off and the Govee strip behind the TV
 * drops to its lowest glow. They come back as they were when it goes off.
 * (Settings › Philips Lights › Lights Down at Night turns this off.)
 */
object RoomLights {
    private const val DOWN = "lights_down"
    private const val GOVEE = "lights_down_govee"

    fun isDown(c: Context) = Prefs.bool(c, DOWN, false)

    /** Night Mode came on. */
    fun down(c: Context) {
        val app = c.applicationContext
        if (!Prefs.cinemaLights(app) || isDown(app)) return
        Prefs.setBool(app, DOWN, true)
        PhilipsLights.switchOff(app)
        GoveeHelper.listDevices(app) { devices, _ ->
            val on = devices?.filter { it.isOn }.orEmpty()
            if (on.isEmpty()) return@listDevices
            Thread {
                val saved = JSONObject()
                for (d in on) {
                    saved.put(d.deviceId, GoveeHelper.readBrightness(app, d) ?: 100)
                    GoveeHelper.setBrightness(app, d, 2)          // as low as it goes and still on: just a glow
                }
                Prefs.setString(app, GOVEE, saved.toString())
            }.start()
        }
    }

    /** Night Mode went off: back up. */
    fun up(c: Context) {
        val app = c.applicationContext
        if (!isDown(app) || NightDim.isOn(app)) return
        Prefs.setBool(app, DOWN, false)
        PhilipsLights.switchBackOn(app)
        glowBack(app)
    }

    /**
     * Someone chose TV Mode or a colour while Night Mode had the lights off: their choice wins. The screen stays dimmed.
     * (Choosing used to do nothing at all until Night Mode ended.)
     */
    fun wake(c: Context) {
        val app = c.applicationContext
        if (!isDown(app)) return
        Prefs.setBool(app, DOWN, false)
        PhilipsLights.forgetLit(app)          // they show what was chosen, not what they had before
        glowBack(app)
    }

    /** The Govee strip, back to the brightness it had. */
    private fun glowBack(app: Context) {
        val saved = try { JSONObject(Prefs.string(app, GOVEE) ?: return) } catch (e: Exception) { return }
        Prefs.setString(app, GOVEE, null)
        GoveeHelper.listDevices(app) { devices, _ ->
            val back = devices?.filter { saved.has(it.deviceId) }.orEmpty()
            Thread { for (d in back) GoveeHelper.setBrightness(app, d, saved.optInt(d.deviceId, 100)) }.start()
        }
    }
}
