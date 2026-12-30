package com.morgan.minimallauncher

import com.morgan.minimallauncher.WatchActivity.Holder
import com.morgan.minimallauncher.WatchActivity.CardAdapter
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.animation.ValueAnimator
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.morgan.minimallauncher.GlassUi.dp
import java.util.Date

// Part of the Watch screen (WatchActivity), kept in its own file to keep each piece small.

internal fun WatchActivity.playLive(ch: Xtream.Live) {
    val app = applicationContext
    PlayerActivity.play(this, Xtream.liveUrl(app, ch.id), ch.name, live = true, subtitle = LiveGuide.nowNext(app, ch.name),
        eyebrow = "LIVE", alt = Xtream.liveUrl(app, ch.id, hls = true), liveId = ch.id, liveCat = ch.category)
}

/** Live TV: what's on now fills the screen, with the channels, films and sport on now underneath. The full guide is one button away. */
internal fun WatchActivity.buildLiveProvider(token: Int) {
    val host = rows
    val app = applicationContext
    val t0 = Perf.now()
    waitFor("live", token) { waitingSlide("Live TV", "Everything on your channels, now and for the week ahead.", Press("TV Guide") { openGuide() }) }
    Bg.run {
        val ready = java.util.concurrent.CountDownLatch(1)
        runOnUiThread { LiveGuide.load(this) { ready.countDown() } }
        try { ready.await(3, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) {}
        val cats = Xtream.liveCategories(app)
        val kids = Kids.isOn(this)
        fun uk(word: String) = cats.entries.firstOrNull { it.value.trim().startsWith("UK", true) && it.value.contains(word, true) }?.key
        val first = (if (kids) uk("kids") else uk("entertainment"))
            ?: if (kids) null else cats.keys.firstOrNull { cats[it].orEmpty().trim().startsWith("UK", true) } ?: cats.keys.firstOrNull()
        val all = if (first == null) emptyList() else try { Xtream.liveGroup(app, first) } catch (e: Exception) { emptyList() }
        val popular = if (kids) all.take(24) else popularNames.mapNotNull { n ->
            val k = TextMatch.normalise(n)
            all.firstOrNull { TextMatch.normalise(it.name) == k } ?: all.firstOrNull { TextMatch.normalise(it.name).let { x -> TextMatch.matches(x, k) } }
        }.distinctBy { it.id }
        val mine = Xtream.favourites(app).let { f -> if (f.isEmpty()) emptyList() else try { Xtream.live(app).filter { it.id in f } } catch (e: Exception) { emptyList() } }
        val airing = popular.mapNotNull { ch -> LiveGuide.guideFor(ch.name)?.let { g -> g.now()?.let { Airing(g, it, ch) } } }
        // Everything on right now, once each, for the films and the sport.
        val onNow = if (kids) emptyList() else LiveGuide.cached().orEmpty().mapNotNull { g -> g.now()?.let { g to it } }.distinctBy { LibraryRecordings.cleanTitle(it.second.title).lowercase() }
        val films = onNow.filter { (ch, p) -> (isFilm(p) || longOne(p) && Regex("(?i)film|cinema|movie").containsMatchIn(ch.name)) && Regex("(?i)film|cinema|movie|bbc|itv|channel 4|4seven|^5|e4|more4|sky").containsMatchIn(ch.name) && !SERIES.containsMatchIn(p.title) }.take(20)
        val sport = onNow.filter { (_, p) -> SPORT.containsMatchIn(p.title) && worthStage(p.title) }.take(20)
        runOnUiThread {
            if (containerToken[host] != token || isDestroyed) return@runOnUiThread
            fun channels(key: String, title: String, list: List<Xtream.Live>) {
                if (list.isEmpty()) return
                val r = row(key, title)
                r.list.adapter = CardAdapter(list, { p -> filmTile(p, always = true) }) { h, ch -> bindChannel(h as TileHolder, ch) }
                host.addView(r.view)
            }
            fun programmes(key: String, title: String, list: List<Pair<LiveGuide.Channel, LiveGuide.Programme>>) {
                if (list.isEmpty()) return
                val r = row(key, title)
                r.list.adapter = CardAdapter(list, { p -> filmTile(p, always = true) }) { h, (ch, p) -> bindProgramme(h, ch, p); h.root.setOnClickListener { tonightOpen(ch, p) } }
                host.addView(r.view)
            }
            channels("popular", "On Now", popular)
            channels("fav", "Your Favourites", mine)
            programmes("now_films", "Films on Now", films)
            programmes("now_sport", "Sport on Now", sport)
            airingSlides(token, airing)
            Perf.note("Live TV: front page ready", t0)
        }
    }
}

/** Long programmes that aren't films. */
private val SERIES = Regex("(?i)\\b(series|s\\d+|ep\\d*|episode|omnibus|marathon|week|show|quiz|masterchef|bake off|antiques|homes|house)\\b")

/** A channel: what's on it now, with its logo in the corner. */
internal fun WatchActivity.bindChannel(h: TileHolder, ch: Xtream.Live) {
    val g = LiveGuide.guideFor(ch.name)
    val now = g?.now()
    val name = channelName(g?.name ?: ch.name)
    h.label.text = now?.let { LibraryRecordings.cleanTitle(it.title) } ?: name
    h.about.text = if (now != null) "$name · until ${clock(now.stop)}" else "Live"
    h.root.contentDescription = if (now != null) "${h.label.text} on $name" else name
    h.tile.progress = now?.progress() ?: -1f
    if (now != null) dressProgramme(h, now, g.logo ?: ch.icon) else TileArt.load(h.tile, Film(name, null, null, null, quiet = true, mark = g?.logo ?: ch.icon))
    h.root.setOnClickListener { playLive(ch) }
    h.root.setOnLongClickListener { if (g != null && now != null) airingInfo(Airing(g, now, ch)) else playLive(ch); true }
    tileFocus(h) { }
}

/** A programme's picture: a film's official wide one when it's known for certain, otherwise the guide's own. */
internal fun WatchActivity.dressProgramme(h: TileHolder, p: LiveGuide.Programme, logo: String?) {
    val name = LibraryRecordings.cleanTitle(p.title)
    val mine = h.root.contentDescription
    val year = yearIn(p.desc)
    fun plain() = TileArt.load(h.tile, Film(name, p.image, null, null, quiet = true, mark = logo), raised = p.isOn())
    fun dress(t: WatchCatalog.Title?) { if (t == null) plain() else TileArt.load(h.tile, Film(name, t.backdrop, p.image, t.imdbId, quiet = true, mark = logo), raised = p.isOn()) }
    if (!isFilm(p)) return plain()
    if (!resumeTitles.containsKey(if (year != null) "$name ($year)" else name)) { h.tile.want = "find|$mine"; h.tile.show(null, false) }
    filmOf(p) { if (h.root.contentDescription == mine) dress(it) }
}

internal fun WatchActivity.buildLive(token: Int) {
    if (Xtream.isSetUp(this)) buildLiveProvider(token) else buildLiveGuide(token)
}

internal fun WatchActivity.buildLiveGuide(token: Int) {
    val t0 = Perf.now()
    val host = rows
    // Just the TV guide (the live TV apps are on the home screen).
    val loading = GlassUi.text(this, "Loading the TV guide…", 13f, R.font.inter_medium, 0x99FFFFFF.toInt())
    host.addView(loading, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(this@buildLiveGuide, SIDE), dp(this@buildLiveGuide, 20f), 0, 0) })
    LiveGuide.load(this) { channels ->
        if (containerToken[host] != token || isDestroyed) return@load
        host.removeView(loading)
        if (channels.isNullOrEmpty()) {
            setSlides("live", listOf(waitingSlide("Live TV", "The TV guide couldn’t be loaded. Check the internet connection.", Press("Try Again") { showTab("live", focusContent = true) })))
            host.addView(GlassUi.text(this, "The TV guide couldn’t be loaded. Check the internet connection.", 13f, R.font.inter_medium, 0x99FFFFFF.toInt()),
                LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(this@buildLiveGuide, SIDE), dp(this@buildLiveGuide, 20f), 0, 0) })
            return@load
        }
        // "On Now": big picture cards for the main channels.
        val onNow = channels.take(24).mapNotNull { ch -> ch.now()?.let { ch to it } }
        airingSlides(token, onNow.map { (ch, p) -> Airing(ch, p, null) })
        if (onNow.isNotEmpty()) {
            val r = row("onnow", "On Now")
            r.list.adapter = CardAdapter(onNow, { p -> filmTile(p, always = true) }) { h, (ch, prog) -> bindProgramme(h, ch, prog) }
            host.addView(r.view)
        }
        host.addView(GlassUi.text(this, "Guide", 15f, R.font.inter_semibold),
            LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(this@buildLiveGuide, SIDE), dp(this@buildLiveGuide, 16f), 0, dp(this@buildLiveGuide, 4f)) })
        // Channel rows are built as you reach them: a first screenful now, then more each time the
        // highlight gets near the bottom (building all 150 up front made the tab stutter).
        val list = channels.take(150)
        var next = 0
        fun addBatch(count: Int) {
            if (containerToken[host] != token || isDestroyed) return
            val first = next == 0
            val end = minOf(next + count, list.size)
            while (next < end) {
                val i = next
                try {
                    host.addView(guideRow(list[i]).also { r ->
                        // Reaching one of the last few built rows builds the next batch.
                        r.setTag(R.id.blur_anim, Runnable { if (i >= next - 6 && next < list.size) addBatch(12) })
                    })
                } catch (e: Exception) {}
                next++
            }
            if (first) {
                Perf.note("Live TV: first rows on screen", t0)
                if (host === rows) focusContentIfIdle()
            }
        }
        addBatch(16)
    }
}

internal fun WatchActivity.guideRow(ch: LiveGuide.Channel): View {
    val c = this
    val row = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(c, SIDE), dp(c, 4f), dp(c, 40f), dp(c, 4f))
        clipChildren = false; clipToPadding = false
        setTag(R.id.blur_radius, "guide")
    }
    val logo = FrameLayout(c).apply {
        background = GradientDrawable().apply { cornerRadius = dp(c, 8f).toFloat(); setColor(0x1AFFFFFF) }
    }
    val logoImg = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    logo.addView(logoImg, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(c, 8f), dp(c, 6f), dp(c, 8f), dp(c, 6f)) })
    if (ch.logo != null) ImageLoader.load(logoImg, ch.logo, ImageLoader.ICON)
    else logo.addView(GlassUi.text(c, ch.name, 10f, R.font.inter_semibold).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
    row.addView(logo, LinearLayout.LayoutParams(dp(c, 88f), dp(c, 46f)))
    val progs = ch.upcoming().take(3)
    progs.forEachIndexed { i, p ->
        row.addView(guideBlock(ch, p, i == 0), LinearLayout.LayoutParams(dp(c, if (i == 0) 290f else 205f), dp(c, 46f)).apply { marginStart = dp(c, 8f) })
    }
    return row
}

internal fun WatchActivity.guideBlock(ch: LiveGuide.Channel, p: LiveGuide.Programme, first: Boolean): View {
    val c = this
    val block = FrameLayout(c).apply {
        background = GlassUi.rowBackground(c, 10f, if (first && p.isOn()) 0x2EFFFFFF else 0x14FFFFFF)
        isFocusable = true; isClickable = true
        contentDescription = "${p.title}, ${ch.name}"
        setOnClickListener { playOrAsk(ch, p) }
        setOnLongClickListener { programmeDialog(ch, p); true }
    }
    val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
    col.addView(GlassUi.rowText(c, p.title, 12.5f, R.font.inter_semibold, GlassUi.primaryText()))
    col.addView(GlassUi.rowText(c, timeRange(p) + if (p.isOn()) "  ·  On now" else "", 10.5f, R.font.inter_medium, GlassUi.secondaryText()), lp(2f))
    block.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL).apply { setMargins(dp(c, 12f), 0, dp(c, 10f), 0) })
    if (p.isOn()) {
        val bar = View(c).apply { setBackgroundColor(0xCCFFFFFF.toInt()) }
        block.addView(bar, FrameLayout.LayoutParams((dp(c, if (first) 290f else 205f) * p.progress()).toInt(), dp(c, 2f), Gravity.BOTTOM))
    }
    block.setOnFocusChangeListener { v, has ->
        v.animate().scaleX(if (has) 1.04f else 1f).scaleY(if (has) 1.04f else 1f)
            .setInterpolator(Motion.focusEase).setDuration(Motion.FOCUS).start()
        if (has) showProgrammeHero(ch, p)
    }
    return block
}

internal fun WatchActivity.bindProgramme(h: Holder, ch: LiveGuide.Channel, p: LiveGuide.Programme) {
    h.label.text = p.title
    h.sub?.text = "${ch.name}  ·  ${timeRange(p)}"
    if (h is TileHolder) {
        h.label.text = LibraryRecordings.cleanTitle(p.title)
        h.sub?.text = "${channelName(ch.name)} · ${timeRange(p)}"
        h.tile.progress = if (p.isOn()) p.progress() else -1f
        h.root.contentDescription = "${p.title} on ${ch.name}"
        dressProgramme(h, p, ch.logo)
    } else {
        h.progress?.let { bar -> bar.post { bar.layoutParams.width = ((h.root.width) * p.progress()).toInt(); bar.requestLayout() } }
        ImageLoader.load(h.image, p.image ?: ch.logo, ImageLoader.CARD)
    }
    h.root.contentDescription = "${p.title} on ${ch.name}"
    h.root.setOnClickListener { playOrAsk(ch, p) }
    h.root.setOnLongClickListener { programmeDialog(ch, p); true }
    if (h is TileHolder) tileFocus(h) { showProgrammeHero(ch, p) } else focusEffect(h.root) { showProgrammeHero(ch, p) }
}

/** On now: straight to that channel in TiviMate. Later (or no TiviMate): the options. Hold OK for options any time. */
internal fun WatchActivity.playOrAsk(ch: LiveGuide.Channel, p: LiveGuide.Programme) {
    if (p.isOn() && canWatchLive()) LiveGuide.openTiviMate(this, ch) else programmeDialog(ch, p)
}

/** Channels can be opened here: signed in to Dodgy Box, or through TiviMate. */
internal fun WatchActivity.canWatchLive() = Xtream.isSetUp(this) || LiveGuide.hasTiviMate(this)

internal fun WatchActivity.programmeDialog(ch: LiveGuide.Channel, p: LiveGuide.Programme) {
    val d = GlassDialog(this).title(p.title)
    d.message(listOf("${ch.name}  ·  ${timeRange(p)}" + (if (p.episode.isNotBlank()) "  ·  ${p.episode}" else ""), p.desc.take(300))
        .filter { it.isNotBlank() }.joinToString("\n\n"))
    if (canWatchLive()) {
        d.button("Watch on Dodgy Box", GlassDialog.Style.BOLD) { LiveGuide.openTiviMate(this, ch) }
        when {
            p.isOn() -> d.button("Record on Dodgy Box") { TiviRecorder.recordNow(this, ch) }
            TiviRecorder.isScheduled(this, ch, p) -> d.button("Cancel This Recording", GlassDialog.Style.DESTRUCTIVE) {
                TiviRecorder.list(this).filter { it.channel == ch.name && it.start == p.start }.forEach { TiviRecorder.cancel(this, it.id) }
                GlassUi.toast(this, "Recording cancelled")
            }
            p.start > System.currentTimeMillis() -> d.button("Record This Episode") {
                val other = TiviRecorder.clash(this, ch, p)
                TiviRecorder.schedule(this, ch, p)
                GlassUi.toast(this, "Will record ${p.title}" + (other?.let { ". It overlaps $it, and Dodgy Box may only allow one at a time" } ?: ""))
            }
        }
        // Series link: every episode on this channel, as the guide shows them.
        if (TiviRecorder.isSeries(this, ch, p)) {
            d.button("Cancel Series Recording", GlassDialog.Style.DESTRUCTIVE) {
                TiviRecorder.removeSeries(this, ch, p)
                GlassUi.toast(this, "Stopped recording ${p.title}")
            }
        } else {
            d.button("Record Series") {
                LiveGuide.load(this) { channels ->
                    val n = TiviRecorder.addSeries(this, ch, p, channels ?: emptyList())
                    GlassUi.toast(this, "Recording every ${p.title} on ${ch.name}" +
                        if (n > 0) " - $n episode${if (n == 1) "" else "s"} scheduled" else " - new episodes are added as the guide updates")
                }
                if (p.isOn()) TiviRecorder.recordNow(this, ch)
            }
        }
    }
    LiveGuide.broadcasterApp(this, ch)?.let { (pkg, name) ->
        d.button("Watch in $name") { LiveGuide.openApp(this, pkg) }
    }
    d.button("Find on Demand") { search(p.title) }
    d.button("Cancel")
    d.show()
}

// ---------- My List ----------

/** Programmes the app recorded: newest first; OK plays, hold OK to delete. */
internal fun WatchActivity.recordingsRow(key: String): View? {
    val recs = Recordings.shown(this)
    if (recs.isEmpty()) return null
    val r = row(key, "Recordings", height = 150f)
    val f = DateFormat.getMediumDateFormat(this)
    val time = DateFormat.getTimeFormat(this)
    r.list.adapter = CardAdapter(recs, { p -> wideCard(p) }) { h, rec ->
        h.label.text = rec.title
        h.sub?.text = if (Recordings.isRecording(rec)) "● Recording now · ${rec.channel}" else "${rec.channel}  ·  ${f.format(Date(rec.start))} ${time.format(Date(rec.start))}"
        h.progress?.visibility = View.GONE
        ImageLoader.load(h.image, rec.image, ImageLoader.CARD)
        h.root.contentDescription = rec.title
        h.root.setOnClickListener {
            PlayerActivity.play(this, android.net.Uri.fromFile(java.io.File(rec.file)).toString(), rec.title, live = false,
                subtitle = rec.channel, eyebrow = "RECORDING")
        }
        h.root.setOnLongClickListener {
            GlassDialog(this).title(rec.title).message(if (Recordings.isRecording(rec)) "Still recording." else "Recorded from ${rec.channel}.")
                .button(if (Recordings.isRecording(rec)) "Stop and Delete" else "Delete Recording", GlassDialog.Style.DESTRUCTIVE) {
                    Recordings.delete(this, rec); showTab(tab, focusContent = true)
                }
                .button("Cancel").show()
            true
        }
        focusEffect(h.root) { showPlainHero("RECORDING", rec.title, rec.channel) }
    }
    return r.view
}

internal fun WatchActivity.buildTonight(token: Int, onHome: Boolean = false) {
    if (!onHome) showPlainHero("TONIGHT", "What’s On Tonight", "The best of tonight’s TV, the newest films on Dodgy Box, and your new episodes - all in one place.")
    val host = rows
    val loading = GlassUi.text(this, "Finding tonight’s best…", 13f, R.font.inter_medium, 0x99FFFFFF.toInt())
    if (!onHome) host.addView(loading, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(this@buildTonight, SIDE); topMargin = dp(this@buildTonight, 14f) })
    val app = applicationContext
    handler.postDelayed({
        if (containerToken[host] == token && loading.parent != null) loading.text = "Still loading the TV guide… (it can take a minute the first time)"
    }, 12_000)
    LiveGuide.load(this) { guide ->
        Thread {
            val now = System.currentTimeMillis()
            val cal = java.util.Calendar.getInstance()
            cal.set(java.util.Calendar.HOUR_OF_DAY, 18); cal.set(java.util.Calendar.MINUTE, 0)
            val from = maxOf(now - 20 * 60_000L, cal.timeInMillis)
            cal.add(java.util.Calendar.DAY_OF_YEAR, 1); cal.set(java.util.Calendar.HOUR_OF_DAY, 1)
            val to = cal.timeInMillis
            val all = guide.orEmpty().flatMap { ch -> ch.programmes.filter { it.stop > from && it.start < to }.map { ch to it } }
            fun big(ch: LiveGuide.Channel) = TextMatch.normalise(ch.name).let { n -> BIG_CHANNELS.any { TextMatch.matches(n, it) } }
            val films = all.filter { (ch, p) -> p.stop - p.start >= 85 * 60_000L && !NOT_FILM.containsMatchIn(p.title) &&
                    (p.start >= from - 30 * 60_000L) && (big(ch) || ch.name.contains("film", true) || ch.name.contains("cinema", true) || ch.name.contains("movie", true)) }
                .distinctBy { it.second.title.lowercase() }.sortedBy { it.second.start }.take(30)
            val sport = all.filter { (_, p) -> SPORT.containsMatchIn(p.title) && p.stop - p.start >= 60 * 60_000L }
                .distinctBy { it.second.title.lowercase() }.sortedBy { it.second.start }.take(20)
            val picks = all.filter { (ch, p) -> big(ch) && p.start in (from - 5 * 60_000L)..(to - 2 * 3_600_000L) && !NOT_FILM.containsMatchIn(p.title) &&
                    p.stop - p.start in 25 * 60_000L..85 * 60_000L }
                .distinctBy { it.second.title.lowercase() }.sortedBy { it.second.start }.take(30)
            runOnUiThread {
                if (containerToken[host] != token || isDestroyed) return@runOnUiThread
                host.removeView(loading)
                var homeAt = (findRow("apps") ?: findRow("top10"))?.let { host.indexOfChild(it) + 1 }?.takeIf { it > 0 } ?: 3
                fun progRow(key: String, title: String, list: List<Pair<LiveGuide.Channel, LiveGuide.Programme>>) {
                    if (list.isEmpty()) return
                    val r = row(key, title)
                    r.list.adapter = CardAdapter(list, { p -> filmTile(p, always = true) }) { h, (ch, p) -> bindProgramme(h, ch, p); h.root.setOnClickListener { tonightOpen(ch, p) } }
                    // On Home, tonight's TV sits just under your apps.
                    if (onHome) host.addView(r.view, minOf(host.childCount, homeAt++)) else host.addView(r.view)
                }
                progRow("tn_films", "Films on TV Tonight", films)
                progRow("tn_picks", "Tonight’s Best on the Main Channels", picks)
                progRow("tn_sport", "Sport Tonight", sport)
                if (!onHome && films.isEmpty() && picks.isEmpty() && sport.isEmpty() && guide == null)
                    host.addView(GlassUi.text(this, "The TV guide hasn’t loaded yet - try again in a moment.", 13f, R.font.inter_medium, 0x99FFFFFF.toInt()),
                        LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(this@buildTonight, SIDE); topMargin = dp(this@buildTonight, 14f) })
                focusContentIfIdle()
            }
            // Then what's new on Dodgy Box (that list can be slow to fetch). Home has its own Dodgy Box rows.
            if (onHome) return@Thread
            val newFilms = if (Xtream.isSetUp(app) && !Xtream.isExpired(app)) try { kidsFilms(Xtream.newestFilms(app, 30)) } catch (e: Exception) { emptyList() } else emptyList()
            runOnUiThread {
                if (containerToken[host] != token || isDestroyed || newFilms.isEmpty()) return@runOnUiThread
                host.addView(libRow("tn_new", "Just Added to Dodgy Box", newFilms) { h, v -> bindVod(h, v) }.view)
                focusContentIfIdle()
            }
        }.start()
    }
}

/** On now: watch it here. Later: a reminder (or the usual options). */
internal fun WatchActivity.tonightOpen(ch: LiveGuide.Channel, p: LiveGuide.Programme) {
    if (!Xtream.isSetUp(this)) { playOrAsk(ch, p); return }
    val app = applicationContext
    Bg.run {
        val live = Sport.liveFor(app, ch)
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            when {
                live == null -> programmeDialog(ch, p)
                p.isOn() -> playLive(live)
                else -> GlassDialog(this).title(p.title).message("${ch.name}  ·  ${timeRange(p)}" + if (p.desc.isNotBlank()) "\n\n" + p.desc.take(260) else "")
                    .button(if (Reminders.has(this, live.id, p.start)) "Reminder Set ✓" else "Remind Me", GlassDialog.Style.BOLD) {
                        if (Reminders.has(this, live.id, p.start)) { Reminders.remove(this, live.id, p.start); GlassUi.toast(this, "Reminder removed"); return@button }
                        Reminders.add(this, Reminders.Item(live.id, live.name, live.category, p.title, p.start))
                        GlassUi.toast(this, "We’ll remind you when ${p.title} starts")
                    }
                    .button("Watch ${ch.name} Now") { playLive(live) }
                    .button("Cancel").show()
            }
        }
    }
}
