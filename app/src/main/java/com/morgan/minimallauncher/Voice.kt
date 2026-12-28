package com.morgan.minimallauncher

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

/**
 * Voice control: press the remote's mic button (or Voice in Control Centre) and say
 *   "Put BBC One on" · "Play Gladiator" · "Watch The Traitors" · "Open Netflix" ·
 *   "TV guide" · "Sport" · "Settings" · anything else searches.
 */
class VoiceActivity : AppCompatActivity() {
    companion object {
        /** When we last asked Google's recogniser to listen (its panel opening then is ours, not the Assistant button). */
        @Volatile var listeningSince = 0L

        /** The remote's black button (Search with Google Assistant off; Assist on some remotes). */
        fun isVoiceKey(e: android.view.KeyEvent) = e.keyCode == android.view.KeyEvent.KEYCODE_SEARCH ||
            e.keyCode == android.view.KeyEvent.KEYCODE_ASSIST || e.keyCode == android.view.KeyEvent.KEYCODE_VOICE_ASSIST

        /** The card on screen now, if there is one. */
        private var showing: java.lang.ref.WeakReference<VoiceActivity>? = null
        private var pressedAt = 0L
        @Volatile private var held = false
        private const val HOLD_MS = 600L

        /**
         * The black button, from anywhere (our own screens, or another app through the open-on-Home service). The card
         * opens as you press. Tap: it listens until you stop talking. Hold: it listens until you let go. Pressing it
         * again while it listens means you've finished. Main thread. Always takes the key.
         */
        fun key(c: Context, e: android.view.KeyEvent): Boolean {
            val now = android.os.SystemClock.uptimeMillis()
            if (e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                pressedAt = now; held = true
                val up = showing?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
                if (up != null) up.ears?.finish() else open(c)
            } else if (e.action == android.view.KeyEvent.ACTION_UP && held) {
                held = false
                val ms = now - pressedAt
                if (ms >= HOLD_MS) showing?.get()?.ears?.finish()
                Diag.send(c, "voice", "black button ${android.view.KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_")}, ${if (ms >= HOLD_MS) "held $ms ms" else "tapped"}")
            }
            return true
        }

        private const val EXTRA_HINT = "hint"
        private var waiting: ((String?) -> Unit)? = null

        /** Listens once and hands back the words, on the main thread (null: nothing heard, or you backed out). */
        fun listen(c: Context, hint: String, words: (String?) -> Unit) {
            waiting = words
            try { c.startActivity(Intent(c, VoiceActivity::class.java).putExtra(EXTRA_HINT, hint).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (e: Exception) { waiting = null; words(null) }
        }

        fun open(c: Context) {
            try { c.startActivity(Intent(c, VoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        }
    }

    // Our own listening card (no Google): a glass bar along the bottom, the light that moves with your voice, and what it heard.
    private lateinit var heading: android.widget.TextView
    private lateinit var words: android.widget.TextView
    private lateinit var orb: VoiceOrb
    private var ears: Ears? = null
    /** Someone only wants the words (Search, Claude, a character): they get them, and nothing else happens. */
    private var reply: ((String?) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showing = java.lang.ref.WeakReference(this)
        val c = this
        val hint = intent.getStringExtra(EXTRA_HINT)
        if (hint != null) { reply = waiting; waiting = null }
        if (intent.action != null) Diag.send(applicationContext, "voice", "black button, from Android: ${intent.action?.substringAfterLast('.')}")
        val root = android.widget.FrameLayout(c)
        val card = android.widget.LinearLayout(c).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = GlassUi.panel(c, 41f, 0xE6)
            setPadding(GlassUi.dp(c, 11f), 0, GlassUi.dp(c, 34f), 0)
        }
        orb = VoiceOrb(c)
        heading = GlassUi.text(c, "Listening…", 19f, R.font.inter_semibold).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        words = GlassUi.text(c, hint ?: "Try “Lights warm”, “Put BBC One on” or “Play 12 Strong”", 13f, R.font.inter_medium, 0x99FFFFFF.toInt()).apply { maxLines = 1 }
        card.addView(orb, android.widget.LinearLayout.LayoutParams(GlassUi.dp(c, 60f), GlassUi.dp(c, 60f)))
        val text = android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.VERTICAL }
        text.addView(heading)
        text.addView(words, android.widget.LinearLayout.LayoutParams(-2, -2).apply { topMargin = GlassUi.dp(c, 3f) })
        card.addView(text, android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = GlassUi.dp(c, 18f) })
        root.addView(card, android.widget.FrameLayout.LayoutParams(GlassUi.dp(c, 480f), GlassUi.dp(c, 82f), android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = GlassUi.dp(c, 34f) })
        setContentView(root)
        card.translationY = GlassUi.dp(c, 26f).toFloat(); card.alpha = 0f
        card.animate().translationY(0f).alpha(1f).setDuration(200).setInterpolator(Motion.focusEase).start()
        if (androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 41)
        } else startListening()
    }

    /** Pressed again while it listens (Android opens the card for that press too): that's all you're saying. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action != null) ears?.finish()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) startListening()
        else { GlassUi.toast(this, "Voice needs the microphone - allow it to talk to the TV"); finish() }
    }

    private fun startListening() {
        val app = applicationContext
        val forWords = reply != null
        ears = Ears(app,
            onLevel = { v -> orb.level = v },
            onState = { st -> runOnUiThread {
                when (st) {
                    // The AI wakes while you speak - not for a search, and not over a film: the TV hasn't the memory for both.
                    "hearing" -> if (!forWords && PlayerActivity.onScreen?.get() == null) Bg.run { if (Brain.supported(app)) Brain.start(app) }
                    "thinking" -> {
                        orb.thinking = true; heading.text = "Got it…"
                        words.text = if (SubtitleModel.quickReady(app)) "" else "Getting voice ready, first time only"
                        words.visibility = if (words.text.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
                    }
                    "no-mic", "no-permission" -> GlassUi.toast(this, "The remote’s microphone isn’t available")
                    "error" -> GlassUi.toast(this, "Voice can’t run on this TV")
                }
            } },
            held = { held },
            onHeard = { said -> runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (said.isNullOrBlank()) { finish(); return@runOnUiThread }
                // How long it took, never what was said when it's only a search.
                Diag.send(app, "voice", (if (forWords) "heard ${said.split(' ').size} words" else "heard: \"$said\"") + " · ${ears?.timing}")
                val r = reply
                if (r != null) { reply = null; finish(); r(said); return@runOnUiThread }
                heading.text = "“${said.trim().trimEnd('.')}”"
                act(said)
            } })
        ears?.start()
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        if (isVoiceKey(event)) key(this, event) else super.dispatchKeyEvent(event)

    override fun onDestroy() {
        ears?.stop()
        if (showing?.get() === this) showing = null
        reply?.let { reply = null; it(null) }                   // closed, or nothing heard
        if (PlayerActivity.onScreen?.get() != null) Bg.run { Brain.stop() }      // back to the film: give the memory back
        super.onDestroy()
    }

    private fun act(raw: String) {
        val s = raw.lowercase().trim().trimEnd('.', '!', '?')
        val app = applicationContext
        fun open(cls: Class<*>, tab: String? = null) {
            startActivity(Intent(this, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply { tab?.let { putExtra(WatchActivity.EXTRA_TAB, it) } }); finish()
        }
        // The lights: instant, no AI needed.
        lights(s)?.let { said -> GlassUi.toast(this, said); finish(); return }
        when {
            s in listOf("home", "go home") -> { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish(); return }
            s.contains("guide") -> { open(LiveGuideActivity::class.java); return }
            s == "sport" || s == "sports" || s.contains("football") && s.length < 20 -> { open(WatchActivity::class.java, "sport"); return }
            s.contains("settings") -> { open(SettingsActivity::class.java); return }
            s.startsWith("open ") || s.startsWith("launch ") -> { openApp(s.substringAfter(' ')); return }
        }
        // "Play the bit where Jim proposes to Pam": Claude works out the show, episode and moment, and it plays from there.
        if (Regex("\\b(bit|scene|part|moment|episode) where\\b|\\bwhen .+ (proposes|dies|says|finds|meets|kisses|leaves)").containsMatchIn(s)) { playTheBit(raw); return }
        // "put X on", "switch to X", "change to X", "turn on X": a channel first, then a film or series.
        val chanWords = listOf("put on ", "put ", "switch to ", "change to ", "turn on ", "go to ", "channel ")
        val playWords = listOf("play ", "watch ", "start ", "show me ", "find ")
        val cw = chanWords.firstOrNull { s.startsWith(it) }
        val pw = playWords.firstOrNull { s.startsWith(it) }
        val what = when {
            cw != null -> s.removePrefix(cw).removeSuffix(" on").trim()
            pw != null -> s.removePrefix(pw).trim()
            else -> s
        }
        // Not an everyday command ("play X", "put X on"): the TV's AI works out what you meant.
        if (cw == null && pw == null && s.split(' ').size > 3 && Brain.supported(app)) { understand(raw); return }
        find(raw, what, cw, pw)
    }

    /** Play / put on what was named: a channel, a series or a film from Dodgy Box (else a search). */
    private fun find(raw: String, what: String, cw: String? = null, pw: String? = null) {
        val app = applicationContext
        if (!Xtream.isSetUp(app)) { search(raw); return }
        GlassUi.toast(this, "Looking for “$what”…")
        Bg.run {
            val channel = if (cw != null || pw != null || what.split(' ').size <= 3) findChannel(app, what) else null
            val lib = if (channel == null) try { Xtream.searchLibrary(app, what, 3) } catch (e: Exception) { null } else null
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val film = lib?.first?.firstOrNull()
                val show = lib?.second?.firstOrNull()
                val exactFilm = film != null && TextMatch.vodKey(Xtream.clean(film.name)) == TextMatch.vodKey(what)
                when {
                    channel != null -> {
                        PlayerActivity.play(this, Xtream.liveUrl(app, channel.id), channel.name, live = true, subtitle = LiveGuide.nowNext(app, channel.name),
                            eyebrow = "LIVE", alt = Xtream.liveUrl(app, channel.id, hls = true), liveId = channel.id, liveCat = channel.category)
                        finish()
                    }
                    show != null && (!exactFilm) -> {
                        startActivity(Intent(this, EpisodesActivity::class.java).putExtra(EpisodesActivity.EXTRA_NAME, Xtream.clean(show.name))
                            .putExtra(EpisodesActivity.EXTRA_IMAGE, show.cover).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        finish()
                    }
                    film != null -> {
                        PlayerActivity.play(this, Xtream.vodUrl(app, film), Xtream.clean(film.name), live = false, eyebrow = "FILM", image = film.icon)
                        finish()
                    }
                    else -> search(raw)
                }
            }
        }
    }

    /** "Play the bit where…": Claude names the episode and the minute; Dodgy Box plays it from just before then. */
    private fun playTheBit(said: String) {
        val app = applicationContext
        if (ClaudeChat.getApiKey(app) == null) { GlassUi.toast(this, "Add your Anthropic API key in Settings › Claude first"); search(said); return }
        GlassUi.toast(this, "Finding that moment…")
        Bg.run {
            val chat = ClaudeChat(app, "You know films and TV series in detail. You identify scenes people describe. Reply with JSON only.", quick = true)
            val ask = "Someone asked their TV: \"$said\". Which scene is it? Reply with JSON only: " +
                "{\"show\":\"series or film title\",\"film\":false,\"season\":1,\"episode\":1,\"minute\":12,\"second\":0,\"scene\":\"a few words describing the moment\"}. " +
                "For a film set film true and season/episode 0. Give your best estimate of when in the episode it happens."
            val text = (chat.send(ask) as? ClaudeChat.Reply.Text)?.text.orEmpty()
            val o = try { org.json.JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1)) } catch (e: Exception) { null }
            if (o == null) { runOnUiThread { GlassUi.toast(this, "Couldn't place that scene - try describing it another way") }; return@run }
            val show = o.optString("show"); val film = o.optBoolean("film"); val se = o.optInt("season"); val ep = o.optInt("episode")
            val at = (o.optInt("minute") * 60 + o.optInt("second") - 15).coerceAtLeast(0)
            val scene = o.optString("scene").ifBlank { "that moment" }
            if (film) {
                val v = try { Xtream.searchLibrary(app, show, 3).first.firstOrNull() } catch (e: Exception) { null }
                runOnUiThread {
                    if (v == null) { GlassUi.toast(this, "$show isn't on Dodgy Box"); return@runOnUiThread }
                    val url = Xtream.vodUrl(app, v)
                    Prefs.setInt(app, WatchHistory.posKey(app, url), at)
                    PlayerActivity.play(this, url, Xtream.clean(v.name), live = false, subtitle = scene.replaceFirstChar { it.uppercase() }, eyebrow = "THE BIT WHERE…", image = v.icon)
                    finish()
                }
                return@run
            }
            val found = try { Xtream.seriesEpisodes(app, show, 0) } catch (e: Exception) { null }
            val list = found?.second.orEmpty()
            val e = list.firstOrNull { it.season == se && it.number == ep }
            runOnUiThread {
                if (e == null) { GlassUi.toast(this, if (found == null) "$show isn't on Dodgy Box" else "$show S$se E$ep isn't on Dodgy Box"); return@runOnUiThread }
                val url = Xtream.episodeUrl(app, e)
                Prefs.setInt(app, WatchHistory.posKey(app, url), at)
                val rest = list.dropWhile { it.id != e.id }.drop(1).map { Triple(Xtream.episodeUrl(app, it), it.season, it.number) }
                PlayerActivity.play(this, url, show, live = false, subtitle = "S$se E$ep · ${scene.replaceFirstChar { it.uppercase() }}", eyebrow = "THE BIT WHERE…",
                    series = show, queue = rest, image = e.image ?: found?.first?.cover, season = se, episode = ep)
                finish()
            }
        }
    }

    // ---------- The TV's own AI ----------

    /**
     * Something that isn't an everyday command: the TV's AI (on the TV, private, a second or two) sorts it into a
     * strict form - it can't answer anything else - and the TV does it. Naming a film from a description and real
     * questions go to Claude when it's set up (the small model doesn't know films); otherwise the small model tries.
     */
    private fun understand(raw: String) {
        val app = applicationContext
        if (!Brain.modelReady(app)) GlassUi.toast(this, "Getting the TV's AI ready - first time only (about 200 MB)") else GlassUi.toast(this, "…")
        Bg.run {
            val schema = org.json.JSONObject("""{"type":"object","properties":{
                "action":{"type":"string","enum":["play","channel","lights","open_app","describe_film","question"]},
                "value":{"type":"string"}},"required":["action","value"]}""")
            val system = "You turn what someone said to their TV into one action. play: they named a film or series to watch " +
                "(value = its title). channel: a TV channel (value = channel name). lights: the room lights (value = colour, " +
                "'off', 'on', 'dim' or 'bright'). open_app: an app like Netflix or YouTube (value = app name). describe_film: " +
                "they describe a film or show without naming it (value = their description). question: anything else they " +
                "ask (value = the question)."
            val t0 = android.os.SystemClock.uptimeMillis()
            val reply = Brain.ask(app, system, raw, schema, 60)
            val o = try { reply?.let { org.json.JSONObject(it) } } catch (e: Exception) { null }
            Diag.send(app, "voice", "AI: \"$raw\" → $reply in ${android.os.SystemClock.uptimeMillis() - t0} ms${if (o == null) " (${Brain.lastError})" else ""}")
            val action = o?.optString("action").orEmpty(); val value = o?.optString("value").orEmpty().trim()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                when {
                    o == null -> find(raw, raw)
                    action == "lights" -> { GlassUi.toast(this, lights("lights $value") ?: "Lights: couldn't tell what you wanted"); finish() }
                    action == "open_app" && value.isNotBlank() -> openApp(value.lowercase())
                    action == "channel" && value.isNotBlank() -> find(raw, value.lowercase(), cw = "put ")
                    action == "play" && value.isNotBlank() -> find(raw, value.lowercase(), pw = "play ")
                    action == "describe_film" -> nameTheFilm(raw)
                    else -> answer(raw)
                }
            }
        }
    }

    /** "That film where they defend an outpost in Afghanistan": Claude names it, then it plays. */
    private fun nameTheFilm(raw: String) {
        val app = applicationContext
        if (ClaudeChat.getApiKey(app) == null) { search(raw); return }
        GlassUi.toast(this, "Thinking which film that is…")
        Bg.run {
            val chat = ClaudeChat(app, "You identify films and TV series from descriptions. Reply with the title only, nothing else.", quick = true)
            val title = (chat.send("Which film or series is this: \"$raw\"?") as? ClaudeChat.Reply.Text)?.text?.trim()?.trim('"', '.')
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (title.isNullOrBlank()) search(raw) else find(raw, title.lowercase().replace(Regex("\\s*\\((19|20)\\d\\d\\)"), ""), pw = "play ")
            }
        }
    }

    /** A real question: answered on screen (Claude when it's set up, otherwise the TV's own AI, briefly). */
    private fun answer(raw: String) {
        val app = applicationContext
        Bg.run {
            val text = if (ClaudeChat.getApiKey(app) != null)
                (ClaudeChat(app, "You are the TV's assistant. Answer in one to three short sentences, plain words.", quick = true).send(raw) as? ClaudeChat.Reply.Text)?.text
            else Brain.ask(app, "You are a friendly TV assistant. Answer in one or two short sentences.", raw, null, 90)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                GlassDialog(this).title(raw.replaceFirstChar { it.uppercase() }).message(text?.trim().takeUnless { it.isNullOrBlank() } ?: "Sorry - I couldn't answer that just now.")
                    .button("OK", GlassDialog.Style.BOLD) { finish() }.show().setOnDismissListener { finish() }
            }
        }
    }

    // ---------- The lights, by voice ----------

    private val COLOURS = linkedMapOf(
        "warm white" to (30 to 45), "cool white" to (210 to 8), "white" to (30 to 20), "warm" to (30 to 55), "cosy" to (28 to 70),
        "amber" to (38 to 92), "orange" to (20 to 100), "red" to (0 to 100), "pink" to (322 to 72), "purple" to (275 to 85),
        "blue" to (222 to 95), "teal" to (175 to 85), "cyan" to (185 to 80), "green" to (120 to 90), "yellow" to (52 to 90),
    )

    /** "lights blue", "turn the lights off", "dim the lights", "lights off in 30 minutes": done, with what was done; null if it isn't about the lights. */
    private fun lights(s: String): String? {
        if (!Regex("\\b(lights?|lamps?|led|leds)\\b").containsMatchIn(s)) return null
        val c = applicationContext
        if (PhilipsLights.room(c) == null) return "No lights set up yet - Settings › Philips Lights"
        Regex("\\bin (\\d+|an?|one|two|half an) ?(hours?|minutes?|mins?)\\b").find(s)?.let { m ->
            val n = when (m.groupValues[1]) { "a", "an", "one" -> 1.0; "two" -> 2.0; "half an" -> 0.5; else -> m.groupValues[1].toDouble() }
            val mins = if (m.groupValues[2].startsWith("h")) (n * 60).toInt() else n.toInt()
            LightsMode.setTimer(c, mins); Prefs.setInt(c, "lights_timer_pick", mins)
            return "Lights off in ${if (mins % 60 == 0) "${mins / 60} hour${if (mins > 60) "s" else ""}" else "$mins minutes"}"
        }
        if (Regex("\\b(off|out)\\b").containsMatchIn(s)) { LightsMode.setMode(c, LightsMode.OFF); return "Lights off" }
        if (s.contains("tv mode") || s.contains("follow")) { LightsMode.setMode(c, LightsMode.TV); return "Lights: TV mode" }
        COLOURS.entries.firstOrNull { (name, _) -> Regex("\\b$name\\b").containsMatchIn(s) }?.let { (name, hs) ->
            LightsMode.setColour(c, hs.first, hs.second)
            if (s.contains("dim") || s.contains("low")) LightsMode.setBrightness(c, 35)
            LightsMode.setMode(c, LightsMode.COLOUR)
            return "Lights: $name"
        }
        Regex("(\\d+) ?(percent|%)").find(s)?.let { LightsMode.setBrightness(c, it.groupValues[1].toInt()); LightsMode.setMode(c, LightsMode.COLOUR); return "Lights: ${it.groupValues[1]}%" }
        if (Regex("\\b(dim|dimmer|darker|lower|down)\\b").containsMatchIn(s)) { LightsMode.setBrightness(c, LightsMode.brightness(c) - 25); LightsMode.setMode(c, LightsMode.COLOUR); return "Lights dimmer" }
        if (Regex("\\b(bright|brighter|up|full)\\b").containsMatchIn(s)) { LightsMode.setBrightness(c, if (s.contains("full")) 100 else LightsMode.brightness(c) + 25); LightsMode.setMode(c, LightsMode.COLOUR); return "Lights brighter" }
        if (Regex("\\b(on)\\b").containsMatchIn(s)) { LightsMode.setMode(c, LightsMode.COLOUR); return "Lights on" }
        return null
    }

    /** A channel whose name matches what was said ("bbc one", "sky sports main event"). */
    private fun findChannel(c: Context, said: String): Xtream.Live? {
        val want = TextMatch.normalise(said.replace(" plus one", " +1").replace("one", "one"))
        if (want.isBlank()) return null
        val all = try { Xtream.best(Xtream.live(c)) } catch (e: Exception) { return null }
        return all.firstOrNull { TextMatch.normalise(it.name) == want }
            ?: all.firstOrNull { TextMatch.matches(TextMatch.normalise(it.name), want) }
    }

    private fun openApp(name: String) {
        val apps = AppListHelper.loadLaunchableTvApps(this)
        val a = apps.firstOrNull { it.label.equals(name, true) } ?: apps.firstOrNull { it.label.lowercase().startsWith(name) }
            ?: apps.firstOrNull { it.label.lowercase().contains(name) }
        if (a?.launchIntent == null) { GlassUi.toast(this, "Couldn’t find an app called “$name”"); finish(); return }
        startActivity(a.launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish()
    }

    private fun search(q: String) {
        startActivity(Intent(this, WatchActivity::class.java).putExtra(WatchActivity.EXTRA_TAB, "search").putExtra(WatchActivity.EXTRA_QUERY, q)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
