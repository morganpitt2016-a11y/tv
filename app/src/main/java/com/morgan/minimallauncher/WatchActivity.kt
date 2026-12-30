package com.morgan.minimallauncher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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

/**
 * "Watch": everything on all your apps in one tvOS-style place.
 *
 *  Home     - Continue Watching, My List, Top 10, "Because you watched…",
 *             and a row for every service (Netflix, Disney+, Prime Video,
 *             Paramount+, Apple TV+, NOW, iPlayer, ITVX…), installed or not.
 *  Films / Shows - popular, trending and genre rows.
 *  Live TV  - a free Freeview guide (on now / next / later) that plays in
 *             TiviMate or the broadcaster's app.
 *  My List  - titles you saved, per profile.
 *  Search   - type or speak; finds films, shows and what's on TV.
 *
 * Selecting a title opens a full detail page: cast, seasons, where to
 * watch (with each service's logo), trailer, My List and More Like This.
 */
/** Loads a row of titles and hands them to the callback. */
typealias TitleLoader = ((List<WatchCatalog.Title>?) -> Unit) -> Unit

class WatchActivity : AppCompatActivity() {

    internal val handler = Handler(Looper.getMainLooper())
    internal lateinit var root: FrameLayout
    internal lateinit var heroA: ImageView
    internal lateinit var heroB: ImageView
    internal var heroShowingA = false
    internal var heroUrl: String? = null
    internal lateinit var eyebrow: TextView
    internal lateinit var heroTitle: TextView
    internal lateinit var heroMeta: TextView
    internal lateinit var heroText: TextView
    internal lateinit var heroWhere: TextView
    internal lateinit var info: LinearLayout
    /** The top left corner: a small arrow and the menu button. */
    internal lateinit var nav: LinearLayout
    internal lateinit var pill: LinearLayout
    internal lateinit var stage: Stage
    internal lateinit var heroLayer: FrameLayout
    /** The dark, soft copy of the big picture that sits behind the rows. */
    internal lateinit var deep: ImageView
    internal lateinit var shade: View
    internal var stagePicture: android.graphics.Bitmap? = null
    internal var menuGlass: GlassDrawable? = null
    /** Everything above exists. */
    internal var built = false
    internal lateinit var scroll: ScrollView
    internal lateinit var rows: LinearLayout
    internal var detail: FrameLayout? = null
    internal var detailReturn: View? = null

    internal var tab = "home"
    // The glass pop-up that's open (title menu or sidebar), and where the highlight goes back to.
    internal var popMenu: FrameLayout? = null
    /** "Finding…" is up: this stops it (see [showFinding]). */
    internal var finding: (() -> Boolean)? = null
    internal var popReturn: View? = null
    /** Where the highlight is inside the open menu. */
    internal var menuAt: View? = null
    internal fun holdInMenu(m: ViewGroup) { (menuAt?.takeIf { it.isIn(m) } ?: m.getFocusables(View.FOCUS_DOWN).firstOrNull())?.requestFocus() }
    internal var providers: List<WatchCatalog.Provider> = emptyList()
    internal var installed: List<WatchCatalog.Provider> = emptyList()
    /** What takes turns in the big picture on Home, Films, Shows, Live TV and Sport, and whose turn it is. */
    internal val stageFilms = HashMap<String, List<Slide>>()
    internal val stageAt = HashMap<String, Int>()
    internal val featured get() = stageFilms["home"].orEmpty().mapNotNull { it.film }
    /** A page was just opened: the highlight goes to Play (or the first card) as soon as there is one. */
    internal var landing = false
    internal fun forgetPages() { tabViews.clear(); stageFilms.clear(); stageAt.clear() }
    internal var pendingHero: Runnable? = null
    internal var lastSearch: String? = null
    internal var buildToken = 0
    // Each tab keeps its own rows, so switching back is instant instead of rebuilding everything.
    internal val tabViews = HashMap<String, Pair<LinearLayout, Long>>()
    internal val containerToken = java.util.WeakHashMap<LinearLayout, Int>()
    internal fun cacheTtl(id: String) = when (id) { "home", "films", "shows" -> 30 * 60_000L; "list" -> 0L; else -> 0L }
    internal fun newBuild(): Int { val t = ++buildToken; containerToken[rows] = t; shownTitles.clear(); return t }
    /** Titles already in a row on this page, so the next rows don't repeat them. */
    internal val shownTitles = HashSet<String>()

    internal fun makeRows() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false; clipToPadding = false
        setPadding(0, 0, 0, dp(this@WatchActivity, 320f))
    }
    internal fun swapRows(c: LinearLayout) {
        (c.parent as? ViewGroup)?.removeView(c)
        scroll.removeAllViews()
        scroll.addView(c)
        rows = c
        // Leaving Home, Films or Shows: their film goes too (the other pages have pictures of their own).
        if (!onStage && heroUrl == STAGE_PICTURE) { stagePicture = null; setHeroImage(null) }
        // Every page opens at its top.
        heroCollapsed = false
        namePill()
        layoutPage(300)
        // A new page settles in rather than snapping (Apple's soft cross-fade).
        c.alpha = 0f; c.translationY = dp(this, 14f).toFloat()
        c.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(Motion.focusEase).start()
    }

    /** Films/Shows build their rows a few at a time as you scroll down to them (not all at once), per page. */
    internal val moreRowsFor = java.util.WeakHashMap<LinearLayout, () -> Unit>()
    internal fun freshRows() = swapRows(makeRows())

    // ---------- Setup ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Activation.guard(this)) return
        Xtream.warmUp(this)
        val c = this
        root = FrameLayout(c).apply { setBackgroundColor(0xFF000000.toInt()) }

        heroLayer = FrameLayout(c)
        heroA = heroImage(); heroB = heroImage()
        heroLayer.addView(heroA, FrameLayout.LayoutParams(-1, -1))
        heroLayer.addView(heroB, FrameLayout.LayoutParams(-1, -1))
        trailerHost = FrameLayout(c).apply { alpha = 0f }
        heroLayer.addView(trailerHost, FrameLayout.LayoutParams(-1, -1))
        root.addView(heroLayer, FrameLayout.LayoutParams(-1, -1))
        heroDim = View(c).apply { setBackgroundColor(0xFF000000.toInt()); alpha = 0f; forceHasOverlappingRendering(false) }
        window.setBackgroundDrawable(null)              // the page paints its own black
        root.addView(heroDim, FrameLayout.LayoutParams(-1, -1))
        deep = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_XY; alpha = 0f; visibility = View.INVISIBLE }
        root.addView(deep, FrameLayout.LayoutParams(-1, -1))
        // Shades that keep the words readable: from the left, the bottom and the top, flattened into one.
        shade = View(c).apply {
            background = StackedShade(listOf(
                GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xF2000000.toInt(), 0xA6000000.toInt(), 0x26000000, 0x00000000)) to
                    { b: Rect -> b },
                GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xFF000000.toInt(), 0xF2000000.toInt(), 0x00000000)) to
                    { b: Rect -> Rect(b.left, b.bottom - dp(c, 330f), b.right, b.bottom) },
                GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x99000000.toInt(), 0x00000000)) to
                    { b: Rect -> Rect(b.left, b.top, b.right, b.top + dp(c, 90f)) },
            ))
        }
        root.addView(shade, FrameLayout.LayoutParams(-1, -1))

        // Title details.
        info = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        eyebrow = GlassUi.text(c, "", 12f, R.font.inter_semibold, 0xB3FFFFFF.toInt()).apply { letterSpacing = 0.12f }
        heroTitle = GlassUi.text(c, "Watch", 32f, R.font.inter_semibold).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        heroMeta = GlassUi.text(c, "", 12.5f, R.font.inter_medium, 0xB3FFFFFF.toInt())
        heroText = GlassUi.text(c, "", 13.5f, R.font.inter_regular, 0xD9FFFFFF.toInt()).apply {
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.25f)
        }
        // A title on two lines takes one from the description, or "On Netflix" ends up printed over the first row's name.
        heroTitle.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val lines = if (heroTitle.lineCount > 1) 2 else 3
            if (heroText.maxLines != lines) heroText.post { heroText.maxLines = lines }
        }
        heroWhere = GlassUi.text(c, "", 12.5f, R.font.inter_semibold)
        info.addView(eyebrow)
        info.addView(heroTitle, lp(4f))
        info.addView(heroMeta, lp(6f))
        info.addView(heroText, lp(10f))
        info.addView(heroWhere, lp(10f))
        root.addView(info, FrameLayout.LayoutParams(dp(c, 480f), -2).apply { setMargins(dp(c, SIDE), dp(c, 78f), 0, 0) })

        stage = buildStage()
        root.addView(stage.view, FrameLayout.LayoutParams(-1, -1))

        // The way into the side menu.
        pill = buildPill()
        nav = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        nav.addView(ImageView(c).apply { setImageResource(R.drawable.ic_lucide_back) }, LinearLayout.LayoutParams(dp(c, 17f), dp(c, 17f)).apply { marginEnd = -dp(c, 1f) })
        nav.addView(pill, LinearLayout.LayoutParams(-2, dp(c, 35f)))
        root.addView(nav, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(c, 11f), dp(c, 26f), 0, 0) })

        // Rows.
        rows = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false; clipToPadding = false
            setPadding(0, 0, 0, dp(c, 360f))
        }
        scroll = RowScroll(c).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false; clipToPadding = false
            addView(rows)
        }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(c, ROWS_TOP) })
        // Rows never draw above their own area (scrolled-away rows were showing over the tabs at the top).
        scroll.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val pad = dp(c, 400f)
            v.clipBounds = android.graphics.Rect(-pad, -dp(c, 14f), v.width + pad, v.height + pad)
        }

        built = true
        layoutPage(0)
        setContentView(root)
        UiSounds.attach(this)

        // Glide each row to the top of the rows area as focus reaches it.
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (new == null) return@addOnGlobalFocusChangeListener
            // A menu is open: the highlight stays in it, whatever finishes loading behind.
            (popMenu ?: rail)?.let { m ->
                if (new.isIn(m)) menuAt = new
                else m.post { if (popMenu === m || rail === m) holdInMenu(m) }
                return@addOnGlobalFocusChangeListener
            }
            if (detail != null) { detailFocusMoved(new); return@addOnGlobalFocusChangeListener }
            if (new === pill || stage.has(new) || searchBar?.let { new.isIn(it) } == true) setHeroCollapsed(false)
            val row = rowOf(new) ?: return@addOnGlobalFocusChangeListener
            if (rows.indexOfChild(row) >= rows.childCount - 3) moreRowsFor[rows]?.invoke()
            setHeroCollapsed(onStage && stage.on || firstContentRow() !== row)
            val guideRow = row.getTag(R.id.blur_radius) == "guide"
            if (guideRow) (row.getTag(R.id.blur_anim) as? Runnable)?.run()
            scroll.smoothScrollTo(0, (row.top - if (guideRow) dp(this, 32f) else 0).coerceAtLeast(0))
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    detail != null && detailTrail.isNotEmpty() -> openDetail(detailTrail.removeAt(detailTrail.size - 1), null, back = true)
                    detail != null && pageFromHome && collectionFrom == null -> finish()          // back where you came from
                    detail != null -> closeDetail()
                    collectionFrom != null && pageFromHome && personFrom == null -> finish()
                    collectionFrom != null -> closeCollection()
                    rowOf(currentFocus ?: nav) != null -> topFocus()
                    else -> finish()
                }
            }
        })

        eyebrow.text = ""
        heroMeta.text = "Everything on all your apps"
        heroWhere.text = "Loading…"
        Bg.run {
            providers = try { WatchCatalog.featuredProviders(this) } catch (e: Exception) { emptyList() }
            installed = providers.filter { it.installed != null }
            handler.post {
                if (!isDestroyed) {
                    heroWhere.text = ""
                    val q = intent.getStringExtra(EXTRA_QUERY)
                    val asked = opening != null
                    builtFor = ProfileManager.activeKey(this)
                    if (q != null) search(q) else showTab(intent.getStringExtra(EXTRA_TAB) ?: "home", focusContent = true)
                    openAsked()
                    // Like Netflix: "Who's watching?" when Watch opens, if more than one person uses this TV (at most every 4 hours).
                    val mins = (System.currentTimeMillis() / 60_000L).toInt()
                    if (WATCH_WHO && q == null && !asked && ProfileManager.getProfiles(this).size > 1 && Prefs.bool(this, "watch_who", true) &&
                        mins - Prefs.int(this, "watch_who_at", 0) > 240) {
                        Prefs.setInt(this, "watch_who_at", mins)
                        startActivity(Intent(this, WhoActivity::class.java))
                    }
                    handler.postDelayed({ if (!isDestroyed) prefetch() }, 2500)
                }
            }
        }
    }

    /** Back from TiviMate brings this screen back: keep where you were, or open the asked-for tab. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_QUERY)?.let { if (providers.isNotEmpty()) { search(it); return } }
        if (opening != null && providers.isNotEmpty()) { openAsked(); return }
        val wanted = intent.getStringExtra(EXTRA_TAB) ?: return
        if (wanted != tab && providers.isNotEmpty()) showTab(wanted, focusContent = true)
    }

    /** The home screen's big picture was opened: straight to that film's page, or carry on watching it. */
    /** The page that's open was opened from the home screen's big picture. */
    internal var pageFromHome = false

    private fun openAsked() {
        val what = opening ?: return
        opening = null
        pageFromHome = what is WatchCatalog.Title || what is WatchCatalog.Person
        when (what) { is WatchCatalog.Title -> openDetail(what, null); is ResumeStore.Item -> openResume(what); is WatchCatalog.Person -> showPerson(what) }
    }

    internal var builtFor: String? = null

    override fun onStart() { super.onStart(); SoundbarWake.hold(this, "watch") }
    override fun onStop() {
        super.onStop(); SoundbarWake.release("watch")
        // A film is on, or another app: give the pictures' memory back (they're painted again from the saved files).
        if (built) HeroArt.trim(1)
    }

    override fun onResume() {
        super.onResume()
        // Someone else picked their profile: rebuild everything for them.
        ProfileManager.activeKey(this).let { k -> if (builtFor != null && k != builtFor && providers.isNotEmpty()) { builtFor = k; forgetPages(); showTab(tab, focusContent = true) } }
        Sync.tick(this)
        // Marked expired? Check with Dodgy Box straight away - if it's been renewed, redraw without "Expired".
        Xtream.recheckIfExpired(this) { still -> if (!still && !isDestroyed && providers.isNotEmpty()) { tabViews.clear(); showTab(tab, focusContent = false) } }
        handler.postDelayed(rotateFeatured, FEATURE_MS)
        armSaver()
        Coach.resume(this, "watch") { coachTarget(it) }
        detailFresh?.invoke()
        if (!numbered) { numbered = true; handler.postDelayed({ fillNumbers() }, 6_000) }
        if (tab == "home" && rows.childCount > 0 && detail == null) { refreshPersonalRows(); refreshResumeRow() }
        else if (rows.childCount > 0 && detail == null) refreshResumeRow()
        // The player may still be saving where you got to: look again a moment later.
        handler.postDelayed({ if (!isFinishing && rows.childCount > 0 && detail == null) refreshResumeRow() }, 900)
    }

    /** Saved films without their IMDb number get it, and so their logo (once each time the app starts). */
    private fun fillNumbers() = Bg.run {
        if (!WatchCatalog.fillNumbers(applicationContext)) return@run
        runOnUiThread {
            // Not under the highlight: those rows are looked at again next time you come back.
            if (!isDestroyed && tab == "home" && detail == null && currentFocus?.let { rowOf(it) } == null) refreshPersonalRows()
        }
    }

    internal fun coachTarget(name: String): View? = when {
        name == "nav" -> pill
        name == "stage" -> stage.play.takeIf { onStage && stage.on } ?: pill
        name == "rows" -> firstItem() ?: rows
        else -> null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (VoiceActivity.isVoiceKey(event)) return VoiceActivity.key(this, event)
        finding?.let { stop -> if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN) stop(); return true }
        // A glass pop-up is open: it gets the keys (Back closes it).
        if (popMenu != null) { if (event.action == KeyEvent.ACTION_DOWN) armSaver(); popMenuKey(event)?.let { return it }; return super.dispatchKeyEvent(event) }
        // Screensaver up: any button puts it away (OK on a show you're watching carries on with it).
        saver?.let { sv ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                val item = sv.getTag(R.id.card_info) as? ResumeStore.Item
                hideSaver()
                if (item != null && (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)) openResume(item)
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) { armSaver(); lastKeyAt = android.os.SystemClock.uptimeMillis() }
        if (Coach.onKey(this, event) { coachTarget(it) }) return true
        rail?.let {
            // Left again: on to the side menu.
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (event.repeatCount == 0) { val back = railReturn; closeRail(); (back?.takeIf { v -> v.isAttachedToWindow } ?: firstItem())?.requestFocus(); openSidebar() }
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN && (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                val back = railReturn
                closeRail()
                (back?.takeIf { it.isAttachedToWindow } ?: firstItem())?.requestFocus()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_BACK) return true
            // Up and Down stop at the ends of the list.
            val f = currentFocus
            if (f == null || !f.isIn(it)) { if (event.action == KeyEvent.ACTION_DOWN) holdInMenu(it); return true }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.action == KeyEvent.ACTION_DOWN) android.view.FocusFinder.getInstance()
                    .findNextFocus(it, f, if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) View.FOCUS_UP else View.FOCUS_DOWN)?.requestFocus()
                return true
            }
        }
        if (stageKey(event) || detailKey(event)) return true
        // Up/Down between rows: land on the first card showing in the new row (like Apple TV), never a card half off screen.
        if (event.action == KeyEvent.ACTION_DOWN && rail == null && detail == null && (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN || event.keyCode == KeyEvent.KEYCODE_DPAD_UP)) {
            val f = currentFocus
            val rv = f?.parent as? RecyclerView
            val row = f?.let { rowOf(it) }
            if (rv != null && row != null) {
                val i = rows.indexOfChild(row)
                val step = if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                var j = i + step
                while (j in 0 until rows.childCount && (rows.getChildAt(j).visibility != View.VISIBLE || listOf(rows.getChildAt(j)).none { rowList(it) != null || (it as? ViewGroup)?.getFocusables(View.FOCUS_DOWN)?.isNotEmpty() == true })) j += step
                val target = rows.getChildAt(j)
                val list = target?.let { rowList(it) }
                if (list != null && list.childCount > 0) {
                    val lm = list.layoutManager as? LinearLayoutManager
                    val first = lm?.findFirstCompletelyVisibleItemPosition()?.takeIf { it >= 0 } ?: lm?.findFirstVisibleItemPosition() ?: 0
                    val card = lm?.findViewByPosition(first) ?: list.getChildAt(0)
                    if (card != null && card.isFocusable) { card.requestFocus(); return true }
                }
            }
        }
        // Holding Left/Right along a row: the highlight stays in that row. At the end it stops (it used to slip into
        // another row when the remote repeated faster than the row could lay out its next cards).
        if (event.action == KeyEvent.ACTION_DOWN && rail == null && (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT)) {
            val f = currentFocus
            // A film's page: Left on its first button and Right on its last stop there (they used to drop into the posters below).
            val line = f?.parent as? LinearLayout
            if (detail != null && line?.orientation == LinearLayout.HORIZONTAL && android.view.FocusFinder.getInstance().findNextFocus(line, f,
                    if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) View.FOCUS_RIGHT else View.FOCUS_LEFT) == null) return true
            val rv = f?.parent as? RecyclerView
            if (f != null && rv != null) {
                val dir = if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) View.FOCUS_RIGHT else View.FOCUS_LEFT
                val next = android.view.FocusFinder.getInstance().findNextFocus(rv, f, dir)
                if (next == null) {
                    val sign = if (dir == View.FOCUS_RIGHT) 1 else -1
                    // Left at the very start of a row: the side menu (on Films and Shows, the categories first). Holding it down stops there.
                    if (sign < 0 && detail == null && rv.getChildAdapterPosition(f) == 0) {
                        if (event.repeatCount == 0) { if ((tab == "films" || tab == "shows") && rowOf(f) != null) openRail() else openSidebar() }
                        return true
                    }
                    if (rv.canScrollHorizontally(sign)) rv.smoothScrollBy(sign * dp(this, 160f), 0)
                    return true
                }
                if (event.repeatCount > 0 && rv.scrollState != RecyclerView.SCROLL_STATE_IDLE && next != null && next.parent !== rv) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------- Categories rail down the left (Films / Shows), like Apple TV's sidebar ----------

    internal var rail: FrameLayout? = null

    internal var railReturn: View? = null

    // ---------- Screensaver of your shows (Apple's Top Shelf idea) ----------

    internal var saver: FrameLayout? = null
    internal val SAVER_MS = 3 * 60_000L
    internal val showSaver = Runnable { startSaver() }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)          // nothing scheduled runs against a closed screen
        try { trailerView?.destroy() } catch (e: Exception) {}
        trailerView = null
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(showSaver)
        saver?.let { root.removeView(it) }; saver = null
        stopTrailer()
        handler.removeCallbacks(rotateFeatured)
    }

    // ---------- Tabs ----------

    /** Rows that finish loading late take the highlight if the page was just opened, or nothing else has it. */
    internal fun focusContentIfIdle() {
        rows.post {
            val f = currentFocus
            if (popMenu != null || detail != null) return@post
            if (rows.findFocus() == null && (f == null || f === scroll || f === rows || landing && f === pill))
                (firstItem()?.takeIf { it.isFocusable } ?: (firstContentRow() as? ViewGroup)?.getFocusables(View.FOCUS_DOWN)?.firstOrNull())?.let { landing = false; it.requestFocus() }
        }
    }

    // ---------- Hero that steps aside (Apple TV): once you're down in the rows they get the whole screen ----------

    internal var heroCollapsed = false

    internal lateinit var heroDim: View

    // ---------- Search as you type (Apple TV) ----------

    internal var searchBar: LinearLayout? = null
    internal var searchField: android.widget.EditText? = null
    internal var searchKeys: SearchKeys? = null
    /** The words are being put in by us (a recent search, or said out loud), not typed. */
    internal var settingSearch = false
    internal val typedSearch = Runnable { searchField?.text?.toString()?.trim()?.takeIf { it.length >= 2 && it != lastSearch }?.let { search(it, focusResults = false) } }

    internal fun showTab(id: String, focusContent: Boolean) {
        // Onto the menu button first: the old page's cards are about to go, and the highlight mustn't fall just anywhere.
        if (focusContent && detail == null) { landing = true; nav.visibility = View.VISIBLE; pill.requestFocus() }
        setHeroCollapsed(false)
        stopTrailer()
        pageFromHome = false
        tab = id
        showTabHero(id)
        collectionFrom = null
        focusFirstLoaded = false
        ++buildToken                      // anything still loading for a search or "See All" page is dropped
        scroll.scrollTo(0, 0)
        val ttl = cacheTtl(id)
        val cached = tabViews[id]?.takeIf { ttl > 0 && System.currentTimeMillis() - it.second < ttl }
        if (cached != null) {
            swapRows(cached.first)
            if (id == "home") refreshPersonalRows()
            refreshResumeRow()
            if (focusContent) land()
            return
        }
        freshRows()
        val token = newBuild()
        if (ttl > 0) tabViews[id] = rows to System.currentTimeMillis()
        when (id) {
            "home" -> buildHome(token)
            "films" -> buildCategory(token, "MOVIE")
            "shows" -> buildCategory(token, "SHOW")
            "live" -> buildLive(token)
            "list" -> buildList()
            "sport" -> buildSport(token)
            "tonight" -> buildTonight(token)
            "search" -> { showSearchBar(focus = false); searchKeys?.letters(); setHeroImage(null); lastSearch?.let { search(it) } ?: run { searchHome(); if (focusContent) { landing = false; searchKeys?.focusKeys() } } }
        }
        refreshResumeRow()
        if (focusContent) land()
    }

    /** Where the highlight goes when a page opens: Play on the pages with a big picture, otherwise the first card. */
    private fun land() {
        if (detail != null) return
        if (onStage) { if (stage.on) { landing = false; topFocus() } } else focusContentIfIdle()
    }

    // ---------- Films / Shows ----------

    /** Every category, in the order shown down the side rail (Apple TV style). */
    internal val railGenres = listOf("act" to "Action", "cmy" to "Comedy", "drm" to "Drama", "trl" to "Thriller", "hrr" to "Horror", "scf" to "Sci-Fi",
        "crm" to "Crime", "rma" to "Romance", "fnt" to "Fantasy", "ani" to "Animation", "fml" to "Family", "doc" to "Documentary",
        "hst" to "History", "war" to "War", "wsn" to "Western", "msc" to "Music", "spt" to "Sport", "rly" to "Reality TV")

    internal val genreList = listOf("act" to "Action", "cmy" to "Comedy", "drm" to "Drama", "trl" to "Thrillers", "crm" to "Crime",
        "scf" to "Sci-Fi", "fml" to "Family", "doc" to "Documentaries")

    // ---------- See More: a whole section, sorted into categories ----------

    internal val allGenres = genreList + listOf("hrr" to "Horror", "rma" to "Romance", "ani" to "Animation", "fnt" to "Fantasy",
        "rly" to "Reality TV", "hst" to "History", "spt" to "Sport", "war" to "War")

    internal var collectionFrom: String? = null
    internal var collectionReturn: View? = null
    /** Whose page (or what list) this is, for the name at the top left. */
    internal var collectionName: String? = null
    internal var collectionPerson: WatchCatalog.Person? = null
    internal var focusFirstLoaded = false

    internal var providerType = "MOVIE"

    // ---------- Live TV ----------

    // ---------- Live TV straight from the provider ----------

    internal var liveGroup: String? = null

    /** The names the main UK channels go by, in the order they're shown on the front page. */
    internal val popularNames = listOf("BBC One", "BBC Two", "ITV1", "Channel 4", "Channel 5", "ITV2", "BBC Three", "E4", "Sky News", "BBC News",
        "Dave", "ITV3", "ITV4", "Film4", "More4", "Drama", "5 USA", "CBBC", "CBeebies", "BBC Four")

    // ---------- Tonight ----------

    internal val BIG_CHANNELS = listOf("bbc one", "bbc two", "itv1", "channel 4", "5", "sky showcase", "sky max", "sky atlantic", "sky cinema premiere",
        "sky cinema hits", "film4", "e4", "more4", "dave", "itv2", "bbc three", "bbc four", "sky sports main event", "sky sports premier league", "tnt sports 1")
    internal val NOT_FILM = Regex("(?i)\\b(news|weather|live|football|darts|snooker|racing|rugby|cricket|golf|boxing|f1|grand prix|teleshopping|programmes (resume|start)|close|omnibus|gogglebox)\\b|^this is ")
    internal val SPORT = Regex("(?i)(\\bv\\b|\\bvs\\b|live:|premier league|champions league|football|darts|boxing|grand prix|rugby|snooker|cricket|golf)")


    // ---------- Detail page ----------

    internal var detailScroll: ScrollView? = null
    /** The film whose page is open, and the ones you came through to get to it (Back goes through them again). */
    internal var detailFilm: WatchCatalog.Title? = null
    internal val detailTrail = ArrayList<WatchCatalog.Title>()
    /** Its first button, and the rows under it (cast, more like it) in order. */
    internal var detailPlay: View? = null
    internal val detailRows = ArrayList<Row>()
    internal var detailLow = false
    internal var detailArt: HeroArt.Art? = null
    internal var detailDusk: android.graphics.Bitmap? = null
    /** Its picture wouldn't load: plain black behind the words. */
    internal var detailPlain = false
    /** Brings the page's buttons up to date (you've been watching, or changed My List). */
    internal var detailFresh: (() -> Unit)? = null
    /** An actor's page was opened from this film: Back returns to it. */
    internal var personFrom: Pair<WatchCatalog.Title, List<WatchCatalog.Title>>? = null

    internal var lastEpisodes: List<Xtream.Episode> = emptyList()

    // ---------- Hero ----------

    private var lastKeyAt = 0L
    internal val rotateFeatured = object : Runnable {
        override fun run() {
            // Only while you're looking at it, not in the middle of choosing. A small box keeps it still.
            // A match that's on stays put: it used to turn to Saturday's just as you pressed Watch Live.
            val matchOn = tab == "sport" && stage.slide?.play?.label == "Watch Live"
            if (!matchOn && !Device.lite(this@WatchActivity) && onStage && !heroCollapsed && detail == null && popMenu == null && saver == null && trailerFor == null &&
                hasWindowFocus() && android.os.SystemClock.uptimeMillis() - lastKeyAt > 6000) turnStage(byHand = false)
            handler.postDelayed(this, FEATURE_MS)
        }
    }

    // ---------- Trailers behind the hero (Netflix-style) ----------

    internal lateinit var trailerHost: FrameLayout
    internal val trailerHostReady get() = ::trailerHost.isInitialized
    internal var trailerView: android.webkit.WebView? = null
    internal var trailerFor: String? = null
    internal val trailerJob = Runnable { startTrailer() }
    internal var trailerTitle: WatchCatalog.Title? = null

    internal var prefetchFor: String? = null

    // ---------- Rows ----------

    internal class Row(val view: LinearLayout, val list: RecyclerView)

    /** A row that stops at its first and last card: Left/Right never jumps to another row. */
    internal class EdgeStopRecyclerView(c: Context) : RecyclerView(c) {
        override fun focusSearch(focused: View, direction: Int): View? {
            val found = super.focusSearch(focused, direction)
            if (direction != View.FOCUS_LEFT && direction != View.FOCUS_RIGHT) return found
            var p: View? = found
            while (p != null) { if (p === this) return found; p = p.parent as? View }
            return focused
        }
    }

    /** ScrollView that leaves scrolling to us (smooth row-by-row glide). */
    internal class RowScroll(c: Context) : ScrollView(c) {
        /** Lines of words at the top (a film's page), which go one by one. */
        var words: ViewGroup? = null
        private val fade = dp(c, 48f).toFloat()
        private val faded = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())

        override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect?) = 0

        /** Whatever is on its way off the top fades as it goes, so nothing is left there cut in half. */
        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            fadeAt(t)
        }

        /** Another page's rows may just have been put in: they start as they should be at this height. */
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); fadeAt(scrollY) }

        private fun fadeAt(t: Int) {
            val box = getChildAt(0) as? ViewGroup ?: return
            for (i in 0 until box.childCount) box.getChildAt(i).let { if (it !== words) dim(it, (it.bottom - t) / fade.coerceAtMost(it.height.coerceAtLeast(1).toFloat())) }
            words?.let { w -> for (i in 0 until w.childCount) w.getChildAt(i).let { dim(it, (w.top + it.top - t) / (fade / 2)) } }
        }

        private fun dim(v: View, a: Float) {
            if (a < 1f) { faded.add(v); v.animate().cancel(); v.alpha = a.coerceAtLeast(0f) } else if (faded.remove(v)) v.alpha = 1f
        }
    }

    // ---------- Cards ----------

    internal open class Holder(val root: FrameLayout, val image: ImageView, val label: TextView, val sub: TextView? = null, val progress: View? = null) :
        RecyclerView.ViewHolder(root)

    internal class CardAdapter<T>(
        private var items: List<T>,
        private val create: (ViewGroup) -> Holder,
        /** "See More" at the end of the row (opens everything in that section). */
        private val more: (() -> Unit)? = null,
        private val moreCard: ((ViewGroup) -> Holder)? = null,
        private val bind: (Holder, T) -> Unit,
    ) : RecyclerView.Adapter<Holder>() {
        fun update(list: List<T>) { items = list; notifyDataSetChanged() }
        /** Adds to the end without disturbing what's on screen (keeps the highlight where it is). */
        fun append(more: List<T>) {
            if (more.isEmpty()) return
            val at = items.size
            items = items + more
            notifyItemRangeInserted(at, more.size)
        }
        private fun hasMore() = more != null && moreCard != null && items.isNotEmpty()
        override fun getItemCount() = items.size + if (hasMore()) 1 else 0
        override fun getItemViewType(position: Int) = if (position >= items.size) 1 else 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = if (viewType == 1) moreCard!!(parent) else create(parent)
        override fun onBindViewHolder(holder: Holder, position: Int) {
            if (position >= items.size) {
                holder.root.setOnClickListener { v ->
                    Diag.send(v.context, "watch", "See More pressed")
                    try { more?.invoke() } catch (e: Exception) { Diag.send(v.context, "watch", "See More failed: ${e.javaClass.simpleName}: ${e.message}") }
                }
                return
            }
            holder.root.getTag(R.id.blur_anim)?.let { (it as? TextView)?.text = "${position + 1}" }
            bind(holder, items[position])
        }
    }

    /** Grey cards that breathe gently while a row's titles load (so the page never looks empty or jumps). */
    internal inner class SkeletonAdapter(private val w: Float, private val h: Float, private val count: Int = 7) : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = count
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val c = parent.context
            val root = FrameLayout(c).apply {
                layoutParams = RecyclerView.LayoutParams(dp(c, w), dp(c, h)).apply { marginEnd = dp(c, 20f) }
                background = GradientDrawable().apply { cornerRadius = dp(c, 10f).toFloat(); setColor(0x1AFFFFFF) }
                isFocusable = false
            }
            return Holder(root, ImageView(c), TextView(c))
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.root.alpha = 0.5f
            holder.root.animate().cancel()
            if (Device.lite(holder.root.context)) return          // a small box: still placeholders, no endless pulse
            holder.root.animate().alpha(1f).setStartDelay((position * 90L) % 500).setDuration(700).withEndAction {
                holder.root.animate().alpha(0.5f).setDuration(700).withEndAction { if (holder.root.isAttachedToWindow) onBindViewHolder(holder, position) }.start()
            }.start()
        }
        override fun onViewRecycled(holder: Holder) { holder.root.animate().cancel() }
    }

    // ---------- Bits ----------

    internal fun timeRange(p: LiveGuide.Programme): String {
        val f = DateFormat.getTimeFormat(this)
        return "${f.format(Date(p.start))} – ${f.format(Date(p.stop))}"
    }

    internal fun heroImage() = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }

    internal fun lp(top: Float) = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(this@WatchActivity, top) }

    companion object {
        internal const val FEATURE_MS = 10_000L
        private var numbered = false
        /** "Who's watching?" when Watch opens: off (the profile is picked at home). */
        internal const val WATCH_WHO = false
        const val EXTRA_TAB = "tab"
        const val EXTRA_QUERY = "query"
        /** What the home screen asked to open: a film (its page) or something half watched (carries on). */
        internal var opening: Any? = null
    }
}
