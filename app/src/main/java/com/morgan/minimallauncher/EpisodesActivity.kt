package com.morgan.minimallauncher

import android.app.Activity
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.KeyEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.morgan.minimallauncher.GlassUi.dp

/**
 * A show's page, the same as a film's: its picture filling the screen, the real logo, the story and one Play / Resume
 * button at the bottom left, then seasons as tabs, episodes as a row of pictures, the cast and more like it.
 * Hold OK on an episode to download it.
 */
class EpisodesActivity : Activity() {

    private lateinit var seasonList: LinearLayout
    private lateinit var list: RecyclerView
    private lateinit var head: FilmHead
    private lateinit var playBtn: FilmHead.Pill
    private lateinit var listBtn: ImageView
    private lateinit var extras: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var picture: ImageView
    /** Its dark soft copy, over the picture once you're down in the episodes. */
    private lateinit var deep: ImageView
    /** The parts under the buttons, in order: seasons with their episodes, cast, more like it. */
    private lateinit var episodesBox: LinearLayout
    private val rows = ArrayList<Pair<View, RecyclerView>>()
    private var low = false
    private var dressed = false
    private var name = ""
    private var image: String? = null
    private var title: WatchCatalog.Title? = null
    private var all: List<Xtream.Episode> = emptyList()
    private val adapter = EpisodeAdapter()
    private var season = -1
    private var epsText = "Loading episodes…"
    private var about: Pair<WatchCatalog.Title, WatchCatalog.Detail>? = null
    // With the picture and sound badges (HD / 4K, Dolby, 5.1) like the Watch pages, once they're known.
    private fun setHeading() { head.facts.text = AvBadges.withBadges(this, about?.let { (t, d) -> metaLine(t, d, epsText) } ?: epsText, name) }
    private val seasonViews = LinkedHashMap<Int, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        name = intent.getStringExtra(EXTRA_NAME).orEmpty()
        image = intent.getStringExtra(EXTRA_IMAGE)
        val c = this
        // Subtitles on for this show: their engine loads while you pick an episode (once this page has drawn).
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (!isDestroyed) PlayerActivity.warmSubtitles(this, name) }, 1_200)
        val root = FrameLayout(c).apply { setBackgroundColor(0xFF000000.toInt()); clipChildren = false }
        picture = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        deep = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        root.addView(picture, FrameLayout.LayoutParams(-1, -1))
        root.addView(deep, FrameLayout.LayoutParams(-1, -1))

        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(0, 0, 0, dp(c, 60f)) }
        scroll = object : ScrollView(c) {
            override fun computeScrollDeltaToGetChildRectOnScreen(rect: android.graphics.Rect?) = 0      // it glides a whole row at a time instead
        }.apply { isVerticalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(col) }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        head = FilmHead(c, resources.displayMetrics.heightPixels)
        col.addView(head.view, LinearLayout.LayoutParams(-1, -2))
        head.title(name); head.story("")
        setHeading()
        // Play / Resume, then My List.
        playBtn = head.pill("Play", R.drawable.ic_lucide_play, main = true) { playFromButton() }
        listBtn = head.round(R.drawable.ic_lucide_plus, "Add to My List") { toggleList() }
        listBtn.visibility = View.GONE

        // Seasons as tabs along a line, and the episodes under them.
        episodesBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        seasonList = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        episodesBox.addView(android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; clipChildren = false; clipToPadding = false
            setPadding(dp(c, SIDE - 12f), 0, dp(c, SIDE), 0); addView(seasonList) }, LinearLayout.LayoutParams(-1, dp(c, 28f)).apply { topMargin = dp(c, 4f) })
        list = RecyclerView(c).apply {
            layoutManager = LinearLayoutManager(c, LinearLayoutManager.HORIZONTAL, false)
            adapter = this@EpisodesActivity.adapter
            clipChildren = false; clipToPadding = false
            setPadding(dp(c, SIDE), dp(c, 12f), dp(c, SIDE), dp(c, 8f))
            itemAnimator = null
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        episodesBox.addView(list, LinearLayout.LayoutParams(-1, dp(c, 216f)))
        col.addView(episodesBox, LinearLayout.LayoutParams(-1, -2))
        extras = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        col.addView(extras, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, new -> if (new != null) moved(new) }
        playBtn.view.requestFocus()

        val app = applicationContext
        Bg.run {
            val eps = try { Xtream.seriesEpisodes(app, name, 0)?.second } catch (e: Exception) { null }.orEmpty()
            runOnUiThread { if (!isDestroyed) show(eps) }
        }
        // The show's story, cast and similar shows (from the film and TV guide). Its picture as soon as it's known.
        val late = android.os.Handler(android.os.Looper.getMainLooper())
        late.postDelayed({ if (!dressed && !isDestroyed) head.logo(null) }, 1_800)
        fun about(t: WatchCatalog.Title) {
            title = t
            head.story(t.description)
            listBtn.visibility = View.VISIBLE
            listBtn.inList(WatchCatalog.inMyList(this, t))
            dress(t.backdrop ?: image, t.imdbId, t.poster)
            WatchCatalog.detail(this, t) { d -> if (d != null && !isDestroyed) showExtras(d, t) }
        }
        findResumeTitle(this, name, "episode") { exact ->
            if (isDestroyed) return@findResumeTitle
            if (exact != null) { about(exact); return@findResumeTitle }
            WatchCatalog.titles(this, search = name, first = 1, types = listOf("SHOW")) { l ->
                if (isDestroyed || title != null) return@titles
                l?.firstOrNull()?.let { about(it) } ?: dress(image, null, image)
            }
        }
    }

    /** The show's picture (shaded for the words), its soft dark copy and its logo, made off the main thread. */
    private fun dress(back: String?, imdb: String?, poster: String?) {
        val app = applicationContext
        Bg.run {
            val url = back ?: HeroArt.artUrl(imdb)
            val art = try { url?.let { HeroArt.make(app, it, imdb, watch = true) } ?: poster?.let { HeroArt.fromPoster(app, it) } } catch (e: Throwable) { null }
            val soft = art?.let { dusk(it.blur) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                dressed = true
                head.logo(art?.logo)
                if (art == null) return@runOnUiThread
                picture.setImageBitmap(art.picture)
                deep.setImageBitmap(soft)
                picture.animate().alpha(1f).setDuration(420).start()
                deep.animate().alpha(if (low) 1f else 0f).setDuration(420).start()
            }
        }
    }

    /** The highlight moved: glide to the row it's in (the picture softens behind it), or back up to the buttons. */
    private fun moved(v: View) {
        if (!::episodesBox.isInitialized) return
        val row = if (v.isIn(episodesBox)) episodesBox else rows.firstOrNull { v.isIn(it.first) }?.first
        if ((row != null) != low) { low = row != null; deep.animate().alpha(if (low) 1f else 0f).setDuration(380).setInterpolator(Motion.focusEase).start() }
        val top = when { row == null -> 0; row === episodesBox -> row.top; else -> extras.top + row.top }
        scroll.smoothScrollTo(0, if (row == null) 0 else (top - dp(this, ROWS_TOP)).coerceAtLeast(0))
    }

    private fun toggleList() {
        val t = title ?: return
        val now = WatchCatalog.toggleMyList(this, t)
        listBtn.inList(now)
        GlassUi.toast(this, if (now) "Added to My List" else "Removed from My List")
    }

    /** The episode Play would start: where you got to, else the first. */
    private fun nextUp(): Xtream.Episode? {
        val last = WatchHistory.last(applicationContext, name)
        val cur = all.firstOrNull { it.season == last?.season && it.number == last?.episode } ?: return all.firstOrNull()
        val at = WatchHistory.seconds(applicationContext, Xtream.episodeUrl(applicationContext, cur))
        val total = cur.minutes * 60
        // Finished it (or nearly): the next one.
        return if (total > 0 && at > total - 120) all.getOrNull(all.indexOf(cur) + 1) ?: cur else cur
    }

    private fun playFromButton() { nextUp()?.let { play(it) } ?: GlassUi.toast(this, "There are no episodes to play yet") }

    private fun refreshPlayButton() {
        val e = nextUp() ?: return
        val at = WatchHistory.seconds(applicationContext, Xtream.episodeUrl(applicationContext, e))
        val total = e.minutes * 60
        playBtn.label = when {
            at > 30 && total > 0 -> "Resume S${e.season} E${e.number}  ·  ${((total - at) / 60).coerceAtLeast(1)} min left"
            at > 30 -> "Resume S${e.season} E${e.number}"
            else -> "Play S${e.season} E${e.number}"
        }
    }

    override fun onStart() { super.onStart(); SoundbarWake.hold(this, "episodes") }
    override fun onStop() { super.onStop(); SoundbarWake.release("episodes") }

    override fun onResume() {
        super.onResume()
        if (all.isNotEmpty()) { refreshPlayButton(); adapter.notifyDataSetChanged() }
    }

    private fun showExtras(d: WatchCatalog.Detail, t: WatchCatalog.Title) {
        val c = this
        extras.removeAllViews(); rows.clear()
        about = t to d; setHeading()
        AvBadges.fetch(this, name, t.year, true) { setHeading() }
        fun add(key: String, title: String, height: Float, a: RecyclerView.Adapter<*>) {
            val (box, line) = tileRow(c, key, title, height)
            line.adapter = a
            extras.addView(box, LinearLayout.LayoutParams(-1, -2))
            rows.add(box to line)
        }
        fun watch(put: android.content.Intent.() -> Unit) = startActivity(android.content.Intent(c, WatchActivity::class.java).apply(put))
        if (d.people.isNotEmpty()) add("cast", "Cast & Crew", CAST_ROW, CastAdapter(d.people) { p ->
            if (!Kids.isOn(c)) { WatchActivity.opening = p; watch { } } })
        if (d.similar.isNotEmpty()) add("more", "More Like This", TILE_ROW, WatchActivity.CardAdapter(d.similar, { p -> newTile(p) }) { h, s ->
            h as TileHolder
            h.label.text = s.name
            h.about.text = listOfNotNull(s.year.takeIf { it > 0 }?.toString(), s.imdb?.let { "IMDb %.1f".format(it) }, s.genres.firstOrNull()).joinToString(" · ")
            h.root.contentDescription = s.name
            TileArt.load(h.tile, Film(s))
            tileFocus(h) { }
            h.root.setOnClickListener { WatchActivity.opening = s; watch { } }
        })
    }

    private fun show(eps: List<Xtream.Episode>) {
        all = eps.sortedWith(compareBy({ it.season <= 0 }, { it.season }, { it.number })          // specials after the series proper)
        if (all.isEmpty()) { epsText = "No episodes found on Dodgy Box"; setHeading(); playBtn.label = "Not on Dodgy Box"; return }
        val seasons = all.map { it.season }.distinct()
        val proper = seasons.count { it > 0 }
        epsText = if (proper <= 1) "${all.size} Episodes" else "$proper Seasons  ·  ${all.size} Episodes"
        setHeading()
        val last = WatchHistory.last(applicationContext, name)
        for (s in seasons) {
            val v = GlassUi.text(this, if (s <= 0) "Specials" else "Season $s", 13f, R.font.inter_semibold, 0x99FFFFFF.toInt()).apply {
                gravity = Gravity.CENTER
                setPadding(dp(context, 12f), 0, dp(context, 12f), 0)
                isFocusable = true; isClickable = true
                setOnClickListener { selectSeason(s); list.getChildAt(0)?.requestFocus() }
                setOnFocusChangeListener { v, has ->
                    Motion.spring(v, if (has) 1.08f else 1f)
                    v.background = if (has) GradientDrawable().apply { cornerRadius = dp(context, 13f).toFloat(); setColor(0xF7FFFFFF.toInt()) } else null
                    // Rest on a tab to switch season (passing over them doesn't flick through every season).
                    if (has) v.postDelayed({ if (v.isFocused) selectSeason(s) }, 300)
                    else (v as TextView).setTextColor(if (season == s) 0xFFFFFFFF.toInt() else 0x99FFFFFF.toInt())
                    if (has) (v as TextView).setTextColor(0xFF000000.toInt())
                }
            }
            seasonViews[s] = v
            seasonList.addView(v, LinearLayout.LayoutParams(-2, dp(this@EpisodesActivity, 26f)).apply { marginEnd = dp(this@EpisodesActivity, 4f) })
        }
        val start = last?.season?.takeIf { it in seasons } ?: seasons.first()
        selectSeason(start)
        refreshPlayButton()
        // Lined up on the episode you were up to.
        val idx = adapter.items.indexOfFirst { it.season == last?.season && it.number == last?.episode }.coerceAtLeast(0)
        list.scrollToPosition(idx)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && ::list.isInitialized) {
            val f = currentFocus
            val inList = f != null && f.parent === list
            val onSeason = f != null && seasonViews.values.any { it === f }
            when (event.keyCode) {
                // Up from the episodes: the season you're in (not whichever season tab sits above, which would switch season).
                KeyEvent.KEYCODE_DPAD_UP -> when {
                    inList && seasonViews.isNotEmpty() -> { seasonViews[season]?.requestFocus(); return true }
                    onSeason || inList -> { playBtn.view.requestFocus(); return true }
                    f != null -> {
                        val at = rows.indexOfFirst { f.isIn(it.first) }
                        if (at > 0) firstTile(rows[at - 1].second)?.requestFocus()
                        else if (at == 0 && all.isNotEmpty()) firstTile(list)?.requestFocus()
                        else if (at == 0) playBtn.view.requestFocus()
                        return true
                    }
                }
                // Down from the buttons: the season you're in (resting on another tab switches season). From the seasons:
                // the first episode showing. From the episodes: the cast, then more like it.
                KeyEvent.KEYCODE_DPAD_DOWN -> if (f != null) {
                    val at = rows.indexOfFirst { f.isIn(it.first) }
                    when {
                        onSeason -> firstTile(list)?.requestFocus()
                        inList || at >= 0 -> rows.getOrNull(at + 1)?.let { firstTile(it.second)?.requestFocus() }
                        seasonViews.isNotEmpty() -> seasonViews[season]?.requestFocus()
                        else -> rows.firstOrNull()?.let { firstTile(it.second)?.requestFocus() }
                    }
                    return true
                }
                // Left/Right along the episodes: always the next / previous episode, brought into view first. Left to
                // Android, a card not laid out yet made focus jump up to a season tab - which switched season ("skipping").
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (inList) {
                    val pos = list.getChildAdapterPosition(f!!)
                    val target = pos + if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                    if (pos < 0 || target !in 0 until adapter.itemCount) return true   // ends of the row: stay put
                    val lm = list.layoutManager as? LinearLayoutManager
                    val v = lm?.findViewByPosition(target)
                    if (v != null) v.requestFocus()
                    else { list.scrollToPosition(target); list.post { lm?.findViewByPosition(target)?.requestFocus() } }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun selectSeason(s: Int) {
        if (s == season) return
        // Never change the list while it's in the middle of laying itself out (moving focus can land here then).
        if (list.isComputingLayout) { list.post { selectSeason(s) }; return }
        season = s
        seasonViews.forEach { (k, v) -> if (!v.isFocused) v.setTextColor(if (k == s) 0xFFFFFFFF.toInt() else 0x99FFFFFF.toInt()) }
        adapter.items = all.filter { it.season == s }
        adapter.notifyDataSetChanged()
        list.scrollToPosition(0)
    }

    private fun play(e: Xtream.Episode) {
        val app = applicationContext
        val url = Xtream.episodeUrl(app, e)
        WatchHistory.record(app, name, e.season, e.number)
        val rest = all.dropWhile { it.id != e.id }.drop(1).map { Triple(Xtream.episodeUrl(app, it), it.season, it.number) }
        PlayerActivity.play(this, url, name, live = false, subtitle = "Season ${e.season}, Episode ${e.number}", eyebrow = "SERIES",
            series = name, queue = rest, image = image, season = e.season, episode = e.number)
    }

    private inner class EpisodeAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var items: List<Xtream.Episode> = emptyList()
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val c = parent.context
            // A picture card: the episode's still, then its number and name, length and a line of story.
            val card = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true; isClickable = true
                layoutParams = RecyclerView.LayoutParams(dp(c, 204f), -1).apply { marginEnd = dp(c, 18f) }
            }
            val thumb = FrameLayout(c).apply {
                background = GradientDrawable().apply { cornerRadius = dp(c, 12f).toFloat(); setColor(0xFF26262B.toInt()) }
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(c, 12f).toFloat()) } }
            }
            val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            thumb.addView(img, FrameLayout.LayoutParams(-1, -1))
            val bar = View(c).apply { setBackgroundColor(0xE6FFFFFF.toInt()) }
            thumb.addView(bar, FrameLayout.LayoutParams(0, dp(c, 4f), Gravity.BOTTOM))
            card.addView(thumb, LinearLayout.LayoutParams(-1, dp(c, 115f)))
            card.setOnFocusChangeListener { _, has -> Motion.focus(thumb, has, 1.07f) }
            card.setTag(R.id.focus_ring_target, thumb)
            val title = GlassUi.text(c, "", 12.5f, R.font.inter_semibold).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            val meta = GlassUi.text(c, "", 12f, R.font.inter_medium, 0x99FFFFFF.toInt())
            val plot = GlassUi.text(c, "", 12f, R.font.inter_regular, 0xB3FFFFFF.toInt()).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
            card.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 10f) })
            card.addView(meta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 2f) })
            card.addView(plot, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 4f) })
            card.tag = arrayOf(img, bar, title, plot, meta, thumb)
            return object : RecyclerView.ViewHolder(card) {}
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
            val e = items[pos]
            @Suppress("UNCHECKED_CAST") val v = h.itemView.tag as Array<View>
            val c = h.itemView.context
            // No still for this episode on Dodgy Box: the show's own picture rather than an empty grey card.
            (v[0] as ImageView).let { iv -> (e.image ?: image)?.let { ImageLoader.load(iv, it, ImageLoader.CARD) } ?: iv.setImageDrawable(null) }
            val url = Xtream.episodeUrl(applicationContext, e)
            val at = WatchHistory.seconds(applicationContext, url)
            val total = e.minutes * 60
            v[1].post { v[1].layoutParams.width = if (at > 30 && total > 0) (v[5].width * at.toFloat() / total).toInt().coerceAtMost(v[5].width) else 0; v[1].requestLayout() }
            (v[2] as TextView).text = "${e.number}.  ${e.title.ifBlank { "Episode ${e.number}" }}"
            (v[3] as TextView).text = e.plot.ifBlank { "" }
            (v[3] as TextView).visibility = if (e.plot.isBlank()) View.GONE else View.VISIBLE
            val left = if (at > 30 && total > 0) "  ·  ${((total - at) / 60).coerceAtLeast(1)} min left" else ""
            (v[4] as TextView).text = (if (e.minutes > 0) "${e.minutes} min" else "") + left
            h.itemView.contentDescription = "Episode ${e.number}: ${e.title}"
            h.itemView.setOnClickListener { play(e) }
            h.itemView.setOnLongClickListener {
                GlassDialog(this@EpisodesActivity).title("${e.number}.  ${e.title.ifBlank { "Episode ${e.number}" }}")
                    .button("Play", GlassDialog.Style.BOLD) { play(e) }
                    .button("Download for Later") { GlassUi.toast(this@EpisodesActivity, Downloads.start(applicationContext, url, e.title, name, e.season, e.number, e.image ?: image)) }
                    .button("Download the Rest of Season ${e.season}") {
                        val msgs = all.filter { it.season == e.season && it.number >= e.number }.map { x ->
                            Downloads.start(applicationContext, Xtream.episodeUrl(applicationContext, x), x.title, name, x.season, x.number, x.image ?: image) }
                        GlassUi.toast(this@EpisodesActivity, 
                            msgs.count { it.startsWith("Downloading") }.let { n -> when {
                                n == 1 -> "Downloading 1 episode. It’ll be in My List, under Downloads"
                                n > 1 -> "Downloading $n episodes. They’ll be in My List, under Downloads"
                                else -> msgs.lastOrNull() ?: "Nothing to download"
                            } })
                    }
                    .button("Cancel").show()
                true
            }
        }
    }

    companion object {
        const val EXTRA_NAME = "name"
        const val EXTRA_IMAGE = "image"
    }
}
