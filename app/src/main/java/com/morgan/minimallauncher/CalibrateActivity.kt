package com.morgan.minimallauncher

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.widget.FrameLayout

/**
 * Lights Calibration: the screen shows pure white and the lights show their white beside it. Left / Right make the
 * lights warmer or cooler, Up / Down move them greener or pinker, until the wall matches the screen; OK saves it.
 * (Like Philips' "wall colour" setting: the paint behind the TV and the bulbs themselves both tint the light.)
 */
class CalibrateActivity : Activity() {
    private var link: PhilipsLights.Link? = null
    private val wb = ColourEngine.wb.copyOf()
    private lateinit var hint: android.widget.TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        hint = GlassUi.text(this, "", 15f, R.font.inter_medium, 0xFF1C1C1E.toInt()).apply { gravity = Gravity.CENTER }
        root.addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (40 * resources.displayMetrics.density).toInt() })
        setContentView(root)
        val lights = PhilipsLights.room(this)
        if (lights == null) { GlassUi.toast(this, "Find your lights first (Settings › Philips Lights)"); finish(); return }
        link = PhilipsLights.Link(lights).also { it.begin() }
        show()
    }

    private fun show() {
        hint.text = "Make the lights' white match the screen's white  (red ${(wb[0] * 100).toInt()} · green ${(wb[1] * 100).toInt()} · blue ${(wb[2] * 100).toInt()})\n◀ warmer   ▶ cooler   ▲ greener   ▼ pinker   ·   OK to save   ·   Back to cancel   ·   Menu: reset"
        val k = 0.7f * 255f
        link?.colour((k * wb[0]).toInt().coerceIn(0, 255), (k * wb[1]).toInt().coerceIn(0, 255), (k * wb[2]).toInt().coerceIn(0, 255))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { wb[2] -= 0.03f; wb[0] += 0.015f }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { wb[2] += 0.03f; wb[0] -= 0.015f }
            KeyEvent.KEYCODE_DPAD_UP -> wb[1] += 0.02f
            KeyEvent.KEYCODE_DPAD_DOWN -> wb[1] -= 0.02f
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> { wb[0] = 1f; wb[1] = 1f; wb[2] = 1f }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                ColourEngine.saveWb(this, wb); GlassUi.toast(this, "Lights calibrated"); finish(); return true
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        // Keep the strongest colour at full so the white stays as bright as it can be.
        // Small steps within what can still look white: red 70-100 %, green 60-100 %, blue 45-100 %.
        wb[0] = wb[0].coerceIn(0.7f, 1f); wb[1] = wb[1].coerceIn(0.6f, 1f); wb[2] = wb[2].coerceIn(0.45f, 1f)
        show()
        return true
    }

    override fun onDestroy() { link?.end(); link = null; super.onDestroy() }
}
