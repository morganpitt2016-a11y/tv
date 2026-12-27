package com.morgan.minimallauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.morgan.minimallauncher.GlassUi.dp
import java.util.concurrent.Executors

// The Watch page's stage (Home, Films and Shows): one film filling the screen with its real logo, Play and three round
// buttons, and the rows waiting along the bottom. Going down into the rows slides them up over a soft dark copy of it.

internal val STAGE_TABS = setOf("home", "films", "shows")
internal val WatchActivity.onStage get() = tab in STAGE_TABS

/** How many films take turns. */
internal const val STAGE_COUNT = 7

/** The films for the big picture, in order: only ones with wide art, none you've marked "not for me". */
internal fun stagePick(titles: List<WatchCatalog.Title>, disliked: (String) -> Boolean): List<WatchCatalog.Title> =
    titles.filter { it.backdrop != null && !disliked(it.name) }.distinctBy { it.id }.take(STAGE_COUNT)

internal class Stage(val view: FrameLayout, val logo: ImageView, val name: TextView, val meta: TextView, val about: TextView,
                     val play: LinearLayout, val playText: TextView, val add: ImageView, val info: ImageView, val next: ImageView, val dots: Dots, val words: View) {
    var film: WatchCatalog.Title? = null
    var art: HeroArt.Art? = null
    @Volatile var wanted: WatchCatalog.Title? = null
    val buttons get() = listOf<View>(play, add, info, next)
    fun has(v: View?) = v != null && v in buttons
}

private val stageLoader = Executors.newSingleThreadExecutor { r -> Thread(r, "stage").apply { priority = Thread.NORM_PRIORITY - 1; isDaemon = true } }

internal fun WatchActivity.buildStage(): Stage {
    val c = this
    val view = FrameLayout(c).apply { clipChildren = false; visibility = View.INVISIBLE; alpha = 0f }
    val words = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    val logo = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true }
    val name = GlassUi.text(c, "", 34f, R.font.inter_semibold).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; letterSpacing = -0.02f }
    val meta = GlassUi.text(c, "", 12.5f, R.font.inter_semibold).apply { maxLines = 1 }
    val about = GlassUi.text(c, "", 12f, R.font.inter_regular, 0xD1FFFFFF.toInt()).apply {
        maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(dp(c, 2f).toFloat(), 1f)
    }
    // A soft shadow keeps the words clear over a bright picture.
    for (v in listOf(meta, about)) v.setShadowLayer(dp(c, 4f).toFloat(), 0f, dp(c, 0.5f).toFloat(), 0xB3000000.toInt())
    words.addView(logo, LinearLayout.LayoutParams(-2, -2))
    words.addView(name, LinearLayout.LayoutParams(dp(c, 330f), -2))
    words.addView(meta, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 18f) })
    words.addView(about, LinearLayout.LayoutParams(dp(c, 284f), -2).apply { topMargin = dp(c, 8f) })

    val play = LinearLayout(c).apply {
        gravity = Gravity.CENTER; isFocusable = true; isClickable = true
        background = GlassUi.rowBackground(c, 18f, 0x47FFFFFF)
        setPadding(dp(c, 20f), 0, dp(c, 24f), 0)
    }
    play.addView(ImageView(c).apply { setImageResource(R.drawable.ic_lucide_play); imageTintList = GlassUi.primaryText(); isDuplicateParentStateEnabled = true },
        LinearLayout.LayoutParams(dp(c, 15f), dp(c, 15f)).apply { marginEnd = dp(c, 6f) })
    val playText = GlassUi.rowText(c, "Play", 14.5f, R.font.inter_semibold, GlassUi.primaryText())
    play.addView(playText)
    fun round(icon: Int, label: String) = ImageView(c).apply {
        setImageResource(icon); imageTintList = GlassUi.primaryText(); scaleType = ImageView.ScaleType.FIT_CENTER
        val p = dp(c, 9f); setPadding(p, p, p, p)
        background = GlassUi.rowBackground(c, 16.5f, 0xB3141417.toInt())
        isFocusable = true; isClickable = true; contentDescription = label
    }
    val add = round(R.drawable.ic_lucide_plus, "Add to My List")
    val info = round(R.drawable.ic_lucide_info, "More about this")
    val next = round(R.drawable.ic_lucide_next, "Next")
    val buttons = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
    buttons.addView(play, LinearLayout.LayoutParams(-2, dp(c, 36f)))
    for (b in listOf(add, info, next)) buttons.addView(b, LinearLayout.LayoutParams(dp(c, 33f), dp(c, 33f)).apply { marginStart = dp(c, 12f) })
    for (b in listOf<View>(play, add, info, next)) GlassUi.focusLift(b, 1.06f)
    words.addView(buttons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 21f) })
    view.addView(words, FrameLayout.LayoutParams(dp(c, 340f), -2, Gravity.BOTTOM or Gravity.START).apply { leftMargin = dp(c, SIDE); bottomMargin = dp(c, 155f) })
    val dots = Dots(c)
    view.addView(dots, FrameLayout.LayoutParams(-2, dp(c, 13.5f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(c, 107.5f) })

    val s = Stage(view, logo, name, meta, about, play, playText, add, info, next, dots, words)
    play.setOnClickListener { s.film?.let { playTitle(it) } }
    play.setOnLongClickListener { s.film?.let { titleMenu(it, play) }; true }
    add.setOnClickListener {
        val t = s.film ?: return@setOnClickListener
        val on = WatchCatalog.toggleMyList(c, t)
        showInList(s, on)
        GlassUi.toast(this, if (on) "Added to My List" else "Removed from My List")
        refreshPersonalRows()
    }
    info.setOnClickListener { s.film?.let { openDetail(it, info) } }
    next.setOnClickListener { turnStage(byHand = true) }
    return s
}

internal fun showInList(s: Stage, on: Boolean) = s.add.inList(on)

/** Play: through Dodgy Box, or in the app that has it. The same as Play on the film's own page. */
internal fun WatchActivity.playTitle(t: WatchCatalog.Title) {
    val offer = t.bestOffer ?: t.offers.firstOrNull()
    when {
        Xtream.isSetUp(this) && !Xtream.isExpired(this) -> watchOnDodgyBox(t)
        offer != null && offer.provider.installed != null && offer.kind != "RENT" && offer.kind != "BUY" -> useOffer(t, offer)
        Xtream.isSetUp(this) -> Xtream.showExpired(this)
        else -> moreWays(t)
    }
}

internal fun WatchActivity.plays(t: WatchCatalog.Title): Boolean {
    val offer = t.bestOffer ?: t.offers.firstOrNull()
    return Xtream.isSetUp(this) || offer != null && offer.provider.installed != null && offer.kind != "RENT" && offer.kind != "BUY"
}

/** A page's first films have arrived: they take the big picture (the first list to come wins). */
internal fun WatchActivity.offerStage(id: String, titles: List<WatchCatalog.Title>) {
    if (id !in STAGE_TABS || id in stageFilms) return
    val pick = stagePick(titles) { Ratings.disliked(this, it) }
    if (pick.isEmpty()) return
    stageFilms[id] = pick
    if (tab == id) showStage()
}

/** The film whose turn it is on this page. */
internal fun WatchActivity.showStage() {
    if (!onStage) return
    val list = stageFilms[tab].orEmpty()
    val t = list.getOrNull((stageAt[tab] ?: 0).coerceIn(0, (list.size - 1).coerceAtLeast(0)))
    stage.wanted = t
    if (t == null) { stage.film = null; stage.art = null; if (detail == null) clearPicture(); layoutPage(0); return }
    val back = t.backdrop ?: return
    HeroArt.ready(back, watch = true)?.let { putStage(t, it); return }
    val app = applicationContext
    val after = list.getOrNull((list.indexOf(t) + 1) % list.size)
    stageLoader.execute {
        if (stage.wanted !== t) return@execute
        val art = try { HeroArt.make(app, back, t.imdbId, watch = true) } catch (e: Throwable) { null }
        val soft = art?.let { dusk(it.blur) }
        runOnUiThread {
            if (isDestroyed || stage.wanted !== t || !onStage) return@runOnUiThread
            if (art != null) { putStage(t, art, soft); return@runOnUiThread }
            // Its picture won't load: drop it, so the next one gets its place.
            stageFilms[tab] = stageFilms[tab].orEmpty().filterNot { it === t }
            stageAt[tab] = 0
            if (stageFilms[tab].isNullOrEmpty()) { stageFilms.remove(tab); stage.film = null; layoutPage(200) } else showStage()
        }
        if (after != null && after !== t) try { after.backdrop?.let { HeroArt.prefetch(app, it, after.imdbId) } } catch (e: Throwable) {}
    }
}

private fun WatchActivity.putStage(t: WatchCatalog.Title, art: HeroArt.Art, soft: Bitmap? = null) {
    val s = stage
    val fresh = s.film == null
    val same = s.film === t
    s.film = t; s.art = art
    // Its picture came while you were already in the rows: they keep the screen.
    if (fresh && detail == null && currentFocus?.let { rowOf(it) } != null) heroCollapsed = true
    deep.setImageBitmap(soft ?: dusk(art.blur))
    if (detail == null) setPicture(art.picture)
    menuGlass?.show(art.blur, 400)
    s.logo.setImageBitmap(art.logo)
    s.logo.visibility = if (art.logo != null) View.VISIBLE else View.GONE
    s.name.text = t.name
    s.name.visibility = if (art.logo == null) View.VISIBLE else View.GONE
    s.play.contentDescription = "Play ${t.name}"
    s.playText.text = if (plays(t)) "Play" else "Ways to Watch"
    val kind = listOf(if (t.type == "SHOW") "Series" else "Film") + t.genres.take(2)
    s.meta.text = kind.joinToString(" · ")
    s.about.text = t.description
    s.about.visibility = if (t.description.isBlank()) View.GONE else View.VISIBLE
    showInList(s, WatchCatalog.inMyList(this, t))
    s.dots.set(stageFilms[tab].orEmpty().size, stageFilms[tab].orEmpty().indexOf(t))
    if (!same && !fresh) { s.words.alpha = 0f; s.words.animate().alpha(1f).setDuration(420).start() }
    // The age rating in its little box, once we know it.
    WatchCatalog.detail(this, t) { d ->
        val age = d?.age?.takeIf { it.isNotBlank() } ?: return@detail
        if (s.film !== t || isDestroyed) return@detail
        val b = android.text.SpannableStringBuilder(kind.joinToString(" · ")).append("  ")
        val at = b.length
        b.append(age).setSpan(AvBadges.Box(resources.displayMetrics.density), at, b.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.meta.text = b
    }
    layoutPage(if (fresh) 260 else 380)
    // You came here to watch: the highlight waits on the menu button until there's something to play.
    if (landing && detail == null && popMenu == null && !heroCollapsed && (currentFocus == null || currentFocus === pill || currentFocus === scroll)) { landing = false; s.play.requestFocus() }
}

/** The next film: on its own every few seconds, or the round arrow. */
internal fun WatchActivity.turnStage(byHand: Boolean) {
    val list = stageFilms[tab] ?: return
    if (list.size < 2) return
    stopTrailer()
    stageAt[tab] = ((stageAt[tab] ?: 0) + 1) % list.size
    showStage()
    // Chosen by hand and rested on: its trailer plays behind the words (if trailers are on).
    if (byHand) { queueTrailer(list[stageAt[tab] ?: 0]); handler.removeCallbacks(rotateFeatured); handler.postDelayed(rotateFeatured, WatchActivity.FEATURE_MS * 2) }
}

private val dusks = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Bitmap, Bitmap>())

/** The blurred picture turned down to dusk, for behind the rows (made once per picture). */
internal fun dusk(blur: Bitmap): Bitmap = dusks[blur] ?: makeDusk(blur).also { dusks[blur] = it }

private fun makeDusk(blur: Bitmap): Bitmap {
    val px = IntArray(blur.width * blur.height)
    blur.getPixels(px, 0, blur.width, 0, 0, blur.width, blur.height)
    HeroArt.blur(px, blur.width, blur.height, 5, 2)
    for (i in px.indices) px[i] = duskPixel(px[i])
    return Bitmap.createBitmap(px, blur.width, blur.height, Bitmap.Config.ARGB_8888)
}

/** One in five parts of the colour, over near-black, a touch richer than it was. */
internal fun duskPixel(p: Int): Int {
    val r = p shr 16 and 255; val g = p shr 8 and 255; val b = p and 255
    val grey = (r * 3 + g * 6 + b) / 10f
    fun mix(v: Int, base: Int) = (base * 0.80f + (grey + (v - grey) * 1.3f).coerceIn(0f, 255f) * 0.20f).toInt().coerceIn(0, 255)
    return (255 shl 24) or (mix(r, 9) shl 16) or (mix(g, 10) shl 8) or mix(b, 13)
}

/** Fades a ready-made picture in over whatever is showing. */
private fun WatchActivity.setPicture(b: Bitmap) {
    if (heroUrl == STAGE_PICTURE && stagePicture === b) return
    heroUrl = STAGE_PICTURE; stagePicture = b
    val incoming = if (heroShowingA) heroB else heroA
    val outgoing = if (heroShowingA) heroA else heroB
    heroShowingA = !heroShowingA
    ImageLoader.load(incoming, null)                       // nothing still loading may land on top of it
    incoming.animate().cancel(); outgoing.animate().cancel()
    incoming.setImageBitmap(b)
    incoming.scaleX = 1f; incoming.scaleY = 1f; incoming.alpha = 0f
    incoming.bringToFront(); trailerHost.bringToFront()
    incoming.animate().alpha(1f).setDuration(if (Device.lite(this)) 260L else 520L).setInterpolator(Motion.standard)
        .withEndAction { if (heroUrl == STAGE_PICTURE && stagePicture === b) { outgoing.alpha = 0f; outgoing.setImageDrawable(null) } }.start()
}

private val filmLoader = Executors.newSingleThreadExecutor { r -> Thread(r, "film").apply { priority = Thread.NORM_PRIORITY; isDaemon = true } }

/**
 * A film's own page: its picture behind everything, already shaded for the words, and a dark soft copy for further down.
 * [done] gets the logo that came with it (or null).
 */
internal fun WatchActivity.showFilmPicture(t: WatchCatalog.Title, done: (Bitmap?) -> Unit) {
    detailArt = null; detailDusk = null; detailPlain = false
    fun put(art: HeroArt.Art, soft: Bitmap?) {
        detailArt = art; detailDusk = soft ?: dusk(art.blur)
        setPicture(art.picture)
        layoutPage(420)
        done(art.logo)
    }
    stage.art?.takeIf { onStage && stage.film?.id == t.id }?.let { return put(it, null) }
    val back = t.backdrop ?: HeroArt.artUrl(t.imdbId)
    back?.let { HeroArt.ready(it, watch = true) }?.let { return put(it, null) }
    val app = applicationContext
    filmLoader.execute {
        if (detailFilm !== t) return@execute
        val art = try { back?.let { HeroArt.make(app, it, t.imdbId, watch = true) } ?: t.poster?.let { HeroArt.fromPoster(app, it) } } catch (e: Throwable) { null }
        val soft = art?.let { dusk(it.blur) }
        runOnUiThread {
            if (isDestroyed || detailFilm !== t) return@runOnUiThread
            if (art != null) { put(art, soft); return@runOnUiThread }
            detailPlain = true
            setHeroImage(t.backdrop ?: t.poster, fallback = t.poster)
            layoutPage(240)
            done(null)
        }
    }
}

private fun WatchActivity.clearPicture() {
    heroUrl = null; stagePicture = null
    for (v in listOf(heroA, heroB)) v.animate().alpha(0f).setDuration(300).start()
}

internal const val STAGE_PICTURE = "stage"

/** Back from a film's own page: the stage's picture again. */
internal fun WatchActivity.restorePicture() {
    if (!onStage) return
    stage.art?.let { deep.setImageBitmap(dusk(it.blur)); setPicture(it.picture) } ?: clearPicture()
}

// ---------- One place that says where everything on the page is ----------

/** How far the page steps aside for the side menu. */
private const val ASIDE = 157.5f
/** Where the first row's name sits once you're in the rows. */
internal const val ROWS_TOP = 22f

/** Moves every part of the page to where it belongs now (which page, in the rows or not, menu open, a film's page on top). */
internal fun WatchActivity.layoutPage(ms: Long = 380) {
    if (!built) return
    val page = detail == null
    val menu = popMenu?.tag == "sidebar" || rail != null
    val x = if (menu) dp(this, ASIDE).toFloat() else 0f
    val low = heroCollapsed
    val h = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
    val rest = if (low) 0f else if (onStage) h - dp(this, 116f + ROWS_TOP).toFloat() else dp(this, (if (tab == "search") 160f else 274f) - ROWS_TOP).toFloat()
    val searching = tab == "search" && searchBar != null
    put(nav, page && !low && !menu, 0f, 0f, ms)
    put(stage.view, page && !low && onStage && stage.film != null, x, if (low) -dp(this, 40f).toFloat() else 0f, ms)
    put(info, page && !low && !onStage && !searching, x, 0f, ms)
    searchBar?.let { put(it, page && !low && searching, x, 0f, ms) }
    put(scroll, page, x, rest, ms)
    // Behind it all: the picture, its dark soft copy (or a plain dimming on the other pages) and the shading for words.
    // On a film's page: further down it, or (coming from the rows) until its own picture is ready.
    if (!page && detailLow) detailDusk?.let { deep.setImageBitmap(it); detailDusk = null }
    val soft = if (page) low && onStage && stage.film != null
        else !detailPlain && (if (detailArt != null) detailLow else low && onStage && stage.film != null)
    heroLayer.visibility = View.VISIBLE
    deep.visibility = View.VISIBLE
    deep.animate().alpha(if (soft) 1f else 0f).setDuration(ms).withEndAction {
        // Completely covered: nothing underneath needs drawing.
        if (deep.alpha >= 1f) heroLayer.visibility = View.INVISIBLE else if (deep.alpha <= 0f) deep.visibility = View.INVISIBLE
    }.start()
    heroDim.animate().alpha(if (page && low && !soft) 0.9f else if (page && menu && onStage && !low) 0.35f else 0f).setDuration(ms).start()
    val shading = if (page) !onStage else detailArt == null && !soft
    if (shading) shade.visibility = View.VISIBLE
    shade.animate().alpha(if (shading) 1f else 0f).setDuration(ms).withEndAction { if (shade.alpha <= 0f) shade.visibility = View.INVISIBLE }.start()
}

private fun put(v: View, on: Boolean, x: Float, y: Float, ms: Long) {
    if (on) v.visibility = View.VISIBLE
    if (ms <= 0L) {
        v.animate().cancel()
        v.alpha = if (on) 1f else 0f; v.translationX = x; v.translationY = y
        if (!on) v.visibility = View.INVISIBLE
        return
    }
    v.animate().alpha(if (on) 1f else 0f).translationX(x).translationY(y).setDuration(ms).setInterpolator(Motion.focusEase)
        .withEndAction { if (v.alpha <= 0f) v.visibility = View.INVISIBLE }.start()
}

/** The top of the page: Play, the search box, or the menu button. */
internal fun WatchActivity.topFocus() {
    setHeroCollapsed(false)
    scroll.smoothScrollTo(0, 0)
    when {
        onStage && stage.film != null -> stage.play.requestFocus()
        tab == "search" && searchField != null -> searchField?.requestFocus()
        else -> pill.requestFocus()
    }
}

/** The button at the top left: where you are, and the way into the side menu. */
internal fun WatchActivity.buildPill(): LinearLayout {
    val c = this
    return LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true
        background = GlassUi.rowBackground(c, 17.5f, 0xA6141417.toInt())
        setPadding(dp(c, 2.5f), 0, dp(c, 16f), 0)
        addView(ImageView(c).apply {
            val p = dp(c, 7.5f); setPadding(p, p, p, p)
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x2EFFFFFF) }
            imageTintList = GlassUi.primaryText(); isDuplicateParentStateEnabled = true
        }, LinearLayout.LayoutParams(dp(c, 30f), dp(c, 30f)).apply { marginEnd = dp(c, 9f) })
        addView(GlassUi.rowText(c, "Watch", 14.5f, R.font.inter_semibold, GlassUi.primaryText()))
        setOnClickListener { openSidebar() }
        GlassUi.focusLift(this, 1.05f)
    }
}

internal fun WatchActivity.namePill() {
    val (label, icon) = when (tab) {
        "home" -> "Watch" to R.drawable.ic_lucide_play
        else -> SECTIONS.firstOrNull { it.id == (collectionFrom.takeIf { tab == "collection" } ?: tab) }?.let { (if (it.id == "home") "Watch" else it.label) to it.icon } ?: ("Watch" to R.drawable.ic_lucide_play)
    }
    (pill.getChildAt(0) as ImageView).setImageResource(icon)
    (pill.getChildAt(1) as TextView).text = label
    pill.contentDescription = "$label. Menu"
}

/** The remote's arrows between the big picture, the rows and the menu. True = dealt with. */
internal fun WatchActivity.stageKey(event: KeyEvent): Boolean {
    if (event.action != KeyEvent.ACTION_DOWN || rail != null || detail != null || popMenu != null) return false
    landing = false
    val f = currentFocus
    val onPill = f === pill || f == null
    val row = f?.let { rowOf(it) }
    when (event.keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            if (event.repeatCount > 0 && (onPill || f === stage.play || row != null)) return row == null
            if (onPill || f === stage.play) { openSidebar(); return true }
            // The far left of anything else in the rows (tiles look after themselves).
            if (row is ViewGroup && f?.parent !is androidx.recyclerview.widget.RecyclerView && f !is android.widget.EditText &&
                android.view.FocusFinder.getInstance().findNextFocus(row, f, View.FOCUS_LEFT) == null) { openSidebar(); return true }
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> if (onPill || f === stage.next) return true
        KeyEvent.KEYCODE_DPAD_UP -> {
            if (onPill) return true
            if (stage.has(f)) { pill.requestFocus(); return true }
            if (row is ViewGroup && row === firstContentRow() &&
                (f?.parent is androidx.recyclerview.widget.RecyclerView || android.view.FocusFinder.getInstance().findNextFocus(row, f, View.FOCUS_UP) == null)) { topFocus(); return true }
            if (row == null && f?.parent === searchBar) { pill.requestFocus(); return true }
        }
        KeyEvent.KEYCODE_DPAD_DOWN -> {
            if (onPill && onStage && stage.film != null) { stage.play.requestFocus(); return true }
            if (onPill && tab == "search" && searchField != null) { searchField?.requestFocus(); return true }
            if (onPill || stage.has(f)) { enterRows(); return true }
        }
    }
    return false
}

/** Down into the rows: the first tile of the first row. */
private fun WatchActivity.enterRows() {
    val row = firstContentRow() ?: return
    val list = rowList(row)
    val lm = list?.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
    if (list == null || lm == null || list.childCount == 0) { ((row as? ViewGroup)?.getFocusables(View.FOCUS_DOWN)?.firstOrNull() ?: row).requestFocus(); return }
    val first = lm.findViewByPosition(0)
    if (first != null && first.isFocusable) { first.requestFocus(); return }
    lm.scrollToPositionWithOffset(0, 0)
    list.post { lm.findViewByPosition(0)?.requestFocus() }
}

/** Which film of how many: a row of dots, the current one stretched. */
internal class Dots(c: Context) : View(c) {
    private val d = c.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var count = 0; private var at = 0
    fun set(n: Int, i: Int) {
        if (n == count && i == at) return
        val resize = n != count
        count = n; at = i
        visibility = if (n > 1) VISIBLE else INVISIBLE
        if (resize) requestLayout()
        invalidate()
    }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(((count * 10.5f + 4.5f + 7.5f) * d).toInt(), MeasureSpec.getSize(h))
    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        p.color = 0x8C101114.toInt(); canvas.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, p)
        var x = 7f * d
        for (i in 0 until count) {
            val w = (if (i == at) 9f else 4.5f) * d
            p.color = if (i == at) -1 else 0x85FFFFFF.toInt()
            canvas.drawRoundRect(x, h / 2 - 2.25f * d, x + w, h / 2 + 2.25f * d, 2.25f * d, 2.25f * d, p)
            x += w + 6f * d
        }
    }
}
