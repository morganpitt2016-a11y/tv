package com.morgan.minimallauncher

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat

/**
 * Google TV has no setting to change the home app, and its Home button
 * always opens the stock Google TV launcher. This accessibility service
 * (the same approach launchers like Projectivy use) watches for the stock
 * home screen coming to the front - at power-on, after pressing Home, or
 * when leaving an app - and immediately opens Minimal Launcher instead.
 *
 * It only reads which app's window is in front (no screen content), and
 * does nothing while "Open automatically" is switched off in Settings.
 */
class HomeRedirectService : AccessibilityService() {

    private var detector: HomeDetector? = null
    private var lastLaunch = 0L
    private var keepAliveWindow: View? = null

    /** "Screen on" is only announced to running apps, so listen from here. */
    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON && AutoLaunch.onWake(context)) {
                RedirectDiag.event(context, "wake")
                lastLaunch = 0L // always act on a wake-up, even right after another switch
                openLauncher()
                // tvOS 26: choose your profile on wake (when more than one person uses the TV).
                if (Prefs.bool(context, "who_on_wake", true) && ProfileManager.getProfiles(context).size > 1) {
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        try { context.startActivity(Intent(context, WhoActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                    }, 700)
                }
            }
        }
    }
    private var wakeReceiverRegistered = false

    override fun onServiceConnected() {
        instance = this
        detector = HomeDetector(this).also { RedirectDiag.watching(this, it.describe()) }
        addKeepAliveWindow()
        setNightDim(NightDim.isOn(this))
        mainHandler.removeCallbacks(minder); mainHandler.postDelayed(minder, 5_000)
        RedirectDiag.connected(this, keepAliveWindow != null)
        if (!wakeReceiverRegistered) {
            ContextCompat.registerReceiver(
                this, wakeReceiver, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED
            )
            wakeReceiverRegistered = true
        }
        // Covers power-on: the service starts shortly after boot. Only then -
        // the service also (re)connects when it's switched on in Settings,
        // and jumping to the launcher at that moment yanks you out of the
        // accessibility screen.
        if (AutoLaunch.onBoot(this) && SystemClock.elapsedRealtime() < 3 * 60_000L) {
            RedirectDiag.event(this, "boot")
            openLauncher()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString().orEmpty()
        // The remote's black Assistant button goes straight to Google (it never arrives as a key press), so when
        // Google Assistant's panel opens, ours takes its place - unless our own listener just asked Google to hear
        // you (it uses Google's speech recogniser), or voice has been switched back to Google in Settings.
        if (pkg == ASSISTANT && Prefs.bool(this, "voice_launcher", true) && !(TiviTuner.busy || TiviTuner.covering) &&
            android.os.SystemClock.uptimeMillis() - VoiceActivity.listeningSince > 20_000) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastAssistantTakeover > 3000) {
                lastAssistantTakeover = now
                Diag.send(this, "voice", "Assistant button: ${cls.substringAfterLast('.')} → our voice")
                performGlobalAction(GLOBAL_ACTION_BACK)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    try { startActivity(Intent(this, VoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                }, 250)
            }
            return
        }
        if (!AutoLaunch.isEnabled(this)) return
        RedirectDiag.seen(this, "$pkg/${cls.substringAfterLast('.')}")
        if (detector?.isHomeScreen(pkg, cls) == true) openLauncher()
    }

    override fun onInterrupt() = Unit

    private var lastAssistantTakeover = 0L
    private var lastKeyLog = 0L
    private val VOICE_KEYS = listOf(android.view.KeyEvent.KEYCODE_SEARCH, android.view.KeyEvent.KEYCODE_ASSIST, android.view.KeyEvent.KEYCODE_VOICE_ASSIST)
    private val ASSISTANT = "com.google.android.katniss"

    /**
     * Back while watching a channel that Live TV opened in TiviMate: go back to
     * the Watch guide instead of TiviMate's own menus. Every other key, and Back
     * anywhere else (including TiviMate's lists), passes straight through.
     */
    override fun onKeyEvent(event: android.view.KeyEvent): Boolean {
        // The tuner's own presses (sent by Android for this service) always go through.
        if (event.deviceId == android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) return false
        // Hold Home: the launcher's Control Centre (a quick press still goes Home).
        if (event.keyCode == android.view.KeyEvent.KEYCODE_HOME && !(TiviTuner.busy || TiviTuner.covering)) return homeKey(event)
        // The remote's mic button: the launcher's own voice control (unless switched back to Google in Settings).
        if (event.keyCode in VOICE_KEYS && event.action == android.view.KeyEvent.ACTION_DOWN) {
            val t = android.os.SystemClock.uptimeMillis()
            if (t - lastKeyLog > 5000) { lastKeyLog = t; Diag.send(this, "voice", "button reached the launcher: ${android.view.KeyEvent.keyCodeToString(event.keyCode)} in ${rootInActiveWindow?.packageName}") }
        }
        if (event.keyCode in listOf(android.view.KeyEvent.KEYCODE_SEARCH, android.view.KeyEvent.KEYCODE_ASSIST, android.view.KeyEvent.KEYCODE_VOICE_ASSIST) &&
            Prefs.bool(this, "voice_launcher", true) && !(TiviTuner.busy || TiviTuner.covering)) {
            if (event.action == android.view.KeyEvent.ACTION_UP) {
                try { startActivity(Intent(this, VoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
            return true
        }
        // While a channel is being found, the remote is held back so a stray press can't
        // send TiviMate somewhere else. Back stops the search and returns to the guide.
        if (TiviTuner.busy || TiviTuner.covering) {
            if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                TiviTuner.cancel()
                TiviTuner.hideCover()
                leaveTiviMate()
            }
            return true
        }
        if (event.keyCode != android.view.KeyEvent.KEYCODE_BACK) return false
        val front = rootInActiveWindow?.packageName?.toString()
        if (front != LiveGuide.TIVIMATE) {
            if (front != null && front != packageName) { TiviTuner.returnToGuide = false; TiviTuner.returnToWatch = false }
            return false
        }
        // TiviMate's own menus and lists keep their Back; only the full-screen picture is taken over.
        if (!TiviTuner.isWatchingFullScreen(this)) return false
        if (event.action == android.view.KeyEvent.ACTION_UP) leaveTiviMate()
        return true
    }

    /**
     * Back while watching in TiviMate: out of TiviMate - to the Watch screen you came
     * from (the TV guide, or the film/show page), otherwise to the home screen.
     */
    private fun leaveTiviMate() {
        val live = TiviTuner.returnToGuide
        val watch = TiviTuner.returnToWatch
        TiviTuner.returnToGuide = false
        TiviTuner.returnToWatch = false
        try {
            if (live || watch) {
                val i = Intent(this, WatchActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                if (live) i.putExtra(WatchActivity.EXTRA_TAB, "live")
                startActivity(i)
            } else {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
        } catch (e: Exception) { performGlobalAction(GLOBAL_ACTION_HOME) }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        mainHandler.removeCallbacksAndMessages(null)        // the 30 s reminder loop and the long-press timer
        if (wakeReceiverRegistered) {
            try { unregisterReceiver(wakeReceiver) } catch (_: Exception) {}
            wakeReceiverRegistered = false
        }
        keepAliveWindow?.let {
            try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } catch (_: Exception) {}
        }
        keepAliveWindow = null
        dimView?.let { try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } catch (_: Exception) {} }
        dimView = null
        super.onDestroy()
    }

    /**
     * Android only lets an app open a screen from the background if it
     * already has a visible window. Accessibility services may add
     * overlay windows without extra permissions, so keep an invisible
     * 1x1 pixel one (it can't be seen, focused or touched).
     */
    private fun addKeepAliveWindow() {
        if (keepAliveWindow != null) return
        val view = View(this)
        val params = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(view, params)
            keepAliveWindow = view
        } catch (e: Exception) {
            RedirectDiag.error(this, "overlay: ${e.javaClass.simpleName}")
        }
    }

    private fun openLauncher() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunch < 1500) return // avoid bouncing on repeated events
        lastLaunch = now
        RedirectDiag.attempted(this)
        try {
            AutoLaunch.open(this)
        } catch (e: Exception) {
            RedirectDiag.error(this, "launch: ${e.javaClass.simpleName}: ${e.message}")
        }
    }


    // ---------- Hold Home for the Control Centre ----------

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var homeHeld = false
    private val homeLong = Runnable {
        homeHeld = true
        try {
            startActivity(Intent(this, ControlCentreActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (e: Exception) { RedirectDiag.error(this, "control centre: ${e.javaClass.simpleName}") }
    }

    private fun homeKey(event: android.view.KeyEvent): Boolean {
        when (event.action) {
            android.view.KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                homeHeld = false
                mainHandler.removeCallbacks(homeLong)
                mainHandler.postDelayed(homeLong, 550)
            }
            android.view.KeyEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(homeLong)
                if (!homeHeld) {
                    // Straight to our home screen (not via Google's, which flashed up first), with anything playing stopped at once.
                    PlayerActivity.pauseForHome()
                    if (AutoLaunch.isEnabled(this)) {
                        try { lastLaunch = SystemClock.elapsedRealtime(); AutoLaunch.open(this) } catch (_: Exception) { performGlobalAction(GLOBAL_ACTION_HOME) }
                    } else performGlobalAction(GLOBAL_ACTION_HOME)
                }
                homeHeld = false
            }
        }
        return true
    }

    // ---------- Reminders and the nightly check ----------

    private val minder = object : Runnable {
        override fun run() {
            try { Reminders.tick(this@HomeRedirectService) } catch (_: Exception) {}
            try { Health.nightly(this@HomeRedirectService) } catch (_: Exception) {}
            try { Sync.tick(this@HomeRedirectService) } catch (_: Exception) {}
            try { freshen() } catch (_: Exception) {}
            try { Fleet.checkin(this@HomeRedirectService) } catch (_: Exception) {}
            try { LiveScores.tick(this@HomeRedirectService) { cards, events -> scoreboard.render(cards, events) } } catch (_: Exception) {}
            mainHandler.postDelayed(this, 30_000)
        }
    }

    private var lastFreshen = 0L
    /** Once an hour (never while something is playing): new films and shows arrive before anyone opens Watch. */
    private fun freshen() {
        val now = System.currentTimeMillis()
        if (now - lastFreshen < 60 * 60_000L || Updater.busy(this)) return
        lastFreshen = now
        WatchCatalog.refreshHome(this)
        Thread { try { Xtream.vod(this); Xtream.series(this); NewEpisodes.check(this); DodgyAlerts.check(this) } catch (_: Exception) {} }.start()
    }

    // ---------- Live score in the corner ----------

    private var scoreView: android.widget.TextView? = null
    private val scoreboard by lazy { ScoreOverlay(this) }

    fun showScore(line: String?, goal: Boolean) {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        if (line == null) {
            scoreView?.let { v -> v.animate().alpha(0f).setDuration(400).withEndAction { try { wm.removeView(v) } catch (_: Exception) {} }.start() }
            scoreView = null
            return
        }
        val v = scoreView ?: GlassUi.text(this, "", 15f, R.font.inter_semibold).apply {
            background = GlassUi.panel(context, 14f, 0x50).let { android.graphics.drawable.LayerDrawable(arrayOf(
                android.graphics.drawable.GradientDrawable().apply { cornerRadius = GlassUi.dp(context, 14f).toFloat(); setColor(0xCC111114.toInt()) }, it)) }
            setPadding(GlassUi.dp(context, 16f), GlassUi.dp(context, 9f), GlassUi.dp(context, 16f), GlassUi.dp(context, 9f))
            alpha = 0f
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.END; x = GlassUi.dp(context, 28f); y = GlassUi.dp(context, 22f) }
            try { wm.addView(this, params); scoreView = this } catch (e: Exception) { return }
        }
        v.text = if (goal) "SCORE!\n$line" else line
        v.animate().alpha(1f).setDuration(400).start()
        if (goal) { v.scaleX = 1.15f; v.scaleY = 1.15f; v.animate().scaleX(1f).scaleY(1f).setDuration(900).start()
            mainHandler.postDelayed({ scoreView?.text = line }, 12_000) }
    }

    // ---------- Night mode across the whole screen ----------

    private var dimView: View? = null

    fun setNightDim(on: Boolean) {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val target = NightDim.level(this) / 100f
        // Already on: just glide to the new darkness.
        if (on && dimView != null) { dimView?.animate()?.alpha(target)?.setDuration(250)?.start(); return }
        if (on && dimView == null) {
            // Near-neutral dark with only a whisper of warmth: dims without turning the picture orange (the old amber
            // tint did, at the darker levels).
            val v = View(this).apply { setBackgroundColor(0xFF060403.toInt()); alpha = 0f }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            try { wm.addView(v, params); dimView = v; v.animate().alpha(target).setDuration(600).start() }
            catch (e: Exception) { RedirectDiag.error(this, "night: ${e.javaClass.simpleName}") }
        } else if (!on) {
            dimView?.let { v -> v.animate().alpha(0f).setDuration(500).withEndAction { try { wm.removeView(v) } catch (_: Exception) {} }.start() }
            dimView = null
        }
    }

    // ---------- iPhone remote ----------

    /** Presses a remote button anywhere on the TV (Android 13+ for the arrows). */
    fun press(key: String): Boolean {
        val action = when (key) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            else -> if (android.os.Build.VERSION.SDK_INT >= 33) when (key) {
                "up" -> GLOBAL_ACTION_DPAD_UP
                "down" -> GLOBAL_ACTION_DPAD_DOWN
                "left" -> GLOBAL_ACTION_DPAD_LEFT
                "right" -> GLOBAL_ACTION_DPAD_RIGHT
                "select" -> GLOBAL_ACTION_DPAD_CENTER
                else -> return false
            } else return false
        }
        return performGlobalAction(action)
    }

    /** A text map of what is on screen: each visible item's words and position, with anything that spills outside its parent or the screen marked CLIPPED. */
    fun uiSummary(): String {
        val dm = resources.displayMetrics
        val screen = android.graphics.Rect(0, 0, dm.widthPixels, dm.heightPixels)
        val lines = ArrayList<String>()
        val roots = try { windows.mapNotNull { it.root } } catch (e: Exception) { emptyList() }.ifEmpty { listOfNotNull(rootInActiveWindow) }
        for (root in roots) {
            lines += "[${root.packageName}]  (screen ${dm.widthPixels}x${dm.heightPixels}, ${"%.1f".format(dm.density)}x)"
            fun walk(n: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
                if (lines.size > 160 || depth > 40) return
                val t = (n.text ?: n.contentDescription)?.toString()?.replace('\n', ' ')?.trim().orEmpty()
                if (n.isVisibleToUser && (t.isNotEmpty() || n.isClickable)) {
                    val b = android.graphics.Rect(); n.getBoundsInScreen(b)
                    val pb = android.graphics.Rect(); n.parent?.getBoundsInScreen(pb)
                    val spill = !screen.contains(b) || (n.parent != null && !pb.isEmpty && (b.left < pb.left - 2 || b.right > pb.right + 2 || b.top < pb.top - 2 || b.bottom > pb.bottom + 2))
                    val flags = buildString { if (n.isFocused) append("FOCUS "); if (n.isClickable) append("click "); if (spill) append("CLIPPED?") }
                    lines += "  ".repeat(minOf(depth, 6)) + "${t.take(48).ifEmpty { n.className?.toString()?.substringAfterLast('.').orEmpty() }}  [${b.left},${b.top} ${b.width()}x${b.height()}] $flags".trimEnd()
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
            }
            walk(root, 0)
        }
        return lines.joinToString("\n")
    }

    /** The TV is waiting for text (a search box, a key, a password field has focus) - the phone offers its keyboard. */
    fun typingWanted(): Pair<Boolean, String> = try {
        val node = rootInActiveWindow?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
        if (node != null && node.isEditable) true to (node.hintText?.toString() ?: node.contentDescription?.toString() ?: "") else false to ""
    } catch (e: Exception) { false to "" }

    /** Types into the text box that has focus, in any app. */
    fun type(text: String, replace: Boolean): Boolean {
        val node = rootInActiveWindow?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val current = if (replace) "" else node.text?.toString().orEmpty().takeUnless { node.isShowingHintText }.orEmpty()
        val args = android.os.Bundle().apply {
            putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, current + text)
        }
        return node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Every other installed home app, minus setup wizards and fallbacks. */
    companion object {
        @Volatile var instance: HomeRedirectService? = null

        fun isServiceEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val me = ComponentName(context, HomeRedirectService::class.java)
            return enabled.split(':').any {
                ComponentName.unflattenFromString(it) == me
            }
        }
    }
}

/** The "Open automatically" preference (on by default once the service is enabled). */
object AutoLaunch {
    private const val PREFS = "launcher_settings"
    private const val KEY = "auto_launch"

    fun isEnabled(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }

    /** Open the launcher when the TV finishes starting up. */
    fun onBoot(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on_boot", true)

    fun setOnBoot(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on_boot", on).apply()

    /** Open the launcher when the TV wakes from sleep, whatever was open before. */
    fun onWake(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on_wake", true)

    fun setOnWake(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on_wake", on).apply()

    /** Bring the launcher to the front; used by the service and the boot receiver. */
    fun open(context: Context) {
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        )
    }
}

/**
 * What the auto-open service has seen and done, shown in Settings so a
 * problem can be diagnosed from a photo of the screen.
 */
object RedirectDiag {
    private const val PREFS = "redirect_diag"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun now() = System.currentTimeMillis()

    fun connected(c: Context, overlayOk: Boolean) =
        prefs(c).edit().putLong("connected", now()).putBoolean("overlay", overlayOk).apply()

    fun seen(c: Context, pkg: String) {
        val recent = (prefs(c).getString("seen", "") ?: "").split(",").filter { it.isNotBlank() && it != pkg }
        prefs(c).edit().putString("seen", (listOf(pkg) + recent).take(4).joinToString(",")).apply()
    }

    fun attempted(c: Context) = prefs(c).edit().putLong("attempt", now()).apply()
    fun watching(c: Context, what: String) = prefs(c).edit().putString("watching", what).apply()

    /** e.g. "boot" or "wake", shown with its time. */
    fun event(c: Context, name: String) = prefs(c).edit().putLong("event_$name", now()).apply()
    fun launcherShown(c: Context) = prefs(c).edit().putLong("shown", now()).apply()
    fun error(c: Context, msg: String) = prefs(c).edit().putString("error", msg).apply()

    fun summary(c: Context): String {
        val p = prefs(c)
        fun time(key: String) = p.getLong(key, 0L).let { if (it == 0L) "never" else DateFormat.format("HH:mm:ss", it).toString() }
        val attempt = p.getLong("attempt", 0L)
        val shown = p.getLong("shown", 0L)
        val result = when {
            attempt == 0L -> "no attempt yet"
            shown >= attempt && shown - attempt < 5000 -> "launcher opened"
            else -> "launcher did NOT open"
        }
        return buildString {
            append("Service started: ").append(time("connected"))
            append(if (p.getBoolean("overlay", false)) " (overlay ok)" else " (overlay missing)").append('\n')
            append("Watching for: ").append(p.getString("watching", "").orEmpty().ifBlank { "nothing found" }).append('\n')
            append("Recent screens: ").append(p.getString("seen", "").orEmpty().ifBlank { "none" }).append('\n')
            append("Last switch: ").append(time("attempt")).append(" → ").append(result).append('\n')
            append("Last power-on: ").append(time("event_boot")).append("   Last wake: ").append(time("event_wake"))
            p.getString("error", null)?.let { append('\n').append("Error: ").append(it) }
        }
    }
}
