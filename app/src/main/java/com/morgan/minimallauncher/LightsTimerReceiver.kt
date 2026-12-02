package com.morgan.minimallauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** The Lights sleep timer going off: the lights switch off. */
class LightsTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        Prefs.setString(app, "lights_off_at", null)
        Diag.send(app, "lights", "sleep timer: lights off")
        LightsMode.setMode(app, LightsMode.OFF)
    }
}
