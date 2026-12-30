package com.morgan.minimallauncher

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.RecyclerView
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

class MainActivity : AppCompatActivity() {

    private lateinit var root: FrameLayout
    private lateinit var stage: FrameLayout
    private lateinit var scenery: View
    private lateinit var ui: FrameLayout
    private lateinit var clockText: TextView
    private val wallLights by lazy { WallpaperLights(applicationContext) }
    private var lastPhoto: android.graphics.Bitmap? = null
    private lateinit var dateText: TextView
    private lateinit var nightOverlay: View
    private lateinit var ambientShade: View
    private lateinit var idleDim: View
    private lateinit var keepWatchingLabel: TextView
    private lateinit var keepWatchingRow: LinearLayout
    private lateinit var dock: LinearLayout
    private lateinit var rails: LinearLayout
    private lateinit var claudePet: ClaudePet
    private var lastSelfEnable = 0L
    private lateinit var claudePanel: FrameLayout
    private lateinit var dogPet: DogPet
    private lateinit var wallpaperFront: View
    private lateinit var rotator: WallpaperRotator
    private lateinit var hero: HomeHero
    private lateinit var glass: GlassDrawable
    private lateinit var sceneShade: View
    private lateinit var heroLayer: View
    private lateinit var pageBlur: ImageView
    private lateinit var fullShade: View
    private lateinit var fullPanel: LinearLayout
    private lateinit var fullButtons: LinearLayout
    private lateinit var pressUp: View
    private lateinit var clockPill: LinearLayout
    private lateinit var pillTime: TextView
    private lateinit var gridBox: LinearLayout
    private lateinit var storeBox: LinearLayout

    private val handler = Handler(Looper.getMainLooper())
    private var govDevices: List<GoveeHelper.Device> = emptyList()
    private var lastFetchedApiKey: String? = null
    private var dockPackages: List<String> = emptyList()

    private val clockTick = object : Runnable {
        override fun run() {
            updateClock()
            handler.postDelayed(this, 1000)
        }
    }

    // ---------- Lifecycle ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        AwayRemote.start(applicationContext)
        RecordingAnalyzer.catchUp(applicationContext)
        super.onCreate(savedInstanceState)
        if (Activation.guard(this)) return
        setContentView(R.layout.activity_main)

        root = findViewById(R.id.root)
        stage = findViewById(R.id.stage)
        scenery = findViewById(R.id.scenery)
        ui = findViewById(R.id.ui)
        clockText = findViewById(R.id.clockText)
        dateText = findViewById(R.id.dateText)
        nightOverlay = findViewById(R.id.nightOverlay)
        ambientShade = findViewById(R.id.ambientShade)
        idleDim = findViewById(R.id.idleDim)
        keepWatchingLabel = findViewById(R.id.keepWatchingLabel)
        keepWatchingRow = findViewById(R.id.keepWatchingRow)
        dock = findViewById(R.id.dock)
        rails = findViewById(R.id.rails)
        sceneShade = findViewById(R.id.sceneShade)
        heroLayer = findViewById(R.id.heroLayer)
        pageBlur = findViewById(R.id.pageBlur)
        fullShade = findViewById(R.id.fullShade)
        fullPanel = findViewById(R.id.fullPanel)
        fullButtons = findViewById(R.id.fullButtons)
        pressUp = findViewById(R.id.pressUp)
        clockPill = findViewById(R.id.clockPill)
        pillTime = findViewById(R.id.pillTime)
        gridBox = findViewById(R.id.gridBox)
        storeBox = findViewById(R.id.storeBox)
        wallpaperFront = findViewById(R.id.wallpaperFront)

        setupClockFont()
        rotator = WallpaperRotator(
            this, findViewById(R.id.photoA), findViewById(R.id.photoB),
            findViewById(R.id.frontA), findViewById(R.id.frontB),
            onPhotoShowing = { photoShowing -> wallpaperFront.visibility = if (photoShowing) View.GONE else View.VISIBLE },
            // The painted scene was still being drawn, unseen, behind every photo.
            onPhotoCovers = { findViewById<View>(R.id.wallpaperBack).visibility = View.GONE },
        )
        window.setBackgroundDrawable(null)              // the screen paints its own black
        // Plain shades: fade them by blending, not by first copying the whole screen aside (that cost a pass each).
        listOf(ambientShade, nightOverlay, idleDim, sceneShade, fullShade, pageBlur, heroLayer, ui).forEach { it.forceHasOverlappingRendering(false) }
        // A light grade on the photos: a little richer colour and contrast, like Apple's wallpapers (not a filter look).
        val grade = android.graphics.ColorMatrix().apply { setSaturation(1.12f) }
        val gk = 1.06f; val gt = 128f * (1 - gk)
        grade.postConcat(android.graphics.ColorMatrix(floatArrayOf(gk, 0f, 0f, 0f, gt, 0f, gk, 0f, 0f, gt, 0f, 0f, gk, 0f, gt, 0f, 0f, 0f, 1f, 0f)))
        listOf(R.id.photoA, R.id.photoB).forEach { findViewById<ImageView>(it).colorFilter = android.graphics.ColorMatrixColorFilter(grade) }
        setupHero()
        rotator.onNewPhoto = { bmp -> wallpaperChanged(bmp); fitClockTo(bmp); lastPhoto = bmp
            (clockText as? GlassClockView)?.setBackdrop(bmp, stage.width, stage.height) }
        dateText.letterSpacing = 0.02f
        dateText.setLayerType(View.LAYER_TYPE_SOFTWARE, null)       // the TV's own text shadow showed as a faint grey box
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitStage() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // Back from the app grid returns to the dock; otherwise home stays put.
            override fun handleOnBackPressed() {
                if (inGrid) dock.getChildAt(0)?.requestFocus()
            }
        })
        ui.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            gridFocusMoved(now)
            ScoreOverlay.stepAside(now === clockPill)
            sayUp()
        }

        clockPill.setOnFocusChangeListener { v, on ->
            Motion.focus(v, on, 1.06f)
            // Growing or shrinking stops whatever else was moving it, such as fading back in when Home is pressed after a rest.
            v.animate().translationY(if (inGrid) -dp(70).toFloat() else 0f)
            fade(v, if (resting) 0f else 1f, 380L)
        }
        clockPill.setOnClickListener { openQuickSettings() }
        clockPill.setOnLongClickListener { startActivity(Intent(this, WhoActivity::class.java)); true }
        applyDimming(animate = false)

        UiSounds.attach(this)
        setupClaudePet()
        setupDog()
    }

    /** The cavapoo lives beside the dock: she walks along the top, with her steps, grass, house and bed on the right. */
    private fun setupDog() {
        dogPet = DogPet(this)
        ui.addView(dogPet, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(110)).apply { topMargin = dp(400) })
        dock.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateDogWorld() }
    }

    /** Tell her where the dock is: the top of the dock to walk on, the bottoms of the apps for her house and grass. */
    private fun updateDogWorld() {
        if (!::dogPet.isInitialized || dock.childCount == 0 || dock.width == 0) return
        // The bar is as wide as the screen now, so her house and bed are up on top of it too, at the right-hand end.
        val walkY = dock.top + dp(4)
        val stripTop = walkY - dp(48)
        val stripH = dp(52)
        val lp = dogPet.layoutParams as FrameLayout.LayoutParams
        if (lp.topMargin != stripTop || lp.height != stripH || lp.width != dock.right - dp(30)) {
            lp.topMargin = stripTop; lp.height = stripH; lp.width = dock.right - dp(30); dogPet.layoutParams = lp
        }
        val centres = (0 until dock.childCount).map { i -> dock.getChildAt(i).let { dock.left + it.left + it.width / 2f } }
        val ground = (walkY - stripTop).toFloat()
        dogPet.setWorld(dock.left + dp(30).toFloat(), dock.right - dp(30) - dogPet.homeWidth(), ground, ground, centres)
    }

    /** Claude's bedroom: a picture of the room with pixel Claude living in it. OK on him opens the chat. */
    private fun setupClaudePet() {
        claudePet = ClaudePet(this).apply {
            onChat = {
                UiSounds.select(this@MainActivity)
                startActivity(Intent(this@MainActivity, ClaudeActivity::class.java))
            }
        }
        val image = ImageView(this).apply {
            setImageResource(R.drawable.claude_room)
            scaleType = ImageView.ScaleType.FIT_XY
            contentDescription = "Claude’s room"
        }
        claudePanel = FrameLayout(this).apply {
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(22).toFloat()) }
            }
            addView(image, FrameLayout.LayoutParams(-1, -1))
            addView(claudePet, FrameLayout.LayoutParams(-1, -1))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        backFromXbox()
        goToTop()
    }

    /** The Home button: back up to the dock from anywhere further down (or the icons along the top). */
    private fun goToTop() {
        if (!::dock.isInitialized) return
        if (resting) wake()
        if (full) closeFull()
        if (currentFocus?.parent !== dock) dock.getChildAt(0)?.requestFocus()
    }

    /** Left and Right stop at the ends of a row, instead of dropping into whatever is nearest below. */
    private fun stopAtEnds(row: ViewGroup) {
        row.getChildAt(0)?.let { if (it.id == View.NO_ID) it.id = View.generateViewId(); it.nextFocusLeftId = it.id }
        row.getChildAt(row.childCount - 1)?.let { if (it.id == View.NO_ID) it.id = View.generateViewId(); it.nextFocusRightId = it.id }
    }

    private var xboxLookedAt = 0L

    /** Someone is here again: the lights the Xbox left green go back to the home screen's own. */
    private fun backFromXbox() {
        if (!PowerUp.left && !PowerUp.away) return
        PowerUp.left = false; PowerUp.away = false
        if (wallLights.enabled()) lightRoom.run() else LightsMode.afterFilm(this)?.let { LightsMode.show(this, it, follows = true) }
    }

    override fun onResume() {
        super.onResume()
        PowerUp.homeShowing = true
        if (!PowerUp.justLeft()) backFromXbox()
        // An Xbox on this network gets its own tile (looked for now and then, once the screen has settled).
        if (android.os.SystemClock.elapsedRealtime().let { xboxLookedAt == 0L || it - xboxLookedAt > 10 * 60_000L }) {
            xboxLookedAt = android.os.SystemClock.elapsedRealtime()
            handler.postDelayed({ Xbox.look(this) { if (!isDestroyed) refreshAll() } }, 4_000)
        }
        window.decorView.post { LaunchTransition.close(this) }       // the tile you opened shrinks back into place
        // First launch: set up the account. Start-up / waking the TV: "Who's watching?"
        // Not straight after an update: the launcher restarting isn't someone new sitting down.
        val justUpdated = System.currentTimeMillis() - (Prefs.string(this, "updated_at")?.toLongOrNull() ?: 0L) < 3 * 60_000L
        if (Accounts.needsSetup(this) || (Accounts.askWho && !justUpdated && Prefs.bool(this, "who_at_start", true))) {
            Accounts.askWho = false
            startActivity(Intent(this, WhoActivity::class.java))
            @Suppress("DEPRECATION") overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }
        Accounts.askWho = false
        // Cinema Mode is gone (Night Mode does its job): if it was on when this update arrived, let the lights back up.
        if (Prefs.bool(this, "cinema_on", false)) { Prefs.setBool(this, "cinema_on", false); RoomLights.up(this) }
        RedirectDiag.launcherShown(this)
        AppWatchService.startIfNeeded(this)
        RemoteService.startIfEnabled(this)
        // Switching the accessibility service on only needs checking now and then, not on every return home.
        if (Perf.now() - lastSelfEnable > 30_000L) { lastSelfEnable = Perf.now(); SelfEnable.enableAll(this); SelfEnable.rebindIfStale(this) }
        handler.post(clockTick)
        rotator.start()
        lightRoom.run()
        WallpaperLights.onHome = { lightRoom.run() }
        refreshAll(onlyIfChanged = true)
        hero.start(ProfileManager.activeKey(this))
        if (!Accounts.needsSetup(this)) Coach.firstRun(this)
        Coach.resume(this, "home") { coachTarget(it) }
        Updater.maybeUpdate(this)                      // new builds arrive by themselves (rate limited)
        Xtream.warmUp(this)                            // Dodgy Box's lists ready before Watch is opened
        Xtream.expiryNotice(this)
        Health.mention(this)
        Fleet.checkin(this)
        NewEpisodes.mention(this)
        DodgyAlerts.mention(this)
        Recordings.mention(this)
        offerUpdate()
        applyDimming(animate = false)
        handler.post(ambientTick)
        if (::claudePet.isInitialized) claudePet.resume()
        wake()
    }

    private fun isInside(v: View, container: View): Boolean {
        var p: View? = v
        while (p != null) { if (p === container) return true; p = p.parent as? View }
        return false
    }

    override fun onPause() {
        ScoreOverlay.stepAside(false)
        super.onPause()
        PowerUp.homeShowing = false
        handler.removeCallbacks(clockTick)
        handler.removeCallbacks(ambientTick)
        handler.removeCallbacks(startDimming)
        handler.removeCallbacks(startIdleScreen)
        rotator.stop()
        WallpaperLights.onHome = null
        handler.removeCallbacks(lightRoom)
        handler.removeCallbacks(startRest)
        wallLights.leave()
        hero.stop()
        if (::claudePet.isInitialized) claudePet.pause()
        if (::dogPet.isInitialized) dogPet.pause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        gridExec.shutdownNow(); hero.close()
        super.onDestroy()
    }

    private fun coachTarget(name: String): View? = when (name) {
        "dock" -> dock
        "firstTile" -> dock.getChildAt(1) ?: dock
        "watchTile" -> dock.getChildAt(0)
        "clock" -> clockPill
        "settingsTile" -> dock.getChildAt((dock.childCount - 1).coerceAtLeast(0))
        "rails" -> rails.takeIf { it.childCount > 0 } ?: dock
        else -> null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (VoiceActivity.isVoiceKey(event)) return VoiceActivity.key(this, event)
        if (Coach.onKey(this, event) { coachTarget(it) }) return true
        if (event.action == KeyEvent.ACTION_DOWN) {
            backFromXbox()
            val wasDim = resting || (idleDim.visibility == View.VISIBLE && idleDim.alpha > 0.08f)
            wake()
            // The first press only wakes a dimmed screen (like tvOS).
            if (wasDim) return true
            if (homeKey(event.keyCode, event.repeatCount > 0)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Rebuilds every row. Rebuilding removes the focused button, which
     * would make Android jump focus somewhere else, so remember which
     * row/position had focus and put it back afterwards.
     */
    private var lastRefreshAt = 0L
    private var lastRefreshSig = 0

    private fun refreshAll(onlyIfChanged: Boolean = false) {
        val perfStart = Perf.now()
        val allApps = AppListHelper.loadLaunchableTvApps(this)
        // Coming straight back (from a dialog or an app that closed quickly): nothing changed, so don't rebuild.
        val sig = allApps.joinToString("|") { it.packageName }.hashCode() * 31 + ProfileManager.getActiveProfile(this).hashCode()
        if (onlyIfChanged && perfStart - lastRefreshAt < 4_000L && sig == lastRefreshSig) { Perf.note("Home: refresh skipped", perfStart); return }
        lastRefreshAt = perfStart; lastRefreshSig = sig
        // Each row is only built again when what it shows has changed (rebuilding every tile froze the screen for up to
        // 0.6 s on each return home). Anything edited here on the home screen always rebuilds.
        if (!onlyIfChanged) { dockKey = null; recentKey = null; gridKey = null }
        val saved = savedFocus()
        applyProfileStyle()
        var t = Perf.now()
        fun lap(name: String) { val n = Perf.now(); Perf.note("  home $name", t); t = n }
        buildDock(allApps); lap("dock")
        buildKeepWatching(allApps); lap("keep watching")
        buildAppGrid(allApps); lap("app grid")
        fetchDevicesIfNeeded()
        restoreFocus(saved)
        Perf.note("Home: refresh", perfStart)
    }

    /** What each row was last built from (null = build it again). */
    private var dockKey: Any? = null
    private var recentKey: Any? = null

    private fun settle(v: View, focused: Boolean, scale: Float) {
        if (kotlin.math.abs(v.scaleX - (if (focused) scale else 1f)) > 0.01f) Motion.float(v, focused, scale)
    }

    private fun savedFocus(): Pair<ViewGroup, Int>? {
        val focused = currentFocus ?: return null
        val row = listOf(dock, keepWatchingRow).firstOrNull { focused.parent === it } ?: return null
        return row to row.indexOfChild(focused)
    }

    private fun restoreFocus(saved: Pair<ViewGroup, Int>?) {
        val (row, index) = saved ?: (null to 0)
        val target = row?.takeIf { it.isShown && it.childCount > 0 }?.getChildAt(index.coerceAtMost(row.childCount - 1))
        when {
            target != null -> target.requestFocus()
            currentFocus == null || saved != null -> dock.getChildAt(0)?.requestFocus()
        }
    }

    private fun fitStage() {
        if (root.width == 0 || stage.width == 0) return
        val scale = min(root.width / stage.width.toFloat(), root.height / stage.height.toFloat())
        stage.scaleX = scale
        stage.scaleY = scale
    }

    // ---------- Profile style ----------

    /** The clock wears the person's highlight colour if they chose that. */
    private fun clockColour(): Int {
        val st = ProfileStyle.of(this)
        return if (st.clockAccent && st.accent != 0) (0xED shl 24) or (st.accent and 0x00FFFFFF) else 0xEDFFFFFF.toInt()
    }

    /** This person's colours: top icons and clock. (Tiles pick theirs up as they're focused.) */
    private fun applyProfileStyle() {
        val st = ProfileStyle.of(this)
        pillTime.setTextColor(if (st.iconAccent && st.accent != 0) ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(GlassUi.INK, st.accent))
            else ContextCompat.getColorStateList(this, R.color.clock_pill_text))
        findViewById<ImageView>(R.id.pillFace).setImageBitmap(Avatars.render(this, ProfileManager.getActiveProfile(this), dp(25)))
        clockPill.contentDescription = "Control Centre, ${ProfileManager.getActiveProfile(this)}"
        if (::dogPet.isInitialized) {
            // Not on Fire TV: the stick redraws the whole screen for each of her steps and the home screen crawls.
            val dog = st.dog && !Device.isFireTv(this)
            dogPet.visibility = if (dog) View.VISIBLE else View.GONE
            if (dog) dogPet.resume() else dogPet.pause()
        }
        applyDimming(animate = false)
    }

    /**
     * Keep the clock clear on every photo: look at how bright the sky behind it is, then set the shade
     * at the top and the clock's soft shadow to match (bright skies get more, dark ones almost none).
     */
    private fun fitClockTo(bmp: android.graphics.Bitmap) {
        val lum = try {
            var sum = 0.0; var n = 0
            val w = bmp.width; val h = bmp.height
            for (yi in 0 until 12) for (xi in 0 until 20) {
                val px = bmp.getPixel((w * (0.2 + 0.6 * xi / 19)).toInt().coerceIn(0, w - 1), (h * (0.04 + 0.4 * yi / 11)).toInt().coerceIn(0, h - 1))
                sum += (0.2126 * android.graphics.Color.red(px) + 0.7152 * android.graphics.Color.green(px) + 0.0722 * android.graphics.Color.blue(px)) / 255.0
                n++
            }
            (sum / n).toFloat()
        } catch (e: Exception) { 0.5f }
        val shade = (50 + lum * 120).toInt().coerceIn(40, 170)
        (clockText as? GlassClockView)?.setShadowStrength(shade * 2 / 3)
        dateText.setShadowLayer(dp(8).toFloat(), 0f, dp(1).toFloat(), android.graphics.Color.argb(shade, 0, 0, 0))
    }

    // ---------- Clock ----------

    /**
     * Apple's SF Pro can't be bundled (its licence only covers mock-ups of
     * Apple-platform software), so the clock uses Roboto Flex tuned on its
     * width/weight/figure-height axes to match SF Pro Condensed's tall,
     * flat-sided numerals.
     */
    private fun setupClockFont() {
        clockText.typeface = font(R.font.roboto_flex)
        clockText.setFontVariationSettings(CLOCK_AXES)
    }

    private fun updateClock() {
        val now = Calendar.getInstance()
        val pattern = if (DateFormat.is24HourFormat(this)) "H:mm" else "h:mm"
        val time = DateFormat.format(pattern, now).toString()
        if (pillTime.text.toString() != time) pillTime.text = time
        if (clockText.text.toString() != time) {
            if (!resting) clockText.text = time
            else {
                // A soft dissolve as the minute turns over, rather than a hard jump.
                clockText.animate().alpha(0.15f).setDuration(260).setInterpolator(Motion.standard).withEndAction {
                    clockText.text = time
                    clockText.animate().alpha(if (resting) 1f else 0f).setDuration(420).setInterpolator(Motion.standard).start()
                }.start()
            }
        }
        // (Setting it every second, the same or not, laid the whole home screen out again every second.)
        val day = DateFormat.format("EEEE d MMMM", now).toString()
        if (dateText.text.toString() != day) dateText.text = day
    }

    /** An update is downloaded and Android wants a confirmation: ask here, once per version, never over a film. */
    private fun offerUpdate() {
        val confirm = Updater.pendingConfirm ?: return
        val build = Updater.pendingBuild
        if (Prefs.int(this, "upd_offered", 0) == build || Updater.busy(this)) return
        Prefs.setInt(this, "upd_offered", build)
        GlassDialog(this).title("Update Ready").message("Version 1.$build is downloaded. Installing takes about 20 seconds and the launcher restarts.\n\nPress Install on the next screen.")
            .button("Install Now", GlassDialog.Style.BOLD) {
                Updater.pendingConfirm = null
                try { startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { GlassUi.toast(this, "Couldn’t start the install - try Settings › About › Check for Updates") }
            }
            .button("Later").show()
    }

    // ---------- Night mode, ambient lighting, idle ----------

    fun isNightMode() = NightDim.isOn(this)

    fun setNightMode(on: Boolean) {
        NightDim.set(this, on)
        applyDimming(animate = true)
    }

    /** Night mode darkens the scene, fading in and out. */
    fun applyDimming(animate: Boolean) {
        clockText.setTextColor(clockColour())
        val target = when {
            isNightMode() && !NightDim.covering() -> 0.55f   // the whole-screen dimmer does it when it can
            else -> 0f
        }
        nightOverlay.animate().cancel()
        if (!animate) {
            nightOverlay.alpha = target
            nightOverlay.visibility = if (target > 0f) View.VISIBLE else View.GONE
            return
        }
        nightOverlay.visibility = View.VISIBLE
        nightOverlay.animate().alpha(target).setDuration(NIGHT_FADE_MS)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction { if (target == 0f) nightOverlay.visibility = View.GONE }
            .start()
    }

    /**
     * Ambient lighting: the wallpaper (not the films) is a touch darker late in the
     * evening and at night, and very slowly "breathes" so the scene feels
     * alive without being noticeable.
     */
    private val ambientTick = object : Runnable {
        override fun run() {
            val target = if (!Prefs.ambientLight(this@MainActivity)) 0f else {
                val cal = Calendar.getInstance()
                val h = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f
                val base = when {
                    h < 6f -> 0.24f
                    h < 8f -> 0.24f - (h - 6f) * 0.11f
                    h < 18f -> 0.02f
                    h < 22f -> 0.02f + (h - 18f) * 0.055f
                    else -> 0.24f
                }
                val breathe = 0.025f * sin(2 * PI * (System.currentTimeMillis() % 120_000) / 120_000.0).toFloat()
                (base + breathe).coerceIn(0f, 0.3f)
            }
            // Set in tiny steps, not faded: a fade that never ends redrew the whole screen 30 times a second, all day long.
            if (kotlin.math.abs(ambientShade.alpha - target) > 0.0005f) ambientShade.alpha = target
            handler.postDelayed(this, AMBIENT_STEP_MS)
        }
    }

    private val startDimming = Runnable {
        PetClock.resting = true
        idleDim.visibility = View.VISIBLE
        idleDim.animate().alpha(0.6f).setDuration(25_000).setInterpolator(LinearInterpolator()).start()
    }

    private val startIdleScreen = Runnable {
        AmbientActivity.start(this, Prefs.idleMode(this))
    }

    /** Any remote press: undim and restart the idle timers. */
    private fun wake() {
        PetClock.resting = false
        if (resting) rest(false)
        handler.removeCallbacks(startRest)
        handler.postDelayed(startRest, REST_MS)
        handler.removeCallbacks(startDimming)
        handler.removeCallbacks(startIdleScreen)
        if (idleDim.visibility == View.VISIBLE) {
            idleDim.animate().cancel()
            idleDim.animate().alpha(0f).setDuration(350).withEndAction { idleDim.visibility = View.GONE }.start()
        }
        Prefs.dimAfter(this).takeIf { it > 0 }?.let { handler.postDelayed(startDimming, it * 60_000L) }
        Prefs.idleAfter(this).takeIf { it > 0 }?.let { handler.postDelayed(startIdleScreen, it * 60_000L) }
    }

    // ---------- Quick settings ----------

    fun openQuickSettings() {
        QuickSettings(this, object : QuickSettings.Host {
            override fun isNightMode() = this@MainActivity.isNightMode()
            override fun setNightMode(on: Boolean) = this@MainActivity.setNightMode(on)
            override fun nextWallpaper() {
                rotator.next()
                handler.postDelayed({ if (hasWindowFocus()) rest(true) }, 700)       // step aside so you can see it
            }
            override fun lights() = govDevices
            override fun toggleLight(device: GoveeHelper.Device, done: () -> Unit) = toggleDevice(device, done)
            override fun profileChanged() {
                rotator.reload()
                refreshAll()
                hero.start(ProfileManager.activeKey(this@MainActivity))
                // The new person's apps and films settle in.
                for (v in listOf<View>(dock, rails)) { v.alpha = 0f; v.animate().alpha(1f).setDuration(Motion.PANEL).setInterpolator(Motion.standard).start() }
            }
        }).show()
    }

    // ---------- The big picture, the glass and what's showing ----------

    private var full = false
    private var resting = false
    /** The film's picture hides the wallpaper completely, so the wallpaper needn't be drawn. */
    private var covered = false
    private var wallBlur: android.graphics.Bitmap? = null
    private var filmBlur: android.graphics.Bitmap? = null

    private fun setupHero() {
        glass = GlassDrawable(25f * resources.displayMetrics.density, 0x57161618, resources.displayMetrics.density)
        dock.background = glass
        dock.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            glass.setPlace(dock.left.toFloat(), dock.top.toFloat(), stage.width.toFloat(), stage.height.toFloat())
        }
        sceneShade.background = shadePicture { c, w, h -> HeroArt.shade(c, w, h) }
        fullShade.background = shadePicture { c, w, h ->
            val p = android.graphics.Paint(android.graphics.Paint.DITHER_FLAG)
            p.shader = android.graphics.LinearGradient(0f, 0f, w * 0.62f, 0f, intArrayOf(0xCC000000.toInt(), 0xA0000000.toInt(), 0), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
            p.shader = android.graphics.LinearGradient(0f, h, 0f, h * 0.6f, 0x99000000.toInt(), 0, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
        }
        // Dark enough for the apps and their names to stand out on any film.
        pageBlur.colorFilter = android.graphics.PorterDuffColorFilter(0x8C000000.toInt(), android.graphics.PorterDuff.Mode.SRC_ATOP)
        hero = HomeHero(this, findViewById(R.id.heroA), findViewById(R.id.heroB), findViewById(R.id.heroLogo), findViewById(R.id.heroWords), object : HomeHero.Host {
            override fun covered(yes: Boolean) { covered = yes; hideUnseen() }
            override fun picture(blur: android.graphics.Bitmap?) {
                filmBlur = blur
                behindGlass(520)
                lightRoomSoon()
            }
            override fun item(item: HomeHero.Item?) {
                sayUp()
                if (full) { if (item != null) fillFull(item) else closeFull() }
            }
        })
        buildFullButtons()
    }

    /** What Up does next, under the arrow. */
    private fun sayUp() {
        findViewById<TextView>(R.id.pressUpText).text = if (currentFocus === clockPill && ::hero.isInitialized && hero.showing != null) "Press up for full screen" else "Press up for Control Centre"
    }

    private fun shadePicture(paint: (android.graphics.Canvas, Float, Float) -> Unit): Drawable {
        val b = android.graphics.Bitmap.createBitmap(480, 270, android.graphics.Bitmap.Config.ARGB_8888)
        paint(android.graphics.Canvas(b), 480f, 270f)
        return android.graphics.drawable.BitmapDrawable(resources, b).apply { isFilterBitmap = true }
    }

    private fun wallpaperChanged(bmp: android.graphics.Bitmap) {
        Bg.run {
            val b = HeroArt.blurred(bmp)
            handler.post { wallBlur = b; if (filmBlur == null) { behindGlass(1200); lightRoomSoon() } }
        }
    }

    private fun behindGlass(ms: Long) {
        val b = filmBlur ?: wallBlur ?: return
        glass.show(b, ms)
        pageBlur.setImageBitmap(b)
    }

    /** The room's lights follow the picture that's up (once it has settled, not every app you pass). */
    private val lightRoom = Runnable { if (!PowerUp.away) (if (resting) lastPhoto else filmBlur ?: lastPhoto)?.let { wallLights.show(it) } }
    private fun lightRoomSoon() { handler.removeCallbacks(lightRoom); handler.postDelayed(lightRoom, 1_500) }

    private fun fade(v: View, to: Float, ms: Long, hide: Boolean = false) {
        if (to > 0f) v.visibility = View.VISIBLE
        val a = v.animate().alpha(to).setDuration(ms).setInterpolator(Motion.standard)
        if (hide) a.withEndAction { if (to == 0f) v.visibility = View.INVISIBLE; hideUnseen() }
        a.start()
    }

    /** Puts everything where it belongs: the apps, the page further down, a film full screen, or the clock when left alone. */
    private fun settleScene(ms: Long = 420L) {
        // Whatever is about to be uncovered is drawn again first.
        if (!covered || resting) for (v in listOf(scenery, sceneShade, ambientShade)) v.visibility = View.VISIBLE
        if (!resting) heroLayer.visibility = View.VISIBLE
        fade(ui, if (resting || full) 0f else 1f, ms)
        fade(clockPill, if (resting) 0f else 1f, ms)
        fade(heroLayer, if (resting) 0f else 1f, ms, hide = true)
        fade(pageBlur, if (inGrid && !resting) 1f else 0f, ms, hide = true)
        fade(fullShade, if (full && !resting) 1f else 0f, ms, hide = true)
        fade(fullPanel, if (full && !resting) 1f else 0f, ms, hide = true)
        fade(sceneShade, if (resting) 0.5f else 1f, ms)
        fade(clockText, if (resting) 1f else 0f, ms)
        fade(dateText, if (resting) 1f else 0f, ms)
        hero.hold = resting || full || inGrid
    }

    /** The TV doesn't draw pictures that are completely behind another one. */
    private fun hideUnseen() {
        val blurOnTop = pageBlur.visibility == View.VISIBLE && pageBlur.alpha >= 0.999f && inGrid && !resting
        val filmOnTop = covered && !resting && heroLayer.alpha >= 0.999f
        val behind = if (blurOnTop || filmOnTop) View.INVISIBLE else View.VISIBLE
        for (v in listOf(scenery, sceneShade, ambientShade)) v.visibility = behind
        heroLayer.visibility = if (blurOnTop || (resting && heroLayer.alpha <= 0.001f)) View.INVISIBLE else View.VISIBLE
    }

    /** Left alone for a minute: the apps slip away and your wallpaper shows with the big glass clock. Any button brings them back. */
    private val startRest = object : Runnable {
        override fun run() {
            // Not while Control Centre or a menu is open, or during the tour: look again later.
            if (Coach.isOn(this@MainActivity) || !hasWindowFocus()) handler.postDelayed(this, REST_MS) else rest(true)
        }
    }

    private fun rest(on: Boolean) {
        if (on == resting) return
        if (on && full) closeFull()
        resting = on
        if (::dogPet.isInitialized) { if (on) dogPet.pause() else if (dogPet.visibility == View.VISIBLE) dogPet.resume() }
        settleScene(if (on) 1_100L else 380L)
        lightRoomSoon()
    }

    // ---------- Up: your picture and the clock (top right). Up again: the film full screen ----------

    private fun homeKey(code: Int, holding: Boolean): Boolean {
        val f = currentFocus ?: return false
        val inBar = f.parent === dock
        val inFull = f.parent === fullButtons
        return when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> when {
                inBar -> { clockPill.requestFocus(); true }
                inFull -> { clockPill.requestFocus(); true }
                // A held button stops at the clock.
                f === clockPill -> { if (!full && !holding) openFull(); true }
                else -> false
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BACK -> when {
                f === clockPill -> { if (full) fullButtons.getChildAt(0).requestFocus() else backToBar(); true }
                full -> { closeFull(); true }
                else -> false
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> when {
                f === clockPill -> true
                inFull -> {
                    // Along the buttons only: the apps are still there, unseen, just behind them.
                    val shown = (0 until fullButtons.childCount).map { fullButtons.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
                    shown.getOrNull(shown.indexOf(f) + if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1)?.requestFocus()
                    true
                }
                else -> false
            }
            else -> false
        }
    }

    /** The app you were last on in the bar. */
    private var lastTile: View? = null
    private fun backToBar() { (lastTile?.takeIf { it.parent === dock } ?: dock.getChildAt(0))?.requestFocus() }

    private fun openFull() {
        val item = hero.showing ?: return
        full = true
        fillFull(item)
        fullPanel.translationY = dp(18).toFloat()
        fullPanel.animate().translationY(0f)
        ui.animate().translationY(dp(46).toFloat())
        settleScene()
        fullButtons.getChildAt(0).requestFocus()
        ui.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS      // nothing hidden can take the highlight
    }

    private fun closeFull() {
        full = false
        ui.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        ui.animate().translationY(0f)
        settleScene()
        backToBar()
    }

    private fun fillFull(item: HomeHero.Item) {
        val logo = findViewById<ImageView>(R.id.fullLogo); val words = findViewById<TextView>(R.id.fullWords)
        logo.setImageBitmap(item.logo); logo.visibility = if (item.logo != null) View.VISIBLE else View.GONE
        words.text = item.name; words.visibility = if (item.logo == null) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.fullAbout).text = item.about
        findViewById<TextView>(R.id.fullText).apply { text = item.title?.description.orEmpty(); visibility = if (text.isBlank()) View.GONE else View.VISIBLE }
        val offer = offerFor(item)
        ((fullButtons.getChildAt(0) as ViewGroup).getChildAt(1) as TextView).text = when {
            item.resume != null -> "Resume"
            offer != null -> "Play on ${offer.provider.displayName}"
            else -> "Where to Watch"
        }
        fullButtons.getChildAt(1).visibility = if (item.title != null) View.VISIBLE else View.GONE
        fullButtons.getChildAt(2).visibility = if (hero.count() > 1) View.VISIBLE else View.GONE
    }

    /** Where to play it: the app you were on, else the best one you have. */
    private fun offerFor(item: HomeHero.Item): WatchCatalog.Offer? {
        val t = item.title ?: return null
        return t.offers.firstOrNull { it.provider.installed != null && it.provider.installed == hero.app } ?: t.bestOffer
    }

    private fun openInWatch(what: Any?, from: View) {
        WatchActivity.opening = what
        LaunchTransition.open(this, from) { o -> startActivity(Intent(this, WatchActivity::class.java), o) }
    }

    private fun buildFullButtons() {
        fun button(icon: Int, name: String, word: Boolean, click: (View) -> Unit) = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.full_button_bg)
            isFocusable = true; isClickable = true
            contentDescription = name
            val ink = GlassUi.primaryText(GlassUi.INK, 0xFFFFFFFF.toInt())
            addView(ImageView(this@MainActivity).apply { setImageResource(icon); imageTintList = ink; isDuplicateParentStateEnabled = true }, LinearLayout.LayoutParams(dp(14), dp(14)))
            if (word) {
                addView(GlassUi.rowText(this@MainActivity, name, 14.5f, R.font.inter_semibold, ink), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(7) })
                setPadding(dp(20), 0, dp(23), 0)
            }
            addFocusScale(this, 1.06f)
            setOnClickListener(click)
        }
        fullButtons.addView(button(R.drawable.ic_lucide_play, "Play", true) { v ->
            val item = hero.showing ?: return@button
            val offer = offerFor(item)
            if (item.resume != null) openInWatch(item.resume, v)
            else if (offer != null) WatchCatalog.open(this, item.title!!, offer)
            else openInWatch(item.title, v)
        }, LinearLayout.LayoutParams(-2, dp(36)))
        fullButtons.addView(button(R.drawable.ic_lucide_info, "More about this", false) { v -> hero.showing?.title?.let { openInWatch(it, v) } },
            LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(12) })
        fullButtons.addView(button(R.drawable.ic_lucide_chevron_right, "Next", false) { hero.next() },
            LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(12) })
    }

    // ---------- App dock ----------

    /** Watch, the person's first four apps and Settings. The rest of their apps lead the row just below. */
    private fun buildDock(allApps: List<AppEntry>) {
        val byPkg = allApps.associateBy { it.packageName }
        val mine = ProfileManager.getDockOrder(this)
        val apps = HomeRow.split(mine, allApps.map { it.packageName }, GRID_HIDDEN).first.mapNotNull { byPkg[it] }
        dockPackages = mine.filter { it in byPkg }.take(HomeRow.MOST).ifEmpty { apps.map { it.packageName } }
        // The app list is made afresh whenever an app is added, removed or updated, so the same list = the same tiles.
        val key = listOf(System.identityHashCode(allApps), dockPackages, ProfileManager.getActiveProfile(this), ProfileStyle.of(this))
        if (key == dockKey && dock.childCount > 0) {
            // A tile left mid-bounce by opening an app goes back to its proper size.
            for (i in 0 until dock.childCount) dock.getChildAt(i).let { settle(it, it.isFocused, BAR_GROW) }
            return
        }
        dockKey = key
        lastTile = null
        dock.removeAllViews()
        val w = dp(HomeRow.TILE_W); val h = dp(HomeRow.TILE_H)

        addDockTile(BrandTiles.watch(this, w, h), "Watch: films and shows on all your apps", HomeHero.WATCH) { v ->
            LaunchTransition.open(this, v) { o -> startActivity(Intent(this, WatchActivity::class.java), o) }
        }
        for (app in apps) {
            val tile = addDockTile(AppTiles.forApp(this, app, w, h, home = true), "Open ${app.label}", app.packageName) { v -> AppActions.launch(this, app, v) }
            tile.isLongClickable = true
            tile.setOnLongClickListener {
                AppActions.menu(this, app, tile, dockPackages) { refreshAll() }
                true
            }
        }
        addDockTile(BrandTiles.settings(this, w, h), getString(R.string.settings), "settings") { v ->
            LaunchTransition.open(this, v) { o -> startActivity(Intent(this, SettingsActivity::class.java), o) }
        }
        stopAtEnds(dock)
        hero.warm(listOf(HomeHero.WATCH) + apps.map { it.packageName })
    }

    private fun picture(bmp: android.graphics.Bitmap?) = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_XY; setImageBitmap(bmp) }

    /** One app tile, for the bar and the rows below: a solid picture with rounded corners that floats up when you're on it. */
    private fun appTile(content: ImageView, label: String, onFocus: (View, Boolean) -> Unit): FrameLayout {
        val round = HomeRow.TILE_H * BrandTiles.ROUND
        val ring = ProfileStyle.Ring(this, round)          // only for someone who has chosen a highlight colour
        return FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = round * resources.displayMetrics.density; setColor(0xFF1C1C1E.toInt()) }
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            foreground = ring.drawable
            isFocusable = true
            isClickable = true
            contentDescription = label
            addView(content, FrameLayout.LayoutParams(-1, -1))
            setOnFocusChangeListener { v, has -> ring.focus(v, has); onFocus(v, has) }
        }
    }

    private fun addDockTile(art: android.graphics.Bitmap, label: String, heroName: String, onClick: (View) -> Unit): View {
        val tile = appTile(picture(art), label) { v, has ->
            Motion.float(v, has, BAR_GROW)
            if (has) {
                lastTile = v
                hero.focus(heroName)
                if (::dogPet.isInitialized) dogPet.attend(dock.left + v.left + v.width / 2f)
            }
        }
        tile.setOnClickListener { onClick(it) }
        dock.addView(tile, LinearLayout.LayoutParams(dp(HomeRow.TILE_W), dp(HomeRow.TILE_H)).apply { if (dock.childCount > 0) marginStart = px(HomeRow.GAP) })
        return tile
    }

    /** Installed in the last 3 days: a blue dot by its name, like tvOS. */
    private fun isNewApp(pkg: String): Boolean = try {
        pkg != packageName && System.currentTimeMillis() - packageManager.getPackageInfo(pkg, 0).firstInstallTime < 3 * 86_400_000L
    } catch (e: Exception) { false }

    // ---------- Below the dock: the rest of your apps, Continue Watching, apps to get, Claude's room ----------

    /** (Work arriving after the screen has gone is dropped.) */
    private val gridExec = java.util.concurrent.ThreadPoolExecutor(1, 1, 0, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue(), java.util.concurrent.ThreadPoolExecutor.DiscardPolicy())
    private var gridKey: Any? = null
    private var inGrid = false
    private var storeLogos: Map<String, String>? = null

    private fun buildAppGrid(allApps: List<AppEntry>) {
        val installed = allApps.map { it.packageName }
        val key = listOf(System.identityHashCode(allApps), dockPackages, ProfileStyle.of(this), Kids.isOn(this), ProfileManager.getActiveProfile(this))
        if (key == gridKey && gridBox.childCount > 0) return
        val appsChanged = gridKey != null && (gridKey as? List<*>)?.firstOrNull() != key.first()
        gridKey = key
        if (appsChanged) hero.appsChanged()
        val byPkg = allApps.associateBy { it.packageName }
        val below = HomeRow.split(ProfileManager.getDockOrder(this), installed, GRID_HIDDEN).second.mapNotNull { byPkg[it] }.let { Kids.apps(this, it) }
        val missing = if (Kids.isOn(this)) emptyList() else AppTiles.STORE.filter { AppTiles.installedPackage(installed.toSet(), it) == null }
        val side = px((960 - HomeRow.COLS * HomeRow.TILE_W - (HomeRow.COLS - 1) * HomeRow.GAP) / 2)
        rails.setPadding(side, 0, side, dp(60))
        fun fill(box: LinearLayout, items: List<Any>) {
            for (some in items.chunked(HomeRow.COLS)) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
                some.forEachIndexed { i, item -> row.addView(gridCell(item), LinearLayout.LayoutParams(dp(HomeRow.TILE_W), -2).apply { if (i > 0) marginStart = px(HomeRow.GAP) }) }
                box.addView(row, LinearLayout.LayoutParams(-1, dp(93)))
                // Left/Right stop at the ends of each row instead of wrapping to another row.
                val first = (row.getChildAt(0) as ViewGroup).getChildAt(0)
                val last = (row.getChildAt(row.childCount - 1) as ViewGroup).getChildAt(0)
                first.id = View.generateViewId(); if (last !== first) last.id = View.generateViewId()
                first.nextFocusLeftId = first.id; last.nextFocusRightId = last.id
            }
        }
        gridBox.removeAllViews()
        fill(gridBox, below)
        storeBox.removeAllViews()
        if (missing.isNotEmpty()) {
            storeBox.addView(label("Get More Apps", R.font.inter_semibold, 15f, 0xB8FFFFFF.toInt()),
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(30); bottomMargin = dp(14) })
            fill(storeBox, missing)
        }
        // Claude's room, at the end of the page.
        (claudePanel.parent as? ViewGroup)?.removeView(claudePanel)
        rails.addView(claudePanel, LinearLayout.LayoutParams(dp(800), dp(436)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(26) })
    }

    private fun gridCell(item: Any): View {
        val w = dp(HomeRow.TILE_W); val h = dp(HomeRow.TILE_H)
        val name = when (item) { is AppEntry -> item.label; is AppTiles.StoreApp -> item.name; else -> "" }
        val image = picture(null)
        val fresh = item is AppEntry && isNewApp(item.packageName)
        val caption = label(name, R.font.inter_medium, 12f, 0xF2FFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
            alpha = if (fresh) 1f else 0f
            if (fresh) text = android.text.SpannableString("●  $name").apply {
                setSpan(android.text.style.ForegroundColorSpan(0xFF0A84FF.toInt()), 0, 1, 0)
            }
        }
        val tile = appTile(image, if (item is AppTiles.StoreApp) "Get $name" else "Open $name") { v, has ->
            Motion.float(v, has, ROW_GROW)
            caption.animate().alpha(if (has || fresh) 1f else 0f).setDuration(Motion.FADE).setInterpolator(Motion.standard).start()
        }
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            addView(tile, LinearLayout.LayoutParams(w, h))
            addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        when (item) {
            is AppEntry -> {
                tile.setOnClickListener { AppActions.launch(this, item, it) }
                tile.isLongClickable = true
                tile.setOnLongClickListener { AppActions.menu(this, item, tile, dockPackages) { refreshAll() }; true }
            }
            is AppTiles.StoreApp -> {
                tile.setOnClickListener { AppTiles.offerDownload(this, item) }
                image.alpha = 0.92f
            }
        }
        // Artwork is drawn off the main thread so the home screen never stutters.
        val app = applicationContext
        gridExec.execute(Runnable {
            val bmp = try {
                when (item) {
                    is AppEntry -> AppTiles.forApp(app, item, w, h, home = true)
                    is AppTiles.StoreApp -> AppTiles.forStore(app, item, storeLogo(item), w, h)
                    else -> null
                }
            } catch (e: Throwable) { null }
            if (bmp != null) handler.post { image.setImageBitmap(bmp) }
        })
        return cell
    }

    /** The service's own logo from JustWatch, when there is one (runs on the grid thread). */
    private fun storeLogo(app: AppTiles.StoreApp): android.graphics.Bitmap? {
        val service = app.service ?: return null
        val logos = storeLogos ?: (try {
            WatchCatalog.providers(this).mapNotNull { p -> p.icon?.let { p.technical to it } }.toMap()
        } catch (e: Exception) { emptyMap() }).also { if (it.isNotEmpty()) storeLogos = it }
        val url = logos[service] ?: return null
        return try { ImageLoader.fetch(applicationContext, url, ImageLoader.ICON) } catch (e: Exception) { null }
    }

    /** Moving down glides the home screen up and softens the picture; moving back to the dock brings it all down again. */
    private fun gridFocusMoved(now: View?) {
        if (now == null) return
        val below = isInside(now, rails)
        if (below) {
            val at = android.graphics.Rect(0, 0, now.width, now.height)
            ui.offsetDescendantRectToMyCoords(now, at)
            val target = -(at.top - dp(if (isInside(now, claudePanel)) 48 else 170)).toFloat()
            ui.animate().translationY(target).setDuration(450).setInterpolator(Motion.standard).start()
        }
        if (below == inGrid) return
        inGrid = below
        if (!below && !full) ui.animate().translationY(0f).setDuration(450).setInterpolator(Motion.standard).start()
        // The clock goes with the page rather than sitting over the apps.
        clockPill.animate().translationY(if (below) -dp(70).toFloat() else 0f)
        fade(pressUp, if (below) 0f else 1f, Motion.PANEL)
        settleScene(450)
    }

    // ---------- Continue Watching ----------

    private fun buildKeepWatching(allApps: List<AppEntry>) {
        val recents = if (Prefs.widget(this, Prefs.W_RECENT)) RecentAppsTracker.getRecent(this, allApps, limit = 5) else emptyList()
        // What we legitimately know: the title you opened from Watch in this app, and
        // what the app itself reports playing (title + real progress), if it shares that.
        val known = recents.map { r ->
            WatchCatalog.lastForApp(this, r.app.packageName)?.takeIf { (_, at) -> at >= r.openedAt - 120_000L }?.first to NowPlaying.forPackage(this, r.app.packageName)
        }
        val key = listOf(System.identityHashCode(allApps), recents.mapIndexed { i, r ->
            val (o, p) = known[i]
            listOf(r.app.packageName, o?.name, o?.backdrop, p?.title, p?.artist, p?.art != null,
                p?.takeIf { it.duration > 0 }?.let { (it.progress * 100).toInt() }, if (p == null) relativeTime(r.openedAt) else null)
        })
        if (key == recentKey && keepWatchingRow.childCount == recents.size) {
            for (i in 0 until keepWatchingRow.childCount) (keepWatchingRow.getChildAt(i) as? ViewGroup)?.let { settle(it.getChildAt(0), it.isFocused, ROW_GROW) }
            return
        }
        recentKey = key
        keepWatchingRow.removeAllViews()
        val visibility = if (recents.isEmpty()) View.GONE else View.VISIBLE
        keepWatchingLabel.visibility = visibility
        keepWatchingRow.visibility = visibility
        keepWatchingLabel.text = "Continue Watching"

        for ((index, recent) in recents.withIndex()) {
            val app = recent.app
            val (opened, playing) = known[index]
            val title = playing?.title ?: opened?.name ?: app.label
            val subtitle = listOfNotNull(
                if (title != app.label) app.label else null,
                playing?.artist?.takeIf { it.isNotBlank() && it != title },
                relativeTime(recent.openedAt).takeIf { playing == null },
            ).joinToString(" · ")

            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                isClickable = true
                isLongClickable = true
                clipChildren = false
                contentDescription = "$title, ${app.label}"
            }
            val frame = FrameLayout(this).apply {
                background = GradientDrawable().apply { cornerRadius = dp(11).toFloat(); setColor(0xFF2C2B30.toInt()) }
                clipToOutline = true
                outlineProvider = ViewOutlineProvider.BACKGROUND
            }
            val thumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            frame.addView(thumb, FrameLayout.LayoutParams(-1, -1))
            when {
                opened?.backdrop != null -> ImageLoader.load(thumb, opened.backdrop, ImageLoader.CARD)
                playing?.art != null -> thumb.setImageBitmap(playing.art)
                else -> { val ctx = applicationContext; val tw = dp(HomeRow.CARD_W); val th = dp(HomeRow.CARD_H)
                    gridExec.execute { val b = try { AppTiles.forApp(ctx, app, tw, th) } catch (e: Throwable) { null }; if (b != null) handler.post { thumb.setImageBitmap(b) } } }
            }
            // Which service it's on: the app's icon in the corner of the artwork.
            if (opened != null || playing != null) {
                frame.addView(ImageView(this).apply {
                    setImageBitmap(TileRenderer.forApp(app, dp(18)))
                    background = GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setColor(0) }
                    clipToOutline = true
                    outlineProvider = ViewOutlineProvider.BACKGROUND
                }, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.START).apply { setMargins(dp(8), dp(8), 0, 0) })
            }
            // Real progress only, when the app reports position and length.
            if (playing != null && playing.duration > 0) {
                fun line(colour: Int) = View(this).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(colour) } }
                val whole = dp(HomeRow.CARD_W - 18)
                frame.addView(line(0x52FFFFFF), FrameLayout.LayoutParams(whole, dp(3), Gravity.BOTTOM).apply { setMargins(dp(9), 0, 0, dp(8)) })
                frame.addView(line(0xFFFFFFFF.toInt()), FrameLayout.LayoutParams((whole * playing.progress).toInt(), dp(3), Gravity.BOTTOM).apply { setMargins(dp(9), 0, 0, dp(8)) })
            }
            item.addView(frame, LinearLayout.LayoutParams(dp(HomeRow.CARD_W), dp(HomeRow.CARD_H)))
            item.setOnClickListener { AppActions.launch(this, app, frame) }
            item.setOnLongClickListener { AppActions.menu(this, app, frame, dockPackages) { refreshAll() }; true }

            val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val name = label(title, R.font.inter_semibold, 12f, 0xB8FFFFFF.toInt())
            text.addView(name)
            text.addView(label(subtitle, R.font.inter_medium, 12f, 0x99FFFFFF.toInt()), marginTop(3))
            item.addView(text, LinearLayout.LayoutParams(dp(HomeRow.CARD_W), -2).apply { topMargin = dp(12) })
            item.setOnFocusChangeListener { _, has ->
                Motion.float(frame, has, ROW_GROW)
                text.animate().translationY(if (has) dp(4).toFloat() else 0f).setDuration(Motion.FADE).start()
                name.setTextColor(if (has) 0xFFFFFFFF.toInt() else 0xB8FFFFFF.toInt())
            }
            keepWatchingRow.addView(item, LinearLayout.LayoutParams(dp(HomeRow.CARD_W), -2).apply { if (index > 0) marginStart = px(HomeRow.CARD_GAP) })
        }
        stopAtEnds(keepWatchingRow)
    }

    private fun relativeTime(millis: Long): String =
        if (millis <= 0L) "Recently"
        else DateUtils.getRelativeTimeSpanString(millis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

    // ---------- Govee lights (switched from Control Centre) ----------

    private fun fetchDevicesIfNeeded() {
        val key = GoveeHelper.getApiKey(this) ?: return
        if (govDevices.isNotEmpty() && key == lastFetchedApiKey) return
        GoveeHelper.listDevices(this) { devices, _ ->
            if (devices != null) {
                govDevices = devices
                lastFetchedApiKey = key
            }
        }
    }

    fun lights() = govDevices

    private fun toggleDevice(device: GoveeHelper.Device, done: () -> Unit = {}) {
        val newState = !device.isOn
        GoveeHelper.setPower(this, device, newState) { success, error ->
            if (success) {
                device.isOn = newState
                done()
            } else {
                GlassUi.toast(this, error ?: "Couldn’t reach Govee")
            }
        }
    }

    // ---------- Helpers ----------

    private fun label(text: String, fontRes: Int, sizeDp: Float, color: Int) = TextView(this).apply {
        this.text = text
        typeface = font(fontRes)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp)
        setTextColor(color)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setShadowLayer(dp(6).toFloat(), 0f, 0f, 0x59000000)
    }

    private fun marginTop(dpValue: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(dpValue) }

    private fun font(res: Int): Typeface? = ResourcesCompat.getFont(this, res)

    /** Calm tvOS-style lift on D-pad focus: small grow, soft shadow (or glow), eased. */
    private fun addFocusScale(view: View, scale: Float, spotlight: Boolean = false) {
        view.setOnFocusChangeListener { v, hasFocus -> Motion.focus(v, hasFocus, scale, if (spotlight) 12f else 8f) }
    }

    private fun px(dp: Float): Int = (dp * resources.displayMetrics.density + 0.5f).toInt()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        /** The clock's Roboto Flex axes: heavier, wider, tall figures - solid enough for the glass to show through. */
        const val CLOCK_AXES = "'wdth' 86, 'wght' 620, 'opsz' 144, 'YTFI' 788"

        /** How much the app you're on grows. */
        private const val BAR_GROW = 1.2f
        private const val ROW_GROW = 1.16f
        private val GRID_HIDDEN = setOf("com.google.android.play.games", "com.google.android.videos")
        /** Left alone this long, the apps give way to the wallpaper and the big clock. */
        private const val REST_MS = 60_000L
        private const val NIGHT_FADE_MS = 900L
        private const val AMBIENT_STEP_MS = 2_000L
    }
}
