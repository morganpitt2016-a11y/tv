package com.morgan.minimallauncher

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.morgan.minimallauncher.GlassUi.dp

/**
 * tvOS-style Settings. Every row is a single remote-focusable item that
 * turns white when selected; values show in grey on the right. Anything
 * that needs typing or choosing opens a GlassDialog.
 */
class SettingsActivity : AppCompatActivity() {

    private class Row(val view: View, val value: TextView)

    private val refreshers = mutableListOf<() -> Unit>()

    private lateinit var list: LinearLayout

    private lateinit var profileRow: Row
    private lateinit var dockRow: Row
    private lateinit var homeRow: Row
    private lateinit var bootRow: Row
    private lateinit var wakeRow: Row
    private lateinit var accessibilityRow: Row
    private lateinit var overlayRow: Row
    private lateinit var usageRow: Row
    private lateinit var autoStatus: TextView
    private lateinit var autoDiag: TextView
    private lateinit var keyRow: Row
    private lateinit var claudeKeyRow: Row
    private lateinit var devicesRow: Row
    private lateinit var devicesNote: TextView

    // Base accounts see only the everyday settings; the Master account sees everything.
    private val ADVANCED = setOf("Live TV", "iPhone Remote", "Open Automatically", "Claude", "Govee Lights", "Copy to Another TV")
    private val ADVANCED_ROWS = setOf("Apps", "All TV Settings")
    private var base = false
    private var hideSection = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Activation.guard(this)) return
        base = isBase(this)
        setContentView(R.layout.activity_settings)
        val settingsRoot = findViewById<FrameLayout>(R.id.settingsRoot)
        GlassUi.installBackdrop(settingsRoot)
        findViewById<View>(R.id.settingsIconTile).background = GlassUi.panel(this, 34f, 0x30)
        list = findViewById(R.id.settingsList)
        UiSounds.attach(this)

        section("Home Screen")
        group {
            learnRow = vrow("Learning Mode", { if (Coach.isOn(this)) "On" else "Off" }) {
                if (Coach.isOn(this)) { Coach.stop(this); GlassUi.toast(this, "Learning Mode is off") }
                else { Coach.start(this); GlassUi.toast(this, "Learning Mode is on - press Back to go Home and begin") }
                refreshValues()
            }
            vrow("Account", { Accounts.active(this)?.name ?: "Not Set Up" }) {
                startActivity(Intent(this, WhoActivity::class.java).putExtra(WhoActivity.EXTRA_MODE, WhoActivity.ACCOUNTS))
            }
            vrow("Profile Style", { "" }, chevron = true) { startActivity(Intent(this, ProfileStyleActivity::class.java)) }
            vrow("Remote Mic Button", { if (Prefs.bool(this, "voice_launcher", true)) "Launcher Voice" else "Google Assistant" }) {
                Prefs.setBool(this, "voice_launcher", !Prefs.bool(this, "voice_launcher", true)); refreshValues()
            }
            vrow("Who’s Watching at Start", { if (Prefs.bool(this, "who_at_start", true)) "On" else "Off" }) {
                Prefs.setBool(this, "who_at_start", !Prefs.bool(this, "who_at_start", true)); refreshValues()
            }
            // A thick outline round whatever is selected, for anyone who finds it hard to see (per profile).
            vrow("Focus Highlight", { if (FocusRing.mode(this) != "off") "On" else "Off" }) {
                val on = FocusRing.mode(this) == "off"
                FocusRing.setMode(this, if (on) "on" else "off"); refreshValues()
                GlassUi.toast(this, if (on) "Focus Highlight on - a white rim shows where you are" else "Focus Highlight off")
            }
            // Apple TV's Accessibility options, for whoever's profile is in use.
            fun a11y(label: String, key: String, note: String) = vrow(label, { if (Prefs.bool(this, ProfileManager.scope(this, key), false)) "On" else "Off" }) {
                val now = !Prefs.bool(this, ProfileManager.scope(this, key), false)
                Prefs.setBool(this, ProfileManager.scope(this, key), now)
                GlassUi.toast(this, "$label ${if (now) "on" else "off"} - $note")
                recreate()        // this screen redraws in the new style straight away
            }
            a11y("Bold Text", "a11y_bold", "heavier writing everywhere")
            a11y("Larger Text", "a11y_large", "bigger writing everywhere")
            a11y("Reduce Transparency", "a11y_solid", "solid panels instead of see-through glass")
            vrow("Subtitle Style", { when (Prefs.string(this, ProfileManager.scope(this, "sub_style"))) { "large" -> "Large"; "box" -> "Large on a Dark Box"; else -> "Standard" } }) {
                val k = ProfileManager.scope(this, "sub_style")
                val next = when (Prefs.string(this, k)) { "large" -> "box"; "box" -> "standard"; else -> "large" }
                Prefs.setString(this, k, next); refreshValues()
            }
            vrow("Who’s Watching on Wake", { if (Prefs.bool(this, "who_on_wake", true)) "On" else "Off" }) {
                Prefs.setBool(this, "who_on_wake", !Prefs.bool(this, "who_on_wake", true)); refreshValues()
            }
            profileRow = row("Profile") { showProfilePicker() }
            dockRow = row("Dock Apps") { showDockAppsPicker() }
            vrow("Arrange Dock", { "" }, chevron = true) { arrangeDock() }
            vrow("Favourites", { ProfileManager.getFavourites(this).size.let { if (it == 0) "None" else "$it" } }) { pickFavourites() }
            if (Xbox.known(this)) vrow("Xbox on Home", { onOff(Prefs.bool(this, Xbox.SHOW, true)) }) {
                Prefs.setBool(this, Xbox.SHOW, !Prefs.bool(this, Xbox.SHOW, true)); AppListHelper.invalidate(); refreshValues()
            }
            if (Xbox.known(this) && LgTv.maybeOurs(this)) vrow("Xbox Input", { hdmi(Prefs.string(this, Xbox.HDMI)) }) {
                choose("Xbox Input", listOf("", "HDMI_1", "HDMI_2", "HDMI_3", "HDMI_4").map { it to hdmi(it) }, Prefs.string(this, Xbox.HDMI).orEmpty()) {
                    Prefs.setString(this, Xbox.HDMI, it.ifEmpty { null })
                }
            }
            vrow("Wallpaper", { WallpaperLibrary.describe(this) }) { pickWallpaper() }
        }
        footnote("Each person has their own dock, favourites, wallpaper, watch history and recommendations. Tip: hold OK on any app to favourite it or move it in the dock.")

        section("Widgets")
        group {
            toggleRow("Weather", Prefs.W_WEATHER)
            toggleRow("Calendar", Prefs.W_CALENDAR)
            toggleRow("Now Playing", Prefs.W_MUSIC)
            toggleRow("Continue Watching", Prefs.W_RECENT)
        }
        group {
            vrow("Weather Location", { Weather.getCity(this) ?: "Automatic" }) { editCity() }
            vrow("Temperature", { if (Weather.isFahrenheit(this)) "°F" else "°C" }) { Weather.setFahrenheit(this, !Weather.isFahrenheit(this)); refreshValues() }
            vrow("Calendar Link", { if (CalendarFeed.getUrl(this) != null) "Connected" else "Not Set" }) { editCalendar() }
            vrow("Now Playing Access", { if (NowPlaying.hasAccess(this)) "Allowed" else "Not Allowed" }) {
                open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), "Notification access settings")
            }
        }
        footnote("Calendar: paste your calendar’s private iCal link (easiest from the iPhone remote’s More tab). Now Playing needs Notification Access for Minimal Launcher.")

        section("Ambient & Screen Saver")
        group {
            vrow("Start Ambient", { "" }, chevron = true) { AmbientActivity.start(this, AmbientActivity.AMBIENT) }
            vrow("Start Aerial", { "" }, chevron = true) { AmbientActivity.start(this, AmbientActivity.AERIAL) }
            vrow("Sleep Clock", { "" }, chevron = true) { AmbientActivity.start(this, AmbientActivity.SLEEP) }
        }
        group {
            vrow("Ambient Sound", { Soundscape.title(this) }) {
                choose("Ambient Sound", Soundscape.KINDS, Soundscape.kind(this)) { Prefs.setString(this, "soundscape", it) }
            }
            vrow("When Idle, Show", { if (Prefs.idleAfter(this) == 0) "Nothing" else AmbientActivity.title(Prefs.idleMode(this)) }) {
                choose("When Idle, Show", listOf(AmbientActivity.AMBIENT to "Ambient", AmbientActivity.AERIAL to "Aerial", AmbientActivity.SLEEP to "Sleep Clock", "none" to "Nothing"),
                    if (Prefs.idleAfter(this) == 0) "none" else Prefs.idleMode(this)) { v ->
                    if (v == "none") Prefs.setInt(this, "idle_after", 0) else {
                        Prefs.setString(this, "idle_mode", v)
                        if (Prefs.idleAfter(this) == 0) Prefs.setInt(this, "idle_after", 10)
                    }
                }
            }
            vrow("Start After", { mins(Prefs.idleAfter(this)) }) {
                choose("Start After", listOf(5, 10, 15, 30, 60, 0).map { "$it" to mins(it) }, "${Prefs.idleAfter(this)}") { Prefs.setInt(this, "idle_after", it.toInt()) }
            }
            vrow("Dim Home Screen After", { mins(Prefs.dimAfter(this)) }) {
                choose("Dim Home Screen After", listOf(1, 2, 5, 10, 0).map { "$it" to mins(it) }, "${Prefs.dimAfter(this)}") { Prefs.setInt(this, "dim_after", it.toInt()) }
            }
            vrow("Stay On For", { Prefs.ambientHours(this).let { if (it == 0) "No Limit" else if (it == 1) "1 Hour" else "$it Hours" } }) {
                choose("Stay On For", listOf("1" to "1 Hour", "2" to "2 Hours", "4" to "4 Hours", "8" to "8 Hours", "0" to "No Limit"), "${Prefs.ambientHours(this)}") {
                    Prefs.setInt(this, "ambient_hours", it.toInt())
                }
            }
        }
        footnote("After “Stay On For”, Ambient and Aerial fade to the dark sleep clock and the TV can turn itself off as usual.")
        group {
            vrow("Ambient Pictures", { sourceName(Prefs.ambientSource(this)) }) {
                choose("Ambient Pictures", listOf("aerial", "art", "album", "builtin").map { it to sourceName(it) }, Prefs.ambientSource(this)) {
                    Prefs.setString(this, "ambient_source", it)
                }
            }
            vrow("Landscape Category", { PhotoSources.aerialCategories.firstOrNull { it.id == Prefs.aerialCategory(this) }?.title ?: "Mountains" }) {
                choose("Landscape Category", PhotoSources.aerialCategories.map { it.id to it.title }, Prefs.aerialCategory(this)) {
                    Prefs.setString(this, ProfileManager.scope(this, "aerial_category"), it)   // each profile its own
                }
            }
            vrow("Show Location", { onOff(Prefs.showLocation(this)) }) { Prefs.setBool(this, "show_location", !Prefs.showLocation(this)); refreshValues() }
            vrow("Music Visualiser", { onOff(Prefs.visualiser(this)) }) { toggleVisualiser() }
            vrow("System Screen Saver", { "" }, chevron = true) { open(Intent(Settings.ACTION_DREAM_SETTINGS), "Screen saver settings") }
        }
        footnote("Landscapes and artwork download once over Wi-Fi (Wikimedia Commons featured pictures; public-domain paintings from the Art Institute of Chicago). The visualiser sways gently with the music. The microphone is only used after you press the mic button or choose Speak.")

        section("Cinema Mode")
        group {
            vrow("Do Not Disturb", {
                when {
                    !Prefs.cinemaDnd(this) -> "Off"
                    CinemaMode.hasDndAccess(this) -> "On"
                    else -> "Needs Access"
                }
            }) {
                if (Prefs.cinemaDnd(this) && !CinemaMode.hasDndAccess(this)) {
                    open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), "Do Not Disturb access settings")
                } else {
                    Prefs.setBool(this, "cinema_dnd", !Prefs.cinemaDnd(this)); refreshValues()
                }
            }
            vrow("Lights Down", { onOff(Prefs.cinemaLights(this)) }) { Prefs.setBool(this, "cinema_lights", !Prefs.cinemaLights(this)); refreshValues() }
        }
        footnote("The film button on the home screen dims everything, silences notifications, dims your lights to 12%, shows a cinema clock and opens Watch on All Films. Press it again to undo.")

        section("Live TV")
        group {
            vrow("Share with Claude", { onOff(Diag.enabled(this)) }) {
                Diag.setEnabled(this, !Diag.enabled(this)); refreshValues()
                if (Diag.enabled(this)) GlassUi.toast(this, "On - Claude can now see the tuning log and TiviMate’s screen")
            }
            vrow("Speed Test", { "" }, chevron = true) { runSpeedTest() }
            vrow("Clear Live TV History", { "" }, chevron = true) {
                GlassDialog(this).title("Clear Live TV History?").message("Forgets the channels you’ve watched (Recently Watched), for every profile on this TV.")
                    .button("Clear", GlassDialog.Style.DESTRUCTIVE) { val n = ResumeStore.clearLiveEverywhere(this); GlassUi.toast(this, if (n > 0) "Live TV history cleared" else "Nothing to clear") }
                    .button("Cancel").show()
            }
            vrow("Speed Log", { "" }, chevron = true) {
                GlassDialog(this).title("Speed Log").message(Perf.text().takeLast(3500))
                    .button("Done", GlassDialog.Style.BOLD).show()
            }
            vrow("Dodgy Box Login", { if (Xtream.isSetUp(this)) "Signed In" else "Not Set Up" }) { editProviderLogin() }
            vrow("Recordings", { Recordings.shown(this).size.let { if (it == 0) "" else "$it" } }, chevron = true) { manageRecordings() }
            vrow("TV Guide", { if (LiveGuide.customUrl(this) != null) "Your Guide Link" else "Freeview" }) { editGuide() }
            vrow("TiviMate Tuning Log", { "" }, chevron = true) {
                GlassDialog(this).title("TiviMate Tuning Log")
                    .message(TiviTuner.logText().takeLast(9000).let { if (it.length < 300) it + "\n\n(Long logs scroll - use Up/Down.)" else it })
                    .button("Done", GlassDialog.Style.BOLD).show()
            }
        }
        footnote("Share with Claude: while it’s on, the tuning log and a snapshot of TiviMate’s screen are sent to a private mailbox so Claude can see what’s going wrong and try channel picks for you. Nothing from other apps and never any passwords. Turn it off and nothing is sent.")
        footnote("Sign in with your TV provider’s login (server, username, password - the same as in TiviMate › Settings › Playlists) and channels, films and series play straight away in the app. The login stays on this TV. Without it, the app works through TiviMate.")

        section("iPhone Remote")
        group {
            vrow("iPhone Remote", { onOff(RemoteService.isEnabled(this)) }) {
                RemoteService.setEnabled(this, !RemoteService.isEnabled(this)); refreshValues()
                if (RemoteService.isEnabled(this)) showRemoteQr()
            }
            vrow("Connect iPhone", { "" }, chevron = true) {
                if (!RemoteService.isEnabled(this)) RemoteService.setEnabled(this, true)
                refreshValues(); showRemoteQr()
            }
        }
        footnote("Works over your home Wi-Fi: touchpad, buttons, volume, typing, apps, modes and uploading your own photos. For full control of other apps, also turn on the Accessibility Service above.")

        section("Video and Audio")
        group {
            // Apple TV's Match Content: the TV switches to the film's frame rate (a second of black while it does).
            vrow("Match Frame Rate", { if (Prefs.bool(this, "match_frame_rate", true)) "On" else "Off" }) {
                Prefs.setBool(this, "match_frame_rate", !Prefs.bool(this, "match_frame_rate", true)); refreshValues()
            }
            vrow("Audio Output", { audioOutput() }, chevron = true) { pickAudioOutput() }
            vrow("Morgan's Subtitles", { onOff(Prefs.bool(this, "our_subs", true)) }) { Prefs.setBool(this, "our_subs", !Prefs.bool(this, "our_subs", true)); refreshValues() }
            vrow("Audio Format", { formatName(Prefs.string(this, "audio_format") ?: "auto") }, chevron = true) { pickAudioFormat() }
            vrow("Speakers", { when (Prefs.string(this, "speakers")) { "tv" -> "TV Speakers"; "projector" -> "Projector"; else -> "Soundbar (Surround)" } }, chevron = true) { pickSpeakers() }
            row("Equalizer", chevron = true) { startActivity(Intent(this, EqActivity::class.java)) }
            vrow("Enhance Dialogue", { dlgName(SoundProfile.dialogueLevel(this)) }, chevron = true) { pickDialogue() }
            vrow("Reduce Loud Sounds", { onOff(SoundProfile.get(this).level) }) {
                SoundProfile.save(this, SoundProfile.get(this).let { it.copy(level = !it.level) }); refreshValues()
            }
            vrow("Sound Check", { if (SoundProfile.calibrated(this)) "Tuned" else "Not set up" }, chevron = true) { soundCheckInfo() }
            vrow("Audio Language", { langName(Prefs.string(this, "audio_lang") ?: "auto") }, chevron = true) { pickLanguage() }
        }
        footnote("Like Apple TV. Auto sends Dolby surround straight to a soundbar that supports it. Enhance Dialogue, Reduce Loud Sounds and Sound Check shape everything the TV decodes itself - choose “Decode on TV” to use them on Dolby programmes too. These apply to films, episodes and live TV in the built-in player, for this profile.")
        group {
            vrow("Navigation Clicks", { onOff(Prefs.bool(this, "nav_clicks", true)) }) { Prefs.setBool(this, "nav_clicks", !Prefs.bool(this, "nav_clicks", true)); refreshValues() }
            vrow("Sound Effects", { onOff(Prefs.sounds(this)) }) { Prefs.setBool(this, "sounds", !Prefs.sounds(this)); refreshValues() }
        }

        section("Projector")
        group {
            // Projector Mode: tunes the launcher for a projected image in a dark room (vignette + safe-area + smooth film playback).
            vrow("Projector Mode", { onOff(Prefs.bool(this, "projector_mode", false)) }) {
                val now = !Prefs.bool(this, "projector_mode", false)
                Prefs.setBool(this, "projector_mode", now)
                if (now) Prefs.setBool(this, "match_frame_rate", true)     // smooth 24p films matter most on a big image
                refreshValues(); recreate()
            }
            vrow("Edge Softening (Vignette)", { if (!Prefs.bool(this, "projector_mode", false)) "Projector Mode off" else lvlName(Prefs.int(this, "proj_vignette", 3)) }) {
                if (!Prefs.bool(this, "projector_mode", false)) { GlassUi.toast(this, "Turn Projector Mode on first"); return@vrow }
                Prefs.setInt(this, "proj_vignette", (Prefs.int(this, "proj_vignette", 3) + 2) % 8); refreshValues(); recreate()
            }
            vrow("Safe-Area Margin", { if (!Prefs.bool(this, "projector_mode", false)) "Projector Mode off" else Prefs.int(this, "proj_margin", 0).toString() + "%" }) {
                if (!Prefs.bool(this, "projector_mode", false)) { GlassUi.toast(this, "Turn Projector Mode on first"); return@vrow }
                Prefs.setInt(this, "proj_margin", (Prefs.int(this, "proj_margin", 0) + 2) % 8); refreshValues(); recreate()
            }
            // The projector's own picture/resolution/HDR screen (DroidLogic firmware - the only picture controls it exposes).
            row("Picture & Display", chevron = true) { open(Intent("android.settings.DISPLAY_SETTINGS"), "Display settings") }
            // The projector's own sound screen.
            row("Projector Sound Output", chevron = true) {
                try { startActivity(Intent().setClassName("com.droidlogic.tv.settings", "com.droidlogic.tv.settings.SoundActivity")) }
                catch (e: Exception) { open(Intent(Settings.ACTION_SOUND_SETTINGS), "Sound settings") }
            }
            row("Firmware Update", chevron = true) { open(Intent(Settings.ACTION_SETTINGS), "TV settings") }
        }
        footnote("For the best picture on a projector: use a matte screen rather than a wall, watch in a dark room, square the projector up and turn keystone correction off (autofocus on), keep the firmware updated, and wire it with Ethernet for steady streaming. The laser shimmer (speckle) is a property of the laser itself - a matte screen reduces it; no setting removes it. Set Speakers to Projector above for clear sound from its built-in speakers.")

        section("Feel")
        group {
            vrow("Ambient Lighting", { onOff(Prefs.ambientLight(this)) }) { Prefs.setBool(this, "ambient_light", !Prefs.ambientLight(this)); refreshValues() }
        }
        footnote("Ambient lighting makes the wallpaper a little darker in the evening and at night. Haptic feedback isn’t possible: TV remotes have no vibration motor.")

        section("Open Automatically")
        group {
            homeRow = row("Instead of Google TV Home") { AutoLaunch.setEnabled(this, !AutoLaunch.isEnabled(this)); refreshValues() }
            bootRow = row("When the TV Turns On") { AutoLaunch.setOnBoot(this, !AutoLaunch.onBoot(this)); refreshValues() }
            wakeRow = row("When Waking from Sleep") { AutoLaunch.setOnWake(this, !AutoLaunch.onWake(this)); refreshValues() }
            accessibilityRow = row("Accessibility Service") { accessibilityPressed() }
            usageRow = row("Usage Access") {
                if (!tryOpen(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName"))))
                    open(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS), "Usage access settings")
            }
            overlayRow = row("Display Over Other Apps") {
                open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                    "\"Display over other apps\"")
            }
        }
        autoStatus = footnote("")
        autoDiag = footnote("", mono = true)

        section("Claude")
        group {
            claudeKeyRow = row("API Key") { showClaudeKeyDialog() }
            row("Open Claude", chevron = true) { startActivity(Intent(this, ClaudeActivity::class.java)) }
        }
        footnote("Ask Claude questions on your TV with the remote or your voice. Uses your own Anthropic API key, billed per question.")

        section("Govee Lights")
        group {
            keyRow = row("API Key") { showApiKeyDialog() }
            devicesRow = row("Devices") { refreshDevices() }
        }
        devicesNote = footnote("")

        section("Philips Lights")
        group {
            vrow("TV Colour Lights", { onOff(PhilipsLights.syncOn(this)) }) {
                if (PhilipsLights.room(this) == null) findLights(thenTurnOn = true)
                else {
                    PhilipsLights.setSync(this, !PhilipsLights.syncOn(this)); refreshValues()
                }
            }
            vrow("Cinema Room", { onOff(CinemaRoom.enabled(this)) }) {
                if (PhilipsLights.room(this) == null) findLights(thenTurnOn = false)
                else { Prefs.setBool(this, "cinema_room", !Prefs.bool(this, "cinema_room", true)); refreshValues() }
            }
            vrow("Wallpaper Lights", { onOff(Prefs.bool(this, "wallpaper_lights", true)) }) { Prefs.setBool(this, "wallpaper_lights", !Prefs.bool(this, "wallpaper_lights", true)); refreshValues() }
            vrow("Calibrate Lights", { "" }, chevron = true) { startActivity(android.content.Intent(this, CalibrateActivity::class.java)) }
            vrow("Lights Brightness", { arrayOf("Low", "Medium", "High")[Prefs.int(this, "lights_bright", 1).coerceIn(0, 2)] }) {
                Prefs.setInt(this, "lights_bright", (Prefs.int(this, "lights_bright", 1) + 1) % 3); refreshValues()
            }
            vrow("Lights Style", { arrayOf("Calm", "Balanced", "Intense")[Prefs.int(this, "lights_style", 1).coerceIn(0, 2)] }) {
                Prefs.setInt(this, "lights_style", (Prefs.int(this, "lights_style", 1) + 1) % 3); refreshValues()
            }
            vrow("Auto Subtitles", { onOff(Prefs.bool(this, "auto_subs", true)) }) { Prefs.setBool(this, "auto_subs", !Prefs.bool(this, "auto_subs", true)); refreshValues() }
            vrow("Night Sound", { onOff(Prefs.bool(this, "night_sound", true)) }) { Prefs.setBool(this, "night_sound", !Prefs.bool(this, "night_sound", true)); VirtualSurround.nightAllowed = Prefs.bool(this, "night_sound", true); refreshValues() }
            vrow("Still Watching?", { onOff(Prefs.bool(this, "sleep_check", true)) }) { Prefs.setBool(this, "sleep_check", !Prefs.bool(this, "sleep_check", true)); refreshValues() }
            vrow("4D Mode", { onOff(Prefs.bool(this, "fourd_mode", true)) }) { Prefs.setBool(this, "fourd_mode", !Prefs.bool(this, "fourd_mode", true)); refreshValues() }
            vrow("Lights", { PhilipsLights.summary(this) }) { findLights(thenTurnOn = false) }
        }
        footnote("Wallpaper Lights: on the home screen the room slowly takes on the colours of the photo showing. Pausing a film brings the lights up to a soft warm glow; pressing play lets the film's colours back in.")
        footnote("Morgan's Subtitles: when a film or episode has no subtitles in its file, the TV makes them itself from the film's own dialogue, as you watch (turn them on in the player's Subtitles menu). Nothing leaves the TV. The speech model (about 100 MB, free and open-source) downloads the first time; a finished film is kept in your shared library, so every TV has it straight away next time.")
        footnote("Auto Subtitles: when music or explosions drown out the voices (in 5.1 films and shows with subtitles), the subtitles appear for that line, then fade away. Night Sound: from 10 pm to 7 am loud bangs are evened out and quiet voices lifted. Still Watching?: late at night, after 90 minutes with nothing pressed, the TV checks - if you've nodded off, sound and lights fade over a minute, it pauses where you were, and the lights switch off.")
        footnote("Calibrate Lights: the screen turns white and the lights show their white beside it - make them match with the remote (the wall's paint and the bulbs themselves tint the light). Films the TV can't read the picture of (10-bit, or ones that would drop frames) get lights that follow the soundtrack in the film's colour instead.")
        footnote("Lights Down: in Night Mode and Cinema Mode the Philips lights switch off and the Govee strip drops to its lowest glow; they come back as they were when both are off.")
        footnote("Lights Style: Calm drifts gently and only reacts to big moments; Balanced follows the film and catches flashes like police lights; Intense reacts to every flicker.")
        footnote("Cinema Room: when a film starts the lights glide into its colours under a \"Now Showing\" card, notifications go quiet, and at the credits the house lights come up - then everything goes back as it was.")
        footnote("While a film, show or channel plays in the launcher, your Philips lights take on the colours on screen, then go back to how they were. Works with the launcher's own player (Dodgy Box, live TV, recordings) - Netflix and other apps don't let any app see their picture.")

        section("Copy to Another TV")
        group {
            row("Activation Code", chevron = true) { activationCode() }
            row("Manage TVs", chevron = true) { Fleet.manage(this) }
            vrow("Keep Profiles in Step", { Sync.code(this)?.let { "On · " + Sync.pretty(it) } ?: "Off" }) { syncSettings() }
            row("Send This TV’s Setup", chevron = true) { sendSetup() }
            row("Get Setup From Another TV", chevron = true) { receiveSetup() }
        }
        footnote("Makes another TV an exact copy of this one - profiles, lists, settings and the Dodgy Box login. You get a code here, type it on the other TV, and it copies over. The copy is locked with the code, works once, and is deleted after an hour.")

        section("Account Type")
        group {
            vrow("This Profile Is", { if (isBase(this)) "Base" else "Master" }) { switchAccountType() }
            vrow("Kids Profile", { if (Kids.isOn(this)) "On" else "Off" }) { switchKids() }
        }
        footnote(if (base) "Base shows the everyday settings. To see everything, switch to Master (needs the PIN)."
                 else "Master shows every setting. Base hides the technical ones (Dodgy Box login, remote, Claude, lights, copying) - good for family profiles. Each profile has its own type.")

        section("System")
        group {
            row("Wi-Fi", chevron = true) { open(Intent(Settings.ACTION_WIFI_SETTINGS), "Wi-Fi settings") }
            row("Display & Sound", chevron = true) { open(Intent(Settings.ACTION_DISPLAY_SETTINGS), "Display settings") }
            row("Apps", chevron = true) { open(Intent(Settings.ACTION_APPLICATION_SETTINGS), "App settings") }
            row("All TV Settings", chevron = true) { open(Intent(Settings.ACTION_SETTINGS), "TV settings") }
        }

        section("About")
        group {
            row("Check for Updates", chevron = true) { checkForUpdates() }
            row("Health Check", chevron = true) { Health.show(this) }
            row("Speech Credits", chevron = true) {
                GlassDialog(this).title("Speech Credits").message("Morgan's Subtitles and voice are heard on this TV by Parakeet TDT-CTC 110M, by NVIDIA NeMo and Suno.ai " +
                    "(licence CC BY 4.0, creativecommons.org/licenses/by/4.0), in the smaller version made by the sherpa-onnx project, or by Moonshine Base and Moonshine Tiny by Useful Sensors (MIT licence). The Ring doorbell link isn’t made or supported by Ring; it follows ring-client-api by Dusty Greif and push-receiver by Matthieu Lemoine (MIT licence).")
                    .button("Done", GlassDialog.Style.BOLD).show()
            }
            row("Photo Credits", chevron = true) {
                GlassDialog(this).title("Photo Credits").message(getString(R.string.wallpaper_credits))
                    .button("Done", GlassDialog.Style.BOLD).show()
            }
        }
        footnote("Minimal Launcher · personal build")

        buildCategories()
        if (GoveeHelper.getApiKey(this) != null) refreshDevices()
    }

    private var learnRow: Row? = null

    private fun coachTarget(name: String): View? = when (name) { "learnRow" -> learnRow?.view; "list" -> list; else -> null }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (Coach.onKey(this, event) { coachTarget(it) }) return true
        if (::pageScroll.isInitialized && pageKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        refreshValues() // e.g. coming back from the accessibility settings
        Coach.resume(this, "settings") { coachTarget(it) }
    }

    private fun refreshValues() {
        val active = ProfileManager.getActiveProfile(this)
        profileRow.value.text = active
        val pinned = ProfileManager.getPinnedApps(this, active).size
        dockRow.value.text = if (pinned == 0) "Automatic" else "$pinned chosen"

        fun onOff(b: Boolean) = if (b) "On" else "Off"
        homeRow.value.text = onOff(AutoLaunch.isEnabled(this))
        bootRow.value.text = onOff(AutoLaunch.onBoot(this))
        wakeRow.value.text = onOff(AutoLaunch.onWake(this))
        val serviceOn = HomeRedirectService.isServiceEnabled(this)
        accessibilityRow.value.text = when {
            HomeRedirectService.instance != null -> "On"
            serviceOn -> "On · Not Running"
            else -> "Off"
        }
        overlayRow.value.text = if (Settings.canDrawOverlays(this)) "Allowed" else "Not Allowed"
        usageRow.value.text = if (AppWatchService.hasUsageAccess(this)) "Allowed" else "Not Allowed"
        AppWatchService.startIfNeeded(this)
        val anyWanted = AutoLaunch.isEnabled(this) || AutoLaunch.onBoot(this) || AutoLaunch.onWake(this)
        autoStatus.text = when {
            !anyWanted -> "All off: the Google TV home screen shows as normal."
            serviceOn -> "Ready. Google TV has no setting to change the home app, so the accessibility service opens Minimal Launcher for you."
            AppWatchService.canRun(this) -> "Ready (backup method). Usage Access lets Minimal Launcher spot the Google TV home screen and open itself instead."
            else -> "Turn on ONE of these:\n\u2022 Accessibility Service (opens this app\u2019s switch directly), or\n\u2022 if your TV\u2019s accessibility page doesn\u2019t work: allow both Usage Access and Display Over Other Apps."
        }
        autoDiag.text = RedirectDiag.summary(this)
        keyRow.value.text = if (GoveeHelper.getApiKey(this) != null) "Set" else "Not Set"
        claudeKeyRow.value.text = if (ClaudeChat.getApiKey(this) != null) "Set" else "Not Set"
        refreshers.forEach { it() }
    }

    // ---------- Dialogs ----------

    private fun showClaudeKeyDialog() {
        val d = GlassDialog(this)
            .title("Claude API Key")
            .message("Create a key at console.anthropic.com › API Keys and enter it here. It stays on this TV.")
            .input("sk-ant-…", ClaudeChat.getApiKey(this).orEmpty(), secret = true)
        d.button("Save", GlassDialog.Style.BOLD) {
            ClaudeChat.setApiKey(this, d.inputText)
            refreshValues()
        }
        if (ClaudeChat.getApiKey(this) != null) {
            d.button("Remove Key", GlassDialog.Style.DESTRUCTIVE) {
                ClaudeChat.setApiKey(this, null)
                refreshValues()
            }
        }
        d.button("Cancel")
        d.show()
    }

    private fun showProfilePicker() {
        val profiles = ProfileManager.getProfiles(this)
        val active = ProfileManager.getActiveProfile(this)
        val d = GlassDialog(this).title("Profile").message("Each person has their own dock apps.").scrolling()
        for (p in profiles) {
            d.button(if (p == active) "$p  ✓" else p, if (p == active) GlassDialog.Style.BOLD else GlassDialog.Style.NORMAL) {
                Kids.guardLeave(this, p) { ProfileManager.setActiveProfile(this, p); refreshValues() }
            }
        }
        d.button("Add Person…") { showAddProfile() }
        if (profiles.size > 1) {
            d.button("Delete “$active”", GlassDialog.Style.DESTRUCTIVE) {
                GlassDialog(this).title("Delete “$active”?")
                    .message("Their dock apps will be forgotten.")
                    .button("Delete", GlassDialog.Style.DESTRUCTIVE) {
                        ProfileManager.removeProfile(this, active); refreshValues()
                        GlassUi.toast(this, "Deleted $active")
                    }
                    .button("Cancel", GlassDialog.Style.BOLD)
                    .focusButton(1)
                    .show()
            }
        }
        d.button("Cancel", GlassDialog.Style.BOLD)
        d.focusButton(profiles.indexOf(active).coerceAtLeast(0)).show()
    }

    private fun showAddProfile() {
        val d = GlassDialog(this)
        d.title("Add Person").message("Enter a name for the new profile.").input("Name")
            .button("Add", GlassDialog.Style.BOLD) {
                val name = d.inputText.replace(",", " ").trim()
                if (name.isEmpty()) return@button
                ProfileManager.addProfile(this, name)
                ProfileManager.setActiveProfile(this, name)
                refreshValues()
                GlassUi.toast(this, "Switched to $name")
            }
            .button("Cancel")
            .show()
    }

    private fun showDockAppsPicker() {
        val active = ProfileManager.getActiveProfile(this)
        val pinned = ProfileManager.getPinnedApps(this, active).toMutableSet()
        val d = GlassDialog(this).title("Dock Apps")
            .message("Choose the apps for $active’s dock. Up to 9 fit; with none chosen, the dock shows your first 9 apps.")
            .scrolling()
        for (app in AppListHelper.loadLaunchableTvApps(this)) {
            d.toggle(app.label, app.packageName in pinned) {
                if (!pinned.add(app.packageName)) pinned.remove(app.packageName)
                ProfileManager.setPinnedApps(this, active, pinned)
                refreshValues()
            }
        }
        d.button("Done", GlassDialog.Style.BOLD).show()
    }

    private fun showApiKeyDialog() {
        val d = GlassDialog(this)
        d.title("Govee API Key")
            .message("Use the key Govee emailed you. To get one: Govee Home app › Profile › Settings › Apply for API Key.")
            .input("API key", GoveeHelper.getApiKey(this).orEmpty(), secret = true)
            .button("Save", GlassDialog.Style.BOLD) {
                GoveeHelper.setApiKey(this, d.inputText)
                refreshValues()
                refreshDevices()
            }
            .button("Cancel")
            .show()
    }

    private fun refreshDevices() {
        if (GoveeHelper.getApiKey(this) == null) {
            devicesRow.value.text = "—"
            devicesNote.text = "Add your API key to control Govee lights from the home screen."
            return
        }
        devicesRow.value.text = "Checking…"
        devicesNote.text = ""
        GoveeHelper.listDevices(this) { devices, error ->
            when {
                !devices.isNullOrEmpty() -> {
                    devicesRow.value.text = if (devices.size == 1) "1 light" else "${devices.size} lights"
                    devicesNote.text = devices.joinToString("\n") { "${it.name}  ·  ${if (it.isOn) "On" else "Off"}" } +
                        "\n\nThey appear next to the moon button on the home screen."
                }
                else -> {
                    devicesRow.value.text = if (devices == null) "Error" else "None Found"
                    devicesNote.text = error ?: "No devices found."
                }
            }
        }
    }

    /** Jumps straight to this app's switch, skipping the accessibility list page. */
    /** One press: switch it on directly if allowed, otherwise go straight to its on/off page. */
    private fun accessibilityPressed() {
        if (HomeRedirectService.isServiceEnabled(this) || SelfEnable.canSelfEnable(this)) {
            if (!HomeRedirectService.isServiceEnabled(this)) SelfEnable.enableAll(this)
            handler.postDelayed({ refreshValues(); showAccessibilityCheck() }, 1500)
            return
        }
        if (SelfEnable.enableAll(this)) {
            GlassUi.toast(this, "Accessibility Service turned on")
            handler.postDelayed({ refreshValues() }, 800)
            return
        }
        GlassDialog(this).title("Turn On Accessibility Service")
            .message("Open its on/off switch now, or set it up once so Minimal Launcher turns it on by itself from now on.")
            .button("Open the Switch", GlassDialog.Style.BOLD) { openAccessibilitySwitch() }
            .button("Turn On Automatically…") { showSelfEnableSteps() }
            .button("Cancel")
            .show()
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    /** What Android actually has set, so a photo shows why it isn't working. */
    private fun showAccessibilityCheck() {
        val cr = contentResolver
        val enabledList = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        val master = try { Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED) } catch (e: Exception) { -1 }
        val running = HomeRedirectService.instance != null
        val msg = buildString {
            append(if (running) "✓ Running - Live TV can switch TiviMate channels.\n\n" else "✗ Not running.\n\n")
            append("Switched on in Android: ").append(if (HomeRedirectService.isServiceEnabled(this@SettingsActivity)) "yes" else "no").append('\n')
            append("Accessibility master switch: ").append(master).append('\n')
            append("Can switch itself on (ADB permission): ").append(if (SelfEnable.canSelfEnable(this@SettingsActivity)) "yes" else "no").append('\n')
            append("Android ").append(android.os.Build.VERSION.SDK_INT).append('\n')
            append("Enabled services: ").append(enabledList ?: "none").append("\n\n")
            append(RedirectDiag.summary(this@SettingsActivity))
            if (!running) append("\n\nIf it says switched on but not running, Android may be blocking it as a “restricted setting”. Fix with ADB:\nadb shell appops set com.morgan.minimallauncher ACCESS_RESTRICTED_SETTINGS allow\nthen restart the TV.")
        }
        GlassDialog(this).title("Accessibility Check").message(msg).button("Done", GlassDialog.Style.BOLD).show()
    }

    private fun showSelfEnableSteps() {
        val ip = RemoteServer.ip(this) ?: "TV-IP"
        GlassDialog(this).title("Turn On Automatically")
            .message("One-time setup from your iPhone - no computer needed. These steps are also on the iPhone remote (More tab) for copying.\n\n" +
                "1. On this TV: Settings › System › About › select “Android TV OS build” 7 times. Then Settings › System › Developer options › turn on “USB debugging”.\n\n" +
                "2. On your iPhone: install “iSH Shell” (free, App Store), open it and type:\n" +
                "apk add android-tools\n" +
                "adb connect $ip:5555\n\n" +
                "3. Choose “Allow” on the TV when it asks, then type on the iPhone:\n" +
                SelfEnable.ADB_COMMAND + "\n\n" +
                "4. Done. Minimal Launcher switches its Accessibility Service on itself (and Now Playing access), and turns it back on if it’s ever switched off. You can turn USB debugging off again.\n\n" +
                "If “adb connect” is refused: in Developer options turn on “Wireless debugging”, choose “Pair device with pairing code”, run “adb pair IP:PORT CODE” with what it shows, then “adb connect” to the IP:port on the Wireless debugging screen.")
            .button("Done", GlassDialog.Style.BOLD)
            .show()
    }

    private fun openAccessibilitySwitch() {
        val me = android.content.ComponentName(this, HomeRedirectService::class.java).flattenToString()
        if (android.os.Build.VERSION.SDK_INT >= 31 &&
            tryOpen(Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").putExtra(Intent.EXTRA_COMPONENT_NAME, me))) return
        open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), "Accessibility settings")
    }

    private fun tryOpen(intent: Intent): Boolean = try {
        startActivity(intent); true
    } catch (e: Exception) {
        false
    }

    private fun open(intent: Intent, what: String) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            GlassUi.toast(this, "$what isn’t available on this TV")
        }
    }

    /** Check GitHub now and install a newer version straight away (the automatic check waits until nobody is watching). */
    private fun checkForUpdates() {
        GlassUi.toast(this, "Checking for updates…")
        Updater.forceNow = true                          // you asked for it here: install now
        Updater.maybeUpdate(this, force = true, asked = true) { msg ->
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val text = when {
                    msg.startsWith("Up to date") -> "You’re on the latest version (1.${Updater.installedBuild(this)})."
                    msg.startsWith("Installing build") -> "Version 1.${msg.removePrefix("Installing build ").substringBefore(' ')} is installing. The launcher will restart in a moment" +
                        " - if Android asks, press Install."
                    msg.contains("hasn't allowed") -> "A new version is ready, but this TV needs to allow the launcher to install updates first (Settings › Apps › Special app access › Install unknown apps)."
                    msg.contains("download failed") -> "A new version is out but it didn’t download - check the internet and try again."
                    else -> msg
                }
                GlassDialog(this).title("Updates").message(text).button("OK", GlassDialog.Style.BOLD).show()
            }
        }
    }

    // ---------- Account type (Master / Base) ----------

    private fun isBase(c: android.content.Context) = Prefs.bool(c, ProfileManager.scope(c, "settings_base"), false)

    private fun setBase(on: Boolean) {
        Prefs.setBool(this, ProfileManager.scope(this, "settings_base"), on)
        recreate()
    }

    /** Kids on: children's channels and titles only, and leaving the profile needs the PIN. */
    private fun switchKids() {
        val pin = Prefs.string(this, "settings_pin")
        if (!Kids.isOn(this)) {
            fun on() { Kids.set(this, true); setBase(true); GlassUi.toast(this, "This is now a Kids profile") }
            if (pin == null) {
                val d = GlassDialog(this).title("Choose a PIN").message("4 numbers. You'll need it to leave the Kids profile or turn it off.").input("PIN", secret = true)
                d.button("Save", GlassDialog.Style.BOLD) {
                    val p = d.inputText.filter { it.isDigit() }
                    if (p.length < 4) { GlassUi.toast(this, "The PIN needs 4 numbers"); return@button }
                    Prefs.setString(this, "settings_pin", p.take(8)); on()
                }
                d.button("Cancel").show()
            } else GlassDialog(this).title("Make This a Kids Profile?")
                .message("Only children's channels, films and series. Leaving the profile or turning this off needs the PIN.")
                .button("Make Kids", GlassDialog.Style.BOLD) { on() }.button("Cancel").show()
        } else {
            val d = GlassDialog(this).title("Enter PIN").message("Enter the PIN to turn off Kids for this profile.").input("PIN", secret = true)
            d.button("Turn Off", GlassDialog.Style.BOLD) {
                if (pin == null || d.inputText.filter { it.isDigit() } == pin) { Kids.set(this, false); refreshValues(); GlassUi.toast(this, "Kids profile off") }
                else GlassUi.toast(this, "That PIN isn’t right")
            }
            d.button("Cancel").show()
        }
    }

    private fun switchAccountType() {
        val pin = Prefs.string(this, "settings_pin")
        if (!isBase(this)) {
            // Master -> Base. The first time, choose a PIN that's needed to switch back.
            if (pin == null) {
                val d = GlassDialog(this).title("Choose a PIN").message("4 numbers. You'll need it to switch a Base profile back to Master.").input("PIN", secret = true)
                d.button("Save", GlassDialog.Style.BOLD) {
                    val p = d.inputText.filter { it.isDigit() }
                    if (p.length < 4) { GlassUi.toast(this, "The PIN needs 4 numbers"); return@button }
                    Prefs.setString(this, "settings_pin", p.take(8))
                    setBase(true)
                }
                d.button("Cancel").show()
            } else {
                GlassDialog(this).title("Make This Profile Base?").message("The technical settings will be hidden for this profile. Switching back needs the PIN.")
                    .button("Make Base", GlassDialog.Style.BOLD) { setBase(true) }
                    .button("Cancel").show()
            }
        } else {
            val d = GlassDialog(this).title("Enter PIN").message("Enter the PIN to show every setting for this profile.").input("PIN", secret = true)
            d.button("Make Master", GlassDialog.Style.BOLD) {
                if (pin == null || d.inputText.filter { it.isDigit() } == pin) setBase(false)
                else GlassUi.toast(this, "That PIN isn’t right")
            }
            d.button("Cancel").show()
        }
    }

    // ---------- Video and Audio ----------

    private fun outputs(): List<Pair<String, Int>> {
        val am = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        return am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { d ->
            val name = when (d.type) {
                android.media.AudioDeviceInfo.TYPE_HDMI, android.media.AudioDeviceInfo.TYPE_HDMI_ARC -> "TV / Soundbar (HDMI)"
                android.media.AudioDeviceInfo.TYPE_HDMI_EARC -> "Soundbar (HDMI eARC)"
                android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "${d.productName} (Bluetooth)"
                android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER -> "${d.productName} (Bluetooth)"
                android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_USB_DEVICE -> "${d.productName} (USB)"
                android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "TV Speakers"
                else -> null
            }
            name?.let { it to d.type }
        }.distinctBy { it.first }
    }

    /** Where the sound goes now: Bluetooth if connected, otherwise HDMI. */
    private fun audioOutput(): String {
        val list = outputs()
        return (list.firstOrNull { it.first.contains("Bluetooth") } ?: list.firstOrNull())?.first ?: "TV"
    }

    private fun pickAudioOutput() {
        val list = outputs()
        val d = GlassDialog(this).title("Audio Output")
            .message("Playing through: ${audioOutput()}\n\nAvailable: " + list.joinToString(", ") { it.first } +
                "\n\nTo use headphones or a speaker, pair it in Bluetooth - the sound moves to it as soon as it connects.")
        d.button("Pair Bluetooth Headphones or Speakers", GlassDialog.Style.BOLD) {
            try { startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (e: Exception) { GlassUi.toast(this, "Bluetooth settings aren’t available") }
        }
        d.button("TV Sound Settings") {
            try { startActivity(android.content.Intent(android.provider.Settings.ACTION_SOUND_SETTINGS)) }
            catch (e: Exception) { try { startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS)) } catch (e2: Exception) {} }
        }
        d.button("Done").show()
    }

    private fun formatName(f: String) = when (f) { "decode" -> "Decode on TV"; "stereo" -> "Stereo Only"; "virtual" -> "Virtual Surround"; else -> "Auto" }

    /** Soundbar (surround, deep bass for its subwoofer) or the TV's own speakers (bass where they can play it). */
    private fun pickSpeakers() {
        val cur = Prefs.string(this, "speakers") ?: "soundbar"
        val d = GlassDialog(this).title("Speakers")
            .message("Soundbar (Surround): wide virtual surround with deep bass for a soundbar's subwoofer.\n" +
                "TV Speakers: tuned for a TV's own speakers - punchy bass they can play, virtual bass for the deep notes, clear voices.\n" +
                "Projector: for a projector's small built-in speakers - clear dialogue, virtual bass for the low notes they can't reach.")
        for ((id, name) in listOf("soundbar" to "Soundbar (Surround)", "tv" to "TV Speakers", "projector" to "Projector")) d.button(name + if (id == cur) "  ✓" else "") {
            Prefs.setString(this, "speakers", id)
            // The sound processing only runs when the TV decodes the sound: switch that on if it was off.
            val wasAuto = (Prefs.string(this, "audio_format") ?: "auto") == "auto"
            if (wasAuto) Prefs.setString(this, "audio_format", "virtual")
            refreshValues()
            GlassUi.toast(this, "Speakers: $name" + (if (wasAuto) " (Audio Format set to Virtual Surround)" else "") + " - from the next thing you play")
        }
        d.focusButton(listOf("soundbar","tv","projector").indexOf(cur).coerceAtLeast(0))
        d.button("Cancel").show()
    }

    private fun pickAudioFormat() {
        val cur = Prefs.string(this, "audio_format") ?: "auto"
        val d = GlassDialog(this).title("Audio Format")
            .message("Auto: Dolby goes straight to the soundbar (HDMI soundbars).\n" +
                "Decode on TV: all sound decoded here, so your sound settings work on everything.\n" +
                "Stereo Only: for TV speakers or headphones.\n" +
                "Virtual Surround: wide surround-style stereo with your sound settings - best for an optical soundbar.")
        for (f in listOf("auto", "decode", "stereo", "virtual")) d.button(formatName(f) + if (f == cur) "  ✓" else "", if (f == "auto") GlassDialog.Style.BOLD else GlassDialog.Style.NORMAL) {
            Prefs.setString(this, "audio_format", f); refreshValues()
            GlassUi.toast(this, "Audio Format: ${formatName(f)} - takes effect from the next thing you play")
        }
        d.focusButton(listOf("auto", "decode", "stereo", "virtual").indexOf(cur).coerceAtLeast(0))
        d.button("Cancel").show()
    }

    private fun dlgName(n: Int) = when (n) { 1 -> "Enhance"; 2 -> "Enhance More"; else -> "Off" }

    private fun pickDialogue() {
        val cur = SoundProfile.dialogueLevel(this)
        val d = GlassDialog(this).title("Enhance Dialogue")
            .message("Enhance makes voices more prominent with little change to the original mix. Enhance More makes them very prominent, but changes the mix more.")
        for (n in listOf(0, 1, 2)) d.button(dlgName(n) + if (n == cur) "  ✓" else "") { SoundProfile.setDialogueLevel(this, n); refreshValues() }
        d.button("Cancel").show()
    }

    private fun soundCheckInfo() {
        val s = SoundProfile.get(this)
        GlassDialog(this).title("Sound Check")
            .message(SoundProfile.describe(s) + "\n\nAutomatic: test tones play out of the TV and the sound is tuned for your setup - about 20 seconds.\n\n" +
                "Listening Test: a few “A or B?” choices on whatever’s playing (in the player: ↑ on the progress bar → Sound).")
            .button("Calibrate Automatically", GlassDialog.Style.BOLD) { startActivity(android.content.Intent(this, RoomCalibrationActivity::class.java)) }
            .button("Reset to the Original Sound") { SoundProfile.save(this, SoundProfile.Settings(0, 0, 0, s.dialogue, s.level, s.more)); refreshValues() }
            .button("Done").show()
    }

    private val LANGS = listOf("auto" to "Auto (TV Language)", "en" to "English", "fr" to "French", "es" to "Spanish", "de" to "German", "it" to "Italian",
        "pt" to "Portuguese", "pl" to "Polish", "nl" to "Dutch", "ar" to "Arabic", "hi" to "Hindi", "ja" to "Japanese", "ko" to "Korean", "zh" to "Chinese")
    private fun langName(code: String) = LANGS.firstOrNull { it.first == code }?.second ?: code

    private fun pickLanguage() {
        val cur = Prefs.string(this, "audio_lang") ?: "auto"
        val d = GlassDialog(this).title("Audio Language").message("Auto plays each programme in its original language. Choose a language to hear it dubbed when a film or episode has that soundtrack.").scrolling()
        for ((code, name) in LANGS) d.button(name + if (code == cur) "  ✓" else "") { Prefs.setString(this, "audio_lang", code); refreshValues() }
        d.button("Cancel").show()
    }

    // ---------- Categories down the left, one page at a time on the right (quicker than one long list) ----------

    private val pages = mutableListOf<Pair<String, List<View>>>()
    private var shownPage = -1
    private lateinit var pageScroll: ScrollView

    private fun buildCategories() {
        // Split the long list into pages, one per section.
        val all = (0 until list.childCount).map { list.getChildAt(it) }
        list.removeAllViews()
        var cur: MutableList<View>? = null
        var name = ""
        for (v in all) {
            val t = (v.tag as? String)?.takeIf { it.startsWith("section:") }?.removePrefix("section:")
            if (t != null) {
                cur?.let { if (it.any { x -> x.visibility == View.VISIBLE }) pages += name to it }
                name = t; cur = mutableListOf(); v.visibility = View.GONE   // the category name is on the left now
                cur.add(v)
            } else (cur ?: mutableListOf<View>().also { cur = it; name = "General" }).add(v)
        }
        cur?.let { if (it.any { x -> x.visibility == View.VISIBLE }) pages += name to it }
        pageScroll = list.parent as ScrollView
        // Soft edges top and bottom, and always a glimpse of the next row past the one you're on.
        pageScroll.setPadding(0, 0, 0, 0)
        list.setPadding(list.paddingLeft, dp(this, 40f), list.paddingRight, dp(this, 60f))
        pageScroll.isVerticalFadingEdgeEnabled = true; pageScroll.setFadingEdgeLength(dp(this, 46f))

        // The left column becomes the category list.
        val left = findViewById<View>(R.id.settingsIconTile).parent as LinearLayout
        left.removeAllViews()
        left.gravity = Gravity.CENTER_VERTICAL
        left.addView(GlassUi.text(this, "Settings", 26f, R.font.inter_semibold), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(this@SettingsActivity, 34f); marginStart = dp(this@SettingsActivity, 14f) })   // clear of the TV's edge
        // Which build is installed.
        left.addView(GlassUi.text(this, "Version 1.${Updater.installedBuild(this)}", 11.5f, R.font.inter_medium, 0x80FFFFFF.toInt()),
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(this@SettingsActivity, 5f); bottomMargin = dp(this@SettingsActivity, 10f); marginStart = dp(this@SettingsActivity, 15f) })
        val cats = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false
            setPadding(dp(context, 10f), dp(context, 8f), dp(context, 24f), dp(context, 40f)) }
        val catScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; clipChildren = false; clipToPadding = false
            isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(context, 30f))
            isFillViewport = false; addView(cats) }
        // The list melts away under the heading instead of running over it.
        left.clipChildren = true; left.clipToPadding = false
        (left.parent as? ViewGroup)?.let { it.clipChildren = false; it.clipToPadding = false }
        left.addView(catScroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(this@SettingsActivity, 24f) })
        pages.forEachIndexed { i, (title, _) ->
            val row = GlassUi.text(this, title, 14f, R.font.inter_medium, 0xCCFFFFFF.toInt()).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(context, 14f), 0, dp(context, 14f), 0)
                isFocusable = true; isClickable = true
                // Moving down the categories shows each page straight away; OK or Right goes into it.
                setOnFocusChangeListener { v, has ->
                    if (has) showPage(i)
                    Motion.spring(v, if (has) 1.04f else 1f)
                    paintCategories()
                }
                setOnClickListener { focusPage() }
                setOnKeyListener { _, k, e -> if (e.action == KeyEvent.ACTION_DOWN && k == KeyEvent.KEYCODE_DPAD_RIGHT) { focusPage(); true } else false }
            }
            cats.addView(row, LinearLayout.LayoutParams(dp(this, 216f), dp(this, 36f)).apply { bottomMargin = dp(this@SettingsActivity, 3f) })
        }
        catColumn = cats
        showPage(0)
        cats.post { cats.getChildAt(0)?.requestFocus() }
    }

    /** White pill on the category you're highlighting; a soft glass one on the page that's showing. */
    private fun paintCategories() {
        val cats = catColumn ?: return
        for (j in 0 until cats.childCount) {
            val t = cats.getChildAt(j) as? TextView ?: continue
            val focused = t.isFocused
            t.background = when {
                focused -> android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(this@SettingsActivity, 18f).toFloat(); setColor(0xF7FFFFFF.toInt()) }
                j == shownPage -> GlassUi.chosen(this, 18f)
                else -> null
            }
            t.setTextColor(if (focused) GlassUi.INK else if (j == shownPage) 0xFFFFFFFF.toInt() else 0xB3FFFFFF.toInt())
        }
    }

    private var catColumn: LinearLayout? = null

    private fun showPage(i: Int) {
        if (i == shownPage || i !in pages.indices) return
        shownPage = i
        list.removeAllViews()
        for (v in pages[i].second) { (v.parent as? ViewGroup)?.removeView(v); list.addView(v) }
        pageScroll.scrollTo(0, 0)
        list.alpha = 0f; list.animate().alpha(1f).setDuration(140).start()
        paintCategories()
    }

    private fun focusPage() {
        val first = list.getFocusables(View.FOCUS_DOWN).firstOrNull { it.isShown } ?: return
        first.requestFocus()
    }

    /** Back from inside a page goes back to its category, not out of Settings. */
    private fun pageKey(event: KeyEvent): Boolean {
        val f = currentFocus
        val inPage = f != null && f !== list && isInside(f, list)
        if (inPage && event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            catColumn?.getChildAt(shownPage)?.requestFocus(); return true
        }
        if (inPage && event.keyCode == KeyEvent.KEYCODE_BACK) return true
        return false
    }

    private fun isInside(v: View, parent: ViewGroup): Boolean {
        var p = v.parent
        while (p != null) { if (p === parent) return true; p = p.parent }
        return false
    }

    // ---------- Building blocks ----------

    private fun lvlName(n: Int) = when { n <= 0 -> "Off"; n <= 2 -> "Low"; n <= 4 -> "Medium"; else -> "High" }

    private fun section(title: String) {
        hideSection = base && title in ADVANCED
        list.addView(GlassUi.text(this, title, 13f, R.font.inter_semibold, 0xB8FFFFFF.toInt()).apply {
            tag = "section:$title"
            if (hideSection) visibility = View.GONE
        }, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(this@SettingsActivity, 16f)
            topMargin = dp(this@SettingsActivity, if (list.childCount == 0) 0f else 26f)
            bottomMargin = dp(this@SettingsActivity, 8f)
        })
    }

    private var currentGroup: LinearLayout? = null

    private fun group(build: () -> Unit) {
        val g = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Dark glass with the rows a little way in from its edge: the white highlight is a rounded bar that floats inside it.
            background = GlassUi.panel(this@SettingsActivity, 20f)
            clipChildren = false; clipToPadding = false
            setPadding(dp(context, 5f), dp(context, 5f), dp(context, 5f), dp(context, 5f))
        }
        currentGroup = g
        build()
        currentGroup = null
        if (hideSection) g.visibility = View.GONE
        list.addView(g, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(this@SettingsActivity, if (list.childCount > 0) 22f else 0f) })
    }

    private fun row(title: String, chevron: Boolean = false, onClick: () -> Unit): Row {
        val c = this
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GlassUi.rowBackground(c, 15f)
            setPadding(dp(c, 14f), 0, dp(c, 14f), 0)
            isFocusable = true
            isClickable = true
            contentDescription = title
            setOnClickListener { onClick() }
        }
        row.addView(GlassUi.rowText(c, title, 14f, R.font.inter_medium, GlassUi.primaryText()),
            LinearLayout.LayoutParams(0, -2, 1f))
        val value = GlassUi.rowText(c, "", 13f, R.font.inter_regular, GlassUi.secondaryText()).apply { maxWidth = dp(c, 260f); gravity = Gravity.END }
        row.addView(value, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 12f) })
        if (chevron) {
            row.addView(GlassUi.rowText(c, "›", 20f, R.font.inter_regular, GlassUi.secondaryText()),
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 10f) })
        }
        GlassUi.focusLift(row, if (currentGroup == null) 1.025f else 1.015f)
        if (base && title in ADVANCED_ROWS) row.visibility = View.GONE
        (currentGroup ?: list).addView(row, LinearLayout.LayoutParams(-1, dp(c, 42f)))
        return Row(row, value)
    }

    private fun footnote(text: String, mono: Boolean = false): TextView {
        val t = GlassUi.text(this, text, if (mono) 10.5f else 11.5f, R.font.inter_regular, 0x8CFFFFFF.toInt()).apply {
            if (mono) typeface = android.graphics.Typeface.MONOSPACE
            setLineSpacing(0f, 1.3f)
            if (hideSection) visibility = View.GONE
        }
        list.addView(t, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = dp(this@SettingsActivity, 16f)
            marginEnd = dp(this@SettingsActivity, 16f)
            topMargin = dp(this@SettingsActivity, 10f)
        })
        return t
    }

    // ---------- Helpers for the newer sections ----------

    /** A row whose value is read again whenever the screen refreshes. */
    private fun vrow(title: String, value: () -> String, chevron: Boolean = false, onClick: () -> Unit): Row {
        val r = row(title, chevron, onClick)
        refreshers += { r.value.text = value() }
        return r
    }

    private fun toggleRow(title: String, key: String) =
        vrow(title, { onOff(Prefs.widget(this, key)) }) { Prefs.setBool(this, key, !Prefs.widget(this, key)); refreshValues() }

    private fun onOff(b: Boolean) = if (b) "On" else "Off"

    private fun mins(m: Int) = when (m) { 0 -> "Never"; 60 -> "1 Hour"; 1 -> "1 Minute"; else -> "$m Minutes" }

    private fun sourceName(s: String) = when (s) {
        "aerial" -> "Landscapes"
        "art" -> "Artwork"
        "album" -> "My Photos"
        else -> "Built-in Photos"
    }

    /** A list of choices with a tick on the current one. */
    private fun hdmi(id: String?) = if (id.isNullOrEmpty()) "Automatic" else id.replace('_', ' ')

    private fun choose(title: String, options: List<Pair<String, String>>, current: String, onPick: (String) -> Unit) {
        val d = GlassDialog(this).title(title)
        if (options.size > 6) d.scrolling()
        for ((value, label) in options) {
            d.button(if (value == current) "$label  ✓" else label, if (value == current) GlassDialog.Style.BOLD else GlassDialog.Style.NORMAL) {
                onPick(value); refreshValues()
            }
        }
        d.focusButton(options.indexOfFirst { it.first == current }.coerceAtLeast(0))
        d.show()
    }

    /** Looks for Philips lights on the Wi-Fi and remembers them. */
    private fun findLights(thenTurnOn: Boolean) {
        GlassUi.toast(this, "Looking for your Philips lights…")
        val app = applicationContext
        Bg.run {
            val found = PhilipsLights.find(app)
            val ready = PhilipsLights.room(app) != null
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (thenTurnOn && ready) PhilipsLights.setSync(app, true)
                GlassUi.toast(this, when {
                    found == 0 -> "No Philips lights found - are they switched on and on the same Wi-Fi?"
                    !ready -> "Found your lights, but the TV doesn't have their WiZ key yet"
                    found == 1 -> "Found your Philips light"
                    else -> "Found your $found Philips lights"
                })
                refreshValues()
            }
        }
    }

    private fun pickWallpaper() {
        startActivity(Intent(this, WallpaperPickerActivity::class.java))
    }

    private fun pickFavourites() {
        val favs = ProfileManager.getFavourites(this)
        val d = GlassDialog(this).title("Favourites").message("Shown in the Favourites row below the dock.").scrolling()
        for (app in AppListHelper.loadLaunchableTvApps(this)) {
            d.toggle(app.label, app.packageName in favs) { ProfileManager.toggleFavourite(this, app.packageName); refreshValues() }
        }
        d.button("Done", GlassDialog.Style.BOLD).show()
    }

    private fun arrangeDock() {
        val all = AppListHelper.loadLaunchableTvApps(this)
        val byPkg = all.associateBy { it.packageName }
        val dock = ProfileManager.getDockOrder(this).ifEmpty { all.take(10).map { it.packageName } }
        val d = GlassDialog(this).title("Arrange Dock").message("Choose an app to move or remove.").scrolling()
        dock.mapNotNull { byPkg[it] }.forEachIndexed { i, app ->
            d.button("${i + 1}.  ${app.label}") { AppActions.menu(this, app, null, dock) { refreshValues(); arrangeDock() } }
        }
        d.button("Done", GlassDialog.Style.BOLD).show()
    }

    private fun editCity() {
        val d = GlassDialog(this).title("Weather Location").message("Enter a town or city, or leave empty to work it out from your internet connection.")
            .input("Town or city", Weather.getCity(this).orEmpty())
        d.button("Save", GlassDialog.Style.BOLD) { Weather.setCity(this, d.inputText.ifBlank { null }); refreshValues() }
        d.button("Cancel").show()
    }

    private fun runSpeedTest() {
        GlassUi.toast(this, "Testing for a few seconds - leave the TV alone")
        Perf.runSpeedTest(this) { report ->
            Perf.record("Speed test\n$report")
            if (!isDestroyed) GlassDialog(this).title("Speed Test").message(report).button("Done", GlassDialog.Style.BOLD).show()
        }
    }

    /** Where recordings live and, if needed, permission to read TiviMate's folder. */
    private fun manageRecordings() {
        val d = GlassDialog(this).title("Recordings")
        if (!Recordings.canReadExternal()) {
            d.message("To show recordings made in TiviMate, allow this app to read files. Turn on “Allow access to manage all files”.")
            d.button("Allow Access", GlassDialog.Style.BOLD) {
                try { open(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")), "All files access") }
                catch (e: Exception) { try { open(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), "All files access") } catch (e2: Exception) { GlassUi.toast(this, "Open Settings › Apps › this app › Permissions") } }
            }
        } else {
            val n = Recordings.shown(this).size
            d.message(if (n == 0) "No recordings yet. Hold OK on a programme in the TV guide and choose Record - it’ll appear in My List." else "$n recording${if (n == 1) "" else "s"} - open My List in Watch to play or delete them.")
        }
        d.button("Set TiviMate Folder") {
            val e = GlassDialog(this).title("TiviMate Recordings Folder").message("Only needed if TiviMate saves to a custom folder. Example: /storage/emulated/0/Download/TiviMate/Recordings")
                .input("Folder path", Prefs.string(this, "tivi_rec_dir").orEmpty())
            e.button("Save", GlassDialog.Style.BOLD) { Prefs.setString(this, "tivi_rec_dir", e.inputText.ifBlank { null }); refreshValues() }
            e.button("Cancel")
            e.show()
        }
        d.button("Close")
        d.show()
    }

    /** The owner's code that any new install must enter. Set once, from here. */
    private fun activationCode() {
        GlassUi.toast(this, "Checking…")
        Bg.run {
            val set = try { Activation.salt() != null } catch (e: Exception) { null }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                when (set) {
                    null -> GlassUi.toast(this, "Couldn’t check - try again in a moment")
                    true -> GlassDialog(this).title("Activation Code").message("Your code is set. Any new TV that installs this launcher has to enter it first. (This TV and others already set up stay unlocked.)")
                        .button("OK", GlassDialog.Style.BOLD).show()
                    false -> {
                        val d = GlassDialog(this).title("Choose an Activation Code")
                            .message("At least 6 letters or numbers. Anyone who installs this launcher will need it. It can only be set once, so pick one you'll remember.")
                            .input("Code", secret = true)
                        d.button("Next", GlassDialog.Style.BOLD) {
                            val code = d.inputText.trim()
                            if (code.length < 6) { GlassUi.toast(this, "Use at least 6 letters or numbers"); return@button }
                            val again = GlassDialog(this).title("Type It Again").input("Code", secret = true)
                            again.button("Set Code", GlassDialog.Style.BOLD) {
                                if (again.inputText.trim().uppercase() != code.uppercase()) { GlassUi.toast(this, "Those didn’t match - try again"); return@button }
                                Thread {
                                    val ok = try { Activation.set(code) } catch (e: Exception) { false }
                                    runOnUiThread { GlassUi.toast(this, if (ok) "Activation code set" else "Couldn’t set it - it may already be set") }
                                }.start()
                            }
                            again.button("Cancel").show()
                        }
                        d.button("Cancel").show()
                    }
                }
            }
        }
    }

    /** Profiles that follow you between TVs (My List, Continue Watching, favourites...). */
    private fun syncSettings() {
        val code = Sync.code(this)
        if (code == null) {
            GlassDialog(this).title("Keep Profiles in Step")
                .message("Each person's My List, Continue Watching, favourites and places in films stay the same on every TV that uses the same code.")
                .button("Start on This TV", GlassDialog.Style.BOLD) {
                    val c = Sync.start(this); refreshValues(); Sync.tick(this, force = true)
                    GlassDialog(this).title(c).message("On the other TV: Settings › Copy to Another TV › Keep Profiles in Step › Join With a Code, and type this code.")
                        .button("Done", GlassDialog.Style.BOLD).show()
                }
                .button("Join With a Code") {
                    val d = GlassDialog(this).title("Join").message("Type the code shown on the other TV.").input("Code, like K7QM-3XPA-H2RD")
                    d.button("Join", GlassDialog.Style.BOLD) {
                        if (Sync.join(this, d.inputText)) { refreshValues(); Sync.tick(this, force = true); GlassUi.toast(this, "Joined - profiles will match in a minute") }
                        else GlassUi.toast(this, "That code should be 12 letters and numbers")
                    }
                    d.button("Cancel").show()
                }
                .button("Cancel").show()
        } else {
            GlassDialog(this).title("Keep Profiles in Step").message("On, with code ${Sync.pretty(code)}. Use the same code on the other TV.")
                .button("Sync Now", GlassDialog.Style.BOLD) { Sync.tick(this, force = true); GlassUi.toast(this, "Syncing…") }
                .button("Stop on This TV", GlassDialog.Style.DESTRUCTIVE) { Sync.stop(this); refreshValues() }
                .button("Cancel").show()
        }
    }

    private fun sendSetup() {
        GlassUi.toast(this, "Getting this TV’s setup ready…")
        Bg.run {
            val r = try { Result.success(Transfer.send(this)) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                r.onSuccess { code ->
                    GlassDialog(this).title(code)
                        .message("On the other TV, open Settings › Copy to Another TV › Get Setup From Another TV, and type this code.\n\nIt works once, within the next hour.")
                        .button("Done", GlassDialog.Style.BOLD).show()
                }.onFailure { e ->
                    GlassDialog(this).title("Couldn’t Send").message(e.message ?: "Something went wrong - try again")
                        .button("OK", GlassDialog.Style.BOLD).show()
                }
            }
        }
    }

    private fun receiveSetup() {
        val d = GlassDialog(this).title("Get Setup")
            .message("Type the code shown on the other TV. This TV will become an exact copy of it - everything here now is replaced.")
            .input("Code, like K7QM-3XPA")
        d.button("Copy", GlassDialog.Style.BOLD) {
            val code = d.inputText
            GlassUi.toast(this, "Copying…")
            Bg.run {
                val r = try { Result.success(Transfer.receive(code)) } catch (e: Exception) { Result.failure(e) }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    r.onSuccess { data ->
                        GlassUi.toast(this, "Copied - restarting…")
                        Thread { try { Transfer.apply(this, data) } catch (e: Exception) {
                            runOnUiThread { GlassUi.toast(this, "Couldn’t finish the copy: ${e.message}") } } }.start()
                    }.onFailure { e ->
                        GlassDialog(this).title("Couldn’t Copy").message(e.message ?: "Something went wrong - try again")
                            .button("OK", GlassDialog.Style.BOLD).show()
                    }
                }
            }
        }
        d.button("Cancel")
        d.show()
    }

    /** Provider login (Xtream Codes): three short steps, then a check with the provider. */
    private fun editProviderLogin() {
        if (Xtream.isSetUp(this)) {
            GlassDialog(this).title("Dodgy Box Login").message("Signed in. Channels, films and series play in the app.")
                .button("Check Login", GlassDialog.Style.BOLD) { checkProviderLogin() }
                .button("Reload Channels and Films") { Xtream.clearCache(this); GlassUi.toast(this, "They’ll reload the next time you watch") }
                .button("Change Login") { askProviderLogin() }
                .button("Sign Out", GlassDialog.Style.DESTRUCTIVE) { Xtream.signOut(this); refreshValues() }
                .button("Cancel").show()
        } else askProviderLogin()
    }

    private fun askProviderLogin() {
        val s = GlassDialog(this).title("Server").message("The server address from your provider (e.g. http://example.com:8080) - or paste the whole playlist link and the rest fills itself in.").input("Server address", Prefs.string(this, "xt_server").orEmpty())
        s.button("Next", GlassDialog.Style.BOLD) {
            val server = s.inputText
            // A whole playlist link (…/get.php?username=…&password=…) has everything in it.
            val link = try { android.net.Uri.parse(if (server.contains("://")) server else "http://$server") } catch (e: Exception) { null }
            val lu = link?.getQueryParameter("username"); val lp = link?.getQueryParameter("password")
            if (link != null && !lu.isNullOrBlank() && !lp.isNullOrBlank()) {
                val base = "${link.scheme}://${link.authority}"
                Xtream.save(this, base, lu, lp); refreshValues(); checkProviderLogin()
                return@button
            }
            val u = GlassDialog(this).title("Username").input("Username", Prefs.string(this, "xt_user").orEmpty())
            u.button("Next", GlassDialog.Style.BOLD) {
                val user = u.inputText
                val p = GlassDialog(this).title("Password").input("Password", secret = true)
                p.button("Sign In", GlassDialog.Style.BOLD) {
                    Xtream.save(this, server, user, p.inputText)
                    refreshValues()
                    checkProviderLogin()
                }
                p.button("Cancel")
                p.show()
            }
            u.button("Cancel")
            u.show()
        }
        s.button("Cancel")
        s.show()
    }

    private fun checkProviderLogin() {
        GlassUi.toast(this, "Checking…")
        Bg.run {
            val result = try { Result.success(Xtream.check(this)) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                result.onSuccess { GlassDialog(this).title("Signed In").message("Account: $it").button("Done", GlassDialog.Style.BOLD).show() }
                result.onFailure { GlassDialog(this).title("Couldn’t Sign In").message(it.message ?: "Check the server address, username and password.").button("OK").show() }
            }
        }
    }

    private fun editGuide() {
        val d = GlassDialog(this).title("TV Guide")
            .message("To match TiviMate’s channels, use the same guide: in TiviMate open Settings › EPG, note the EPG source link, and enter it here (easiest from the iPhone remote’s More tab). Leave empty for the free Freeview guide.")
            .input("http://…/epg.xml", LiveGuide.customUrl(this).orEmpty())
        d.button("Save", GlassDialog.Style.BOLD) { LiveGuide.setCustomUrl(this, d.inputText.ifBlank { null }); refreshValues() }
        if (LiveGuide.customUrl(this) != null) d.button("Use Freeview Instead") { LiveGuide.setCustomUrl(this, null); refreshValues() }
        d.button("Cancel").show()
    }

    private fun editCalendar() {
        val d = GlassDialog(this).title("Calendar Link")
            .message("Paste your calendar’s private iCal (.ics) link. Google Calendar: Settings › your calendar › “Secret address in iCal format”. Typing is easier from the iPhone remote’s More tab.")
            .input("https://…", CalendarFeed.getUrl(this).orEmpty())
        d.button("Save", GlassDialog.Style.BOLD) { CalendarFeed.setUrl(this, d.inputText.ifBlank { null }); refreshValues() }
        if (CalendarFeed.getUrl(this) != null) d.button("Remove", GlassDialog.Style.DESTRUCTIVE) { CalendarFeed.setUrl(this, null); refreshValues() }
        d.button("Cancel").show()
    }

    private fun toggleVisualiser() {
        val on = !Prefs.visualiser(this)
        Prefs.setBool(this, "visualiser", on)
        refreshValues()
    }

    private fun showRemoteQr() {
        val url = RemoteServer.url(this)
        if (url == null) {
            GlassDialog(this).title("Not Connected").message("Connect the TV to Wi-Fi first.").button("OK", GlassDialog.Style.BOLD).show()
            return
        }
        GlassDialog(this).title("Connect Your iPhone")
            .message("Join the same Wi-Fi, then point the iPhone camera at this code. Or open ${RemoteServer.ip(this)}:${RemoteServer.PORT} in Safari and enter the 4-digit code that pops up on the TV.")
            .image(RemoteService.qr(url, 480))
            .button("Done", GlassDialog.Style.BOLD)
            .show()
    }
}
