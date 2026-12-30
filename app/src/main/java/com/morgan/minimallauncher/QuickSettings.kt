package com.morgan.minimallauncher

import android.app.ActivityManager
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import com.morgan.minimallauncher.GlassUi.dp

/**
 * The Control Centre: a dark glass panel that slides in from the right, Apple TV style. Who's watching along the top,
 * the weather and music, tiles for the lights, night mode, sleep timer, sound and the rest, then a line of round
 * buttons whose name shows underneath as you move along. Back closes it.
 */
class QuickSettings(private val activity: AppCompatActivity, private val host: Host) {

    interface Host {
        fun isNightMode(): Boolean
        fun setNightMode(on: Boolean)
        fun nextWallpaper()
        fun lights(): List<GoveeHelper.Device>
        fun toggleLight(device: GoveeHelper.Device, done: () -> Unit)
        /** Someone else was picked at the top of the panel. */
        fun profileChanged() {}
    }

    // Weather, what's next in the calendar, what the other TV is watching, and the music - all moved here from the home screen.
    private val news = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val music = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
    private val widgets by lazy { HomeWidgets(activity, news, music) }

    private val c: Context = activity
    private lateinit var dialog: Dialog
    /** Called when the panel closes (the Control Centre opened over other apps finishes then). */
    var onClose: (() -> Unit)? = null
    private lateinit var panel: LinearLayout

    fun show() {
        dialog = Dialog(c, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        val root = FrameLayout(c).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x00000000, 0x59000000, 0xA6000000.toInt())
            )
            alpha = 0f
        }
        panel = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false; clipToPadding = false             // the tile you're on grows a little past its row
            setPadding(dp(c, 16f), dp(c, 18f), dp(c, 16f), dp(c, 12f))
        }
        // The glass stays put with its round corners; what's on it scrolls inside, fading out at the edges.
        val scroll = ScrollView(c).apply {
            isVerticalScrollBarEnabled = false
            background = GlassUi.panel(c, 28f, 0x58)
            elevation = dp(c, 30f).toFloat()
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(c, 28f).toFloat())
            }
            clipToOutline = true
            isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(c, 26f))
            addView(panel)
        }
        // The weather and music turn up a moment later and push everything down: keep the tile you're on in view.
        panel.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) panel.post {
                panel.findFocus()?.let { it.requestRectangleOnScreen(android.graphics.Rect(0, -dp(c, 14f), it.width, it.height + dp(c, 26f)), true) }
            }
        }
        root.addView(scroll, FrameLayout.LayoutParams(dp(c, 344f), -2, Gravity.END or Gravity.TOP).apply {
            setMargins(0, dp(c, 18f), dp(c, 18f), dp(c, 18f))
        })
        build()

        dialog.setContentView(root)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.show()
        UiSounds.attach(dialog)
        GlassUi.blurBehind(activity, true)
        widgets.start()
        dialog.setOnDismissListener { widgets.stop(); live?.end(); live = null; GlassUi.blurBehind(activity, false); onClose?.invoke() }

        scroll.translationX = dp(c, 120f).toFloat()
        val ease = DecelerateInterpolator(2.2f)
        root.animate().alpha(1f).setDuration(260).setInterpolator(ease).start()
        scroll.animate().translationX(0f).setDuration(320).setInterpolator(ease).start()
        firstFocus?.requestFocus()
    }

    private var firstFocus: View? = null

    private fun build() {
        panel.removeAllViews()

        // ---- Who's watching (more than one person): OK on a name switches to them ----
        val people = ProfileManager.getProfiles(c)
        if (people.size > 1) panel.addView(whoRow(people), LinearLayout.LayoutParams(-1, dp(c, 60f)).apply { bottomMargin = dp(c, 12f) })
        for (v in listOf(news, music)) { (v.parent as? ViewGroup)?.removeView(v); panel.addView(v, LinearLayout.LayoutParams(-1, -2)) }

        // ---- Last app (like the media card) ----
        val recent = try {
            RecentAppsTracker.getRecent(c, AppListHelper.loadLaunchableTvApps(c), limit = 1).firstOrNull()
        } catch (e: Exception) { null }
        if (recent != null) panel.addView(recentCard(recent.app), LinearLayout.LayoutParams(-1, dp(c, 60f)).apply { topMargin = dp(c, 8f) })

        // ---- The doorbell: its latest picture, live when you press OK ----
        val ring = Ring.signedIn(c)
        if (ring && !Kids.isOn(c)) panel.addView(doorbellCard(), LinearLayout.LayoutParams(-1, dp(c, 175f)).apply { topMargin = dp(c, 8f) })

        // ---- Tiles ----
        val tiles = mutableListOf<View>()
        if (PhilipsLights.room(c) != null) {
            val mode = LightsMode.mode(c)
            tiles += tile(R.drawable.ic_lucide_bulb, "Lights", LightsMode.summary(c), active = mode != LightsMode.OFF) {
                open(Intent(c, LightsActivity::class.java), inApp = true)
            }
        }
        // Night mode: OK turns it on/off; Left/Right makes it lighter/darker (like the Sound tile).
        val night = host.isNightMode()
        fun nightText() = if (host.isNightMode()) "${NightDim.level(c)}%  ·  ◀ ▶" else "Off"
        val nightTile = tile(if (night) R.drawable.ic_lucide_moon else R.drawable.ic_lucide_sun, "Night Mode", nightText(), active = night) {
            host.setNightMode(!host.isNightMode())
            refocusAfterRebuild("Night Mode")
        }
        nightTile.setOnKeyListener { v, code, e ->
            val delta = when (code) {
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> -5
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 5
                else -> return@setOnKeyListener false
            }
            if (e.action == android.view.KeyEvent.ACTION_DOWN) {
                val wasOn = host.isNightMode()
                if (!wasOn && delta < 0) return@setOnKeyListener true
                val n = NightDim.adjust(c, delta)
                if (!wasOn) { host.setNightMode(true); refocusAfterRebuild("Night Mode"); return@setOnKeyListener true }
                ((v as? ViewGroup)?.getChildAt(1) as? ViewGroup)?.getChildAt(1)?.let {
                    (it as? android.widget.TextView)?.text = "$n%  ·  " + (if (n <= NightDim.MIN) "lightest" else if (n >= NightDim.MAX) "darkest" else "◀ ▶")
                }
            }
            true
        }
        tiles += nightTile
        tiles += tile(R.drawable.ic_lucide_clock, "Sleep Timer", SleepTimer.label()) {
            SleepTimer.next(activity); refocusAfterRebuild("Sleep Timer")
        }
        tiles += soundTile()
        tiles += tile(if (online()) R.drawable.ic_lucide_wifi else R.drawable.ic_lucide_wifi_off, "Wi-Fi", networkName()) { openSettings(Settings.ACTION_WIFI_SETTINGS) }
        val dnd = Prefs.bool(c, "dnd", false)
        tiles += tile(R.drawable.ic_lucide_moon, "Do Not Disturb", if (dnd) "On, no pop-ups" else "Off", active = dnd) {
            Prefs.setBool(c, "dnd", !Prefs.bool(c, "dnd", false)); refocusAfterRebuild("Do Not Disturb")
        }
        tiles += tile(R.drawable.ic_lucide_sparkle, "Claude", "Ask anything") {
            open(Intent(c, ClaudeActivity::class.java), inApp = true)
        }
        tiles += tile(R.drawable.ic_lucide_image, "Wallpaper", "Next photo") {
            host.nextWallpaper()
            dialog.dismiss()
        }
        tiles += tile(R.drawable.ic_lucide_mountain, "Screen Saver", "Start now") {
            val d = GlassDialog(activity).title("Screen Saver")
            for ((label, mode) in listOf("Landscapes" to AmbientActivity.AERIAL, "Picture Frame" to AmbientActivity.AMBIENT, "Dark Clock" to AmbientActivity.SLEEP))
                d.button(label) { dialog.dismiss(); AmbientActivity.start(activity, mode) }
            d.button("Cancel").show()
        }
        if (!ring && !Kids.isOn(c)) tiles += tile(R.drawable.ic_lucide_bell, "Doorbell", "Sign in to Ring") { open(Intent(c, RingActivity::class.java), inApp = true) }
        for (light in host.lights()) {
            tiles += tile(R.drawable.ic_lucide_bulb, light.name, if (light.isOn) "On" else "Off", active = light.isOn) {
                host.toggleLight(light) { refocusAfterRebuild(light.name) }
            }
        }
        for (pair in tiles.chunked(2)) {
            val row = LinearLayout(c).apply { clipChildren = false }
            pair.forEachIndexed { i, t ->
                row.addView(t, LinearLayout.LayoutParams(0, dp(c, 48f), 1f).apply { if (i == 1) marginStart = dp(c, 8f) })
            }
            if (pair.size == 1) row.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(c, 8f) })
            panel.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 8f) })
        }

        // ---- Round shortcuts ----
        val buttons = LinearLayout(c).apply { gravity = Gravity.CENTER; clipChildren = false }
        val shortcuts = listOfNotNull(
            Triple(R.drawable.ic_lucide_search, "Voice") { dialog.dismiss(); activity.startActivity(Intent(c, VoiceActivity::class.java)) },
            Triple(R.drawable.ic_lucide_grid, "Apps") { open(Intent(c, AllAppsActivity::class.java), inApp = true) },
            if (people.size > 1) null else Triple(R.drawable.ic_lucide_sparkle, "Profiles") { open(Intent(c, WhoActivity::class.java), inApp = true) },
            Triple(R.drawable.ic_lucide_tv, "All TV Settings") { openSettings(Settings.ACTION_SETTINGS) },
            Triple(R.drawable.ic_lucide_settings, "Launcher Settings") { open(Intent(c, SettingsActivity::class.java), inApp = true) },
            Triple(R.drawable.ic_lucide_power, "Power Off") {
                dialog.dismiss()
                HomeRedirectService.instance?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                    ?: AmbientActivity.start(activity, AmbientActivity.SLEEP)
                Unit
            },
        )
        // The line underneath: memory and storage, or the name of the round button you're on.
        val caption = GlassUi.text(c, memoryLine(), 10.5f, R.font.inter_medium, 0x80FFFFFF.toInt()).apply { gravity = Gravity.CENTER }
        shortcuts.forEachIndexed { i, (icon, label, action) ->
            val b = round(icon, label, action)
            b.setOnFocusChangeListener { v, has ->
                Motion.spring(v, if (has) 1.08f else 1f)
                caption.text = if (has) label else memoryLine()
                caption.setTextColor(if (has) 0xE6FFFFFF.toInt() else 0x80FFFFFF.toInt())
            }
            buttons.addView(b, LinearLayout.LayoutParams(dp(c, 36f), dp(c, 36f)).apply { if (i > 0) marginStart = dp(c, 9f) })
        }
        panel.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 14f) })

        panel.addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 9f) })

        firstFocus = tiles.firstOrNull()
    }

    /** Rebuild (to show new on/off states) and keep focus on the same tile. */
    private fun refocusAfterRebuild(title: String) {
        if (!dialog.isShowing) return
        build()
        findTile(panel, title)?.requestFocus()
    }

    private fun findTile(v: View, title: String): View? {
        if (v.tag == title) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findTile(v.getChildAt(i), title)?.let { return it }
        return null
    }

    // ---------- Pieces ----------

    private fun whoRow(people: List<String>): View {
        val active = ProfileManager.getActiveProfile(c)
        val row = LinearLayout(c).apply { clipChildren = false; clipToPadding = false }
        val strip = android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; addView(row) }
        people.sortedByDescending { it == active }.forEachIndexed { i, name ->
            val on = name == active
            val p = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                isFocusable = true; isClickable = true
                contentDescription = if (on) "$name, watching now" else "Switch to $name"
                setOnClickListener {
                    if (name == ProfileManager.getActiveProfile(c)) return@setOnClickListener
                    Kids.guardLeave(activity, name) {
                        ProfileManager.setActiveProfile(c, name)
                        dialog.dismiss()
                        host.profileChanged()
                    }
                }
            }
            val face = ImageView(c).apply {
                setImageBitmap(Avatars.render(c, name, dp(c, 44f)))
                val pad = dp(c, 2.5f); setPadding(pad, pad, pad, pad)
                alpha = if (on) 1f else 0.7f
            }
            val label = GlassUi.text(c, name, 10.5f, if (on) R.font.inter_semibold else R.font.inter_medium, if (on) -1 else 0x99FFFFFF.toInt()).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER
            }
            p.addView(face, LinearLayout.LayoutParams(dp(c, 43f), dp(c, 43f)))
            p.addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 4f) })
            p.setTag(R.id.focus_ring_target, face)
            // The one you're on: bigger, with a white ring round the face.
            p.setOnFocusChangeListener { _, has ->
                Motion.spring(face, if (has) 1.1f else 1f)
                face.alpha = if (has || on) 1f else 0.7f
                face.background = if (has) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0); setStroke(dp(c, 2f), -1) } else null
                label.setTextColor(if (has || on) -1 else 0x99FFFFFF.toInt())
            }
            row.addView(p, LinearLayout.LayoutParams(dp(c, 70f), -1).apply { if (i > 0) marginStart = dp(c, 6f) })
        }
        return strip
    }

    /** Audio: where the sound goes and the volume; hold Left/Right to turn it down/up, OK for sound settings. */
    private fun soundTile(): View {
        val sound = tile(R.drawable.ic_lucide_volume, "Audio", soundSummary().let { if (it.contains("◀")) it else "$it  ·  ◀ ▶" }) { openSettings(Settings.ACTION_SOUND_SETTINGS) }
        sound.setOnKeyListener { v, code, e ->
            val dir = when (code) {
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> AudioManager.ADJUST_LOWER
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> AudioManager.ADJUST_RAISE
                else -> return@setOnKeyListener false
            }
            if (e.action == android.view.KeyEvent.ACTION_DOWN) {
                try { (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0) } catch (_: Exception) {}
                val now = soundSummary()
                ((v as? ViewGroup)?.getChildAt(1) as? ViewGroup)?.getChildAt(1)?.let {
                    (it as? android.widget.TextView)?.text = if (now.contains("◀")) (if (dir == AudioManager.ADJUST_RAISE) "Turning up  ▶" else "◀  Turning down") else "$now  ·  ◀ ▶"
                }
            }
            true
        }
        return sound
    }

    private fun tile(icon: Int, title: String, subtitle: String, active: Boolean = false, onClick: () -> Unit): View {
        val t = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GlassUi.rowBackground(c, 16f, if (active) 0x38FFFFFF else 0x1AFFFFFF)
            setPadding(dp(c, 12f), 0, dp(c, 8f), 0)
            isFocusable = true
            isClickable = true
            tag = title
            contentDescription = "$title, $subtitle"
            setOnClickListener { onClick() }
        }
        t.addView(icon(icon, 18f), LinearLayout.LayoutParams(dp(c, 18f), dp(c, 18f)))
        val text = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
        text.addView(GlassUi.rowText(c, title, 12.5f, R.font.inter_semibold, GlassUi.primaryText()))
        text.addView(GlassUi.rowText(c, subtitle, 10.5f, R.font.inter_regular, GlassUi.secondaryText()),
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 2f) })
        t.addView(text, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(c, 11f) })
        GlassUi.focusLift(t, 1.03f)
        return t
    }

    private fun round(icon: Int, label: String, onClick: () -> Unit): View {
        val b = FrameLayout(c).apply {
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xF5FFFFFF.toInt()) })
                addState(intArrayOf(), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x1FFFFFFF) })
            }
            isFocusable = true
            isClickable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }
        b.addView(icon(icon, 17f), FrameLayout.LayoutParams(dp(c, 17f), dp(c, 17f), Gravity.CENTER))
        GlassUi.focusLift(b, 1.08f)
        return b
    }

    @Suppress("UNUSED_PARAMETER")
    private fun icon(res: Int, sizeDp: Float) = ImageView(c).apply {
        setImageResource(res)
        imageTintList = GlassUi.primaryText()
        isDuplicateParentStateEnabled = true
    }

    private var stillAsked = false
    private var live: RingLive? = null
    /** The doorbell: its last picture, and live while it's highlighted (for a minute, to spare its battery). OK makes it full screen. */
    private fun doorbellCard(): View {
        live?.end(); live = null
        val watch = { live?.let { RingLive.hand(it) }; live = null; open(Intent(c, RingActivity::class.java), inApp = true) }
        val (id, name) = Ring.main(c) ?: (0L to "Doorbell")
        val round = dp(c, 18f).toFloat()
        val card = FrameLayout(c).apply {
            background = GradientDrawable().apply { cornerRadius = round; setColor(0x1AFFFFFF) }
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND; clipToOutline = true
            isFocusable = true; isClickable = true; tag = "Doorbell"; contentDescription = "$name, watch live"
            setOnClickListener { watch() }
        }
        val pic = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val label = GlassUi.text(c, name, 12.5f, R.font.inter_semibold)
        val age = GlassUi.text(c, "", 10.5f, R.font.inter_medium, 0xB3FFFFFF.toInt())
        card.addView(pic, FrameLayout.LayoutParams(-1, -1))
        card.addView(View(c).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), 0)) }, FrameLayout.LayoutParams(-1, dp(c, 66f), Gravity.BOTTOM))
        card.addView(LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; addView(label, LinearLayout.LayoutParams(-2, -2)); addView(age, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 1f) }) },
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(c, 13f), 0, dp(c, 13f), dp(c, 10f)) })
        val edge = View(c); card.addView(edge, FrameLayout.LayoutParams(-1, -1))
        var begin = Runnable {}; var finish = Runnable {}; var draw: () -> Unit = {}
        card.setOnFocusChangeListener { v, has ->
            Motion.spring(v, if (has) 1.02f else 1f)
            edge.background = if (has) GradientDrawable().apply { cornerRadius = round; setStroke(dp(c, 2.5f), -1) } else null
            v.removeCallbacks(begin); v.removeCallbacks(finish)
            v.postDelayed(if (has) begin else finish, if (has) 350L else 1_500L)
        }
        begin = Runnable { if (live == null && card.isFocused) goLive(card, age) { draw() } }
        finish = Runnable { live?.end(); live = null; draw() }
        draw = fun() { Bg.run {
            val f = Ring.picture(c, id)
            val b = android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = 1 })
            val mins = (System.currentTimeMillis() - f.lastModified()) / 60_000L
            card.post {
                if (live != null) return@post
                if (b != null) pic.setImageBitmap(b)
                age.text = when { b == null -> "Press OK to watch live"; mins < 2 -> "Just now"; mins < 60 -> "$mins min ago"; mins < 1440 -> "${mins / 60} hr ago"; else -> "Press OK to watch live" }
            }
        } }
        draw()
        if (!stillAsked) {
            stillAsked = true
            Bg.run { try { Ring.cameras(c).firstOrNull()?.let { if (Ring.snapshot(c.applicationContext, it)) card.post { draw() } } } catch (_: Exception) {} }
        }
        return card
    }

    private fun goLive(card: FrameLayout, says: android.widget.TextView, after: () -> Unit) {
        val app = c.applicationContext
        says.text = "Connecting…"
        Bg.run {
            val cam = try { Ring.cameras(app).firstOrNull()?.takeIf { !it.offline && !it.liveOff } } catch (_: Exception) { null }
            card.post {
                if (cam == null || live != null || !card.isFocused || !dialog.isShowing) { if (live == null) after(); return@post }
                val l = try { RingLive(app, cam, null) } catch (_: Exception) { after(); return@post }
                live = l
                card.addView(l.view, 1, FrameLayout.LayoutParams(-1, -1))
                l.fill(true)
                l.watchedBy(object : RingLive.Events {
                    override fun onPlaying(width: Int, height: Int) {
                        l.fill(true); l.view.animate().alpha(1f).setDuration(260).start(); says.text = "Live"
                        card.postDelayed({ if (live === l) { l.end(); live = null; after() } }, 60_000)
                    }
                    override fun onOver(e: Exception?, log: String) { if (live === l) live = null; Diag.send(app, "ring", "tile: $log"); after() }
                })
            }
        }
    }

    private fun recentCard(app: AppEntry): View {
        val card = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GlassUi.rowBackground(c, 18f, 0x1AFFFFFF)
            setPadding(dp(c, 8f), 0, dp(c, 14f), 0)
            isFocusable = true
            isClickable = true
            contentDescription = "Open ${app.label}"
            setOnClickListener {
                dialog.dismiss()
                AppActions.launch(activity, app, it)
            }
        }
        val thumb = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { cornerRadius = dp(c, 10f).toFloat(); setColor(0xFF2C2B30.toInt()) }
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            val banner = try {
                c.packageManager.getApplicationBanner(app.packageName)
            } catch (e: PackageManager.NameNotFoundException) { null }
            if (banner != null) setImageDrawable(banner) else setImageBitmap(TileRenderer.forApp(app, dp(c, 58f)))
        }
        card.addView(thumb, LinearLayout.LayoutParams(dp(c, 78f), dp(c, 44f)))
        val text = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
        text.addView(GlassUi.rowText(c, "Continue", 10.5f, R.font.inter_medium, GlassUi.secondaryText()))
        text.addView(GlassUi.rowText(c, app.label, 13.5f, R.font.inter_semibold, GlassUi.primaryText()),
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 4f) })
        card.addView(text, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(c, 12f) })
        GlassUi.focusLift(card, 1.02f)
        return card
    }

    // ---------- Status ----------

    private fun online(): Boolean = try {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (e: Exception) { false }

    private fun networkName(): String = try {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        when {
            caps == null -> "Not connected"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                @Suppress("DEPRECATION")
                val ssid = (c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo?.ssid
                    ?.trim('"')
                if (ssid.isNullOrBlank() || ssid.contains("unknown")) "Connected" else ssid
            }
            else -> "Connected"
        }
    } catch (e: Exception) { "Connected" }

    private fun soundSummary(): String = try {
        val am = c.getSystemService(AudioManager::class.java)
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        val where = when {
            outs.any { it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } -> "Bluetooth"
            outs.any { it == AudioDeviceInfo.TYPE_HDMI || it == AudioDeviceInfo.TYPE_HDMI_ARC } -> "TV speakers"
            else -> "Speakers"
        }
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val level = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        // Through HDMI the TV itself does the volume (its own bar shows the number), and the
        // Chromecast can't read it - so don't show a misleading "100%".
        if (am.isVolumeFixed || (where == "TV speakers" && level >= max)) where else "$where · ${level * 100 / max}%"
    } catch (e: Exception) { "TV speakers" }

    private fun memoryLine(): String = try {
        val info = ActivityManager.MemoryInfo()
        c.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        val stat = StatFs(Environment.getDataDirectory().path)
        "${Formatter.formatShortFileSize(c, info.availMem)} RAM · ${Formatter.formatShortFileSize(c, stat.availableBytes)} storage free"
    } catch (e: Exception) { "" }

    // ---------- Actions ----------

    private fun startScreensaver() {
        val tries = listOf(
            Intent().setClassName("com.android.systemui", "com.android.systemui.Somnambulator"),
            Intent(Settings.ACTION_DREAM_SETTINGS),
        )
        if (!tryAll(tries)) GlassUi.toast(activity, "Screensaver isn’t available on this TV")
    }

    private fun search() {
        val tries = listOf(
            Intent(Intent.ACTION_ASSIST),
            Intent("android.search.action.GLOBAL_SEARCH"),
            Intent(Intent.ACTION_WEB_SEARCH),
        )
        if (!tryAll(tries)) GlassUi.toast(activity, "Search isn’t available on this TV")
    }

    private fun openSettings(action: String) {
        if (!tryAll(listOf(Intent(action), Intent(Settings.ACTION_SETTINGS)))) {
            GlassUi.toast(activity, "That settings page isn’t available")
        }
    }

    private fun open(intent: Intent, inApp: Boolean) {
        if (!inApp) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryAll(listOf(intent))) dialog.dismiss() else GlassUi.toast(activity, "Couldn’t open that")
    }

    private fun tryAll(intents: List<Intent>): Boolean {
        for (i in intents) {
            try {
                activity.startActivity(i)
                dialog.dismiss()
                return true
            } catch (e: ActivityNotFoundException) {
            } catch (e: SecurityException) {
            }
        }
        return false
    }
}

/** The Sleep Timer: one for the whole TV, whether it's set in Control Centre or in a film, so changing film keeps it. */
object SleepTimer {
    private val handler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var endsAt = 0L
    private var setFor = 0
    private val steps = listOf(0, 15, 30, 60, 90)
    private val sleep = Runnable {
        endsAt = 0L; setFor = 0
        if (PlayerActivity.sleepNow()) return@Runnable
        PlayerActivity.pauseForHome()
        HomeRedirectService.instance?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
    }
    val on get() = endsAt > 0L
    private fun minutesLeft() = if (endsAt == 0L) 0 else ((endsAt - System.currentTimeMillis()) / 60_000L + 1).toInt().coerceAtLeast(1)
    fun label() = minutesLeft().let { if (it == 0) "Off" else "$it min left" }

    /** Sleep in [minutes]; 0 turns it off. */
    fun set(minutes: Int) {
        handler.removeCallbacks(sleep)
        setFor = minutes
        endsAt = if (minutes <= 0) 0L else System.currentTimeMillis() + minutes * 60_000L
        if (minutes > 0) handler.postDelayed(sleep, minutes * 60_000L)
    }

    /** What the next press gives: the step after the one it was set to (not after what's left), then off. */
    internal fun after(setTo: Int) = steps.firstOrNull { it > setTo } ?: 0

    fun next(a: android.app.Activity) {
        val n = after(setFor)
        set(n)
        GlassUi.toast(a, if (n == 0) "Sleep Timer off" else "The TV will sleep in $n minutes")
    }
}
