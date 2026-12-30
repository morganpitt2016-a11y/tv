package com.morgan.minimallauncher

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

/**
 * The big picture on the home screen, like Apple TV's top shelf: it fills the screen with a film or show from the app
 * you're on (Watch: what you're in the middle of, then what's popular on all your apps), with its real logo.
 * Apps with no films of their own show your wallpaper instead.
 */
class HomeHero(
    private val activity: AppCompatActivity,
    private val a: ImageView, private val b: ImageView,
    private val logo: ImageView, private val words: TextView,
    private val host: Host,
) {
    interface Host {
        /** The picture completely covers the wallpaper (or no longer does). */
        fun covered(yes: Boolean)
        /** A new picture is on its way in: its blurred copy, for the glass. Null = back to the wallpaper. */
        fun picture(blur: Bitmap?)
        /** The film showing changed (null = none). */
        fun item(item: Item?)
    }

    class Item(val name: String, val backdrop: String, val imdb: String?, val title: WatchCatalog.Title?, val resume: ResumeStore.Item?) {
        var logo: Bitmap? = null
        val about: String get() {
            val t = title
            val kind = if (resume?.kind == "episode" || t?.type == "SHOW") "Series" else "Film"
            val left = resume?.takeIf { it.durSec > 0 }?.let { "${((it.durSec - it.posSec) / 60).coerceAtLeast(1)} min left" }
            val part = resume?.takeIf { it.kind == "episode" }?.let { "S${it.season} E${it.episode}" }
            return (listOf(kind) + t?.genres.orEmpty().take(2) + listOfNotNull(part, left ?: t?.year?.takeIf { it > 0 }?.toString())).joinToString(" · ")
        }
    }

    companion object {
        const val WATCH = "watch"
        /** Its only "films" are old YouTube Originals: your wallpaper is nicer. */
        private const val YOUTUBE = "com.google.android.youtube.tv"
        private const val TURN_MS = 20_000L
        private const val FADE_MS = 520L
        private const val KEEP_LIST_MS = 60 * 60_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    /** One thread; anything asked for after close() is dropped. */
    private fun one(f: java.util.concurrent.ThreadFactory) = java.util.concurrent.ThreadPoolExecutor(1, 1, 0, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue(), f, java.util.concurrent.ThreadPoolExecutor.DiscardPolicy())
    private val loader = one { r -> Thread(r, "hero").apply { priority = Thread.NORM_PRIORITY - 1; isDaemon = true } }
    private val fetcher = one { r -> Thread(r, "hero-files").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } }

    private class Shelf(val items: List<Item>, val at: Long)
    private val shelves = HashMap<String, Shelf>()
    private val place = HashMap<String, Int>()
    private var providers: Map<String, WatchCatalog.Provider>? = null
    private var person = ""

    /** The app the highlight is on, and the film that's up. */
    var app: String? = null; private set
    var showing: Item? = null; private set
    @Volatile private var wanted: Item? = null
    private var aUp = false
    private var running = false
    /** Holds still while someone is reading about the film, or is further down the page. */
    var hold = false
        set(v) { field = v; turnLater() }

    // ---------- What to show ----------

    /** The highlight moved to [name] ("watch", or an app's package). */
    fun focus(name: String) {
        if (name == app && (showing != null || wanted != null)) return
        app = name
        handler.removeCallbacks(settle)
        // Racing along the apps doesn't load every picture on the way: only where you stop.
        handler.postDelayed(settle, 160)
    }

    private val settle = Runnable { app?.let { open(it) } }

    private fun open(name: String) {
        val known = shelves[name]?.takeIf { System.currentTimeMillis() - it.at < KEEP_LIST_MS }
        if (known != null) { put(name, known.items); return }
        fill(name) { items -> if (app == name) put(name, items) }
    }

    private fun put(name: String, items: List<Item>) {
        if (items.isEmpty()) { clear(); return }
        show(items[(place[name] ?: 0) % items.size])
    }

    /** Finds the films for one app (answers on the main thread). */
    private fun fill(name: String, done: (List<Item>) -> Unit) {
        val who = person
        fun finish(items: List<Item>, keep: Boolean) {
            if (activity.isDestroyed || who != person) return
            if (keep) shelves[name] = Shelf(items, System.currentTimeMillis())
            done(items)
        }
        withProviders { all ->
            if (all == null) { finish(emptyList(), false); return@withProviders }          // offline: the wallpaper, and try again next time
            val kids = Kids.isOn(activity)
            val genres = if (kids) listOf("fml", "ani") else emptyList()
            if (name != WATCH) {
                val p = all[name].takeIf { name != YOUTUBE }
                if (p == null) { finish(emptyList(), true); return@withProviders }
                WatchCatalog.titles(activity, sort = "TRENDING", packages = listOf(p.short), first = 14, genres = genres) { l ->
                    finish(films(l).take(6), l != null)
                }
                return@withProviders
            }
            resuming { mine ->
                val shorts = all.values.map { it.short }.distinct()
                WatchCatalog.titles(activity, sort = "TRENDING", packages = shorts, first = 14, genres = genres) { l ->
                    finish((mine + films(l)).distinctBy { it.name }.take(7), l != null)
                }
            }
        }
    }

    private fun films(l: List<WatchCatalog.Title>?) = l.orEmpty().mapNotNull { t -> t.backdrop?.let { Item(t.name, it, t.imdbId, t, null) } }

    /** Up to three things you're in the middle of, newest first. */
    private fun resuming(done: (List<Item>) -> Unit) {
        val mine = ResumeStore.all(activity).filter { it.kind != "live" }.take(3)
        if (mine.isEmpty()) { done(emptyList()); return }
        val out = arrayOfNulls<Item>(mine.size)
        val heard = BooleanArray(mine.size)
        mine.forEachIndexed { i, r ->
            val name = r.series ?: r.title
            findResumeTitle(activity, name, r.kind) { t ->
                val art = t?.backdrop ?: Prefs.string(activity, "rart_$name")
                if (art != null) out[i] = Item(t?.name ?: name.replace(Regex("\\s*\\((19|20)\\d{2}\\)"), ""), art, t?.imdbId, t, r)
                if (!heard[i]) { heard[i] = true; if (heard.all { it }) done(out.filterNotNull()) }
            }
        }
    }

    private fun withProviders(done: (Map<String, WatchCatalog.Provider>?) -> Unit) {
        providers?.let { done(it); return }
        val c = activity.applicationContext
        Bg.run {
            val m = try { WatchCatalog.installedProviders(c).associateBy { it.installed!! }.takeIf { it.isNotEmpty() } } catch (e: Exception) { null }
            handler.post { providers = m; done(m) }
        }
    }

    // ---------- Showing it ----------

    private fun show(item: Item) {
        if (item.backdrop == wanted?.backdrop) return
        if (wanted == null && item.backdrop == showing?.backdrop) { item.logo = showing?.logo; showing = item; host.item(item); turnLater(); return }
        wanted = item
        HeroArt.ready(item.backdrop)?.let { fadeTo(item, it); return }
        val c = activity.applicationContext
        loader.execute {
            if (wanted !== item) return@execute                 // you've moved on since
            val art = try { HeroArt.make(c, item.backdrop, item.imdb) } catch (e: Throwable) { null }
            handler.post {
                if (wanted !== item || activity.isDestroyed) return@post
                if (art == null) { wanted = null; drop(item) } else fadeTo(item, art)
            }
        }
    }

    /** This one's picture can't be had: leave it out and go to the next. */
    private fun drop(item: Item) {
        val name = app ?: return
        val left = shelves[name]?.items?.filter { it !== item } ?: return
        shelves[name] = Shelf(left, if (left.isEmpty()) 0L else shelves[name]!!.at)
        put(name, left)
    }

    private fun fadeTo(item: Item, art: HeroArt.Art) {
        wanted = null
        showing = item
        item.logo = art.logo
        val into = if (aUp) b else a
        val from = if (aUp) a else b
        aUp = !aUp
        into.animate().cancel(); from.animate().cancel()
        if (from.drawable != null) from.alpha = 1f              // moved on mid-fade: never a dip to black
        into.setImageBitmap(art.picture)
        into.visibility = View.VISIBLE
        into.bringToFront()
        into.alpha = 0f
        into.animate().alpha(1f).setDuration(FADE_MS).setInterpolator(Motion.standard).withEndAction {
            from.setImageDrawable(null); from.visibility = View.INVISIBLE
            host.covered(true)
        }.start()
        host.picture(art.blur)
        host.item(item)
        title(item, art.logo)
        turnLater()
        fetchAhead()
    }

    /** The film's real logo; plain letters only when there isn't one. */
    private fun title(item: Item, art: Bitmap?) {
        val now = if (art != null) logo else words
        for (v in listOf<View>(logo, words)) v.animate().cancel()
        val old = listOf<View>(logo, words).filter { it.alpha > 0f && it.visibility == View.VISIBLE }
        fun arrive() {
            for (v in listOf<View>(logo, words)) v.visibility = if (v === now) View.VISIBLE else View.GONE
            if (art != null) logo.setImageBitmap(art) else words.text = item.name
            now.alpha = 0f
            now.animate().alpha(1f).setDuration(300).setInterpolator(Motion.standard).start()
        }
        if (old.isEmpty()) arrive()
        else { old.first().animate().alpha(0f).setDuration(160).withEndAction { arrive() }.start() }
        now.contentDescription = item.name
    }

    /** No film for this app: the wallpaper comes back. */
    private fun clear() {
        wanted = null
        handler.removeCallbacks(turn)
        if (showing == null) { host.item(null); return }
        showing = null
        host.covered(false)
        host.picture(null)
        host.item(null)
        for (v in listOf(a, b)) if (v.visibility == View.VISIBLE) {
            v.animate().cancel()
            v.animate().alpha(0f).setDuration(FADE_MS).setInterpolator(Motion.standard).withEndAction { v.setImageDrawable(null); v.visibility = View.INVISIBLE }.start()
        }
        for (v in listOf<View>(logo, words)) { v.animate().cancel(); v.animate().alpha(0f).setDuration(200).start() }
    }

    // ---------- The next film ----------

    fun count() = app?.let { shelves[it]?.items?.size } ?: 0
    fun index() = app?.let { n -> shelves[n]?.items?.indexOf(showing) } ?: -1

    fun next(step: Int = 1) {
        val name = app ?: return
        val items = shelves[name]?.items ?: return
        if (items.size < 2) return
        val i = ((items.indexOf(showing).coerceAtLeast(0) + step) % items.size + items.size) % items.size
        place[name] = i
        show(items[i])
    }

    private val turn = Runnable { if (running && !hold) next() }
    private fun turnLater() {
        handler.removeCallbacks(turn)
        if (running && !hold && showing != null) handler.postDelayed(turn, TURN_MS)
    }

    /** Once things are quiet, get the next film's files ready. */
    private val ahead = Runnable {
        val c = activity.applicationContext
        val items = app?.let { shelves[it]?.items } ?: return@Runnable
        val n = items.getOrNull((items.indexOf(showing) + 1) % items.size.coerceAtLeast(1)) ?: return@Runnable
        fetcher.execute { try { HeroArt.prefetch(c, n.backdrop, n.imdb) } catch (e: Throwable) {} }
    }
    private fun fetchAhead() { handler.removeCallbacks(ahead); handler.postDelayed(ahead, 2_500) }

    /** The other apps along the bar: their lists and first pictures, so moving along is quick. */
    fun warm(names: List<String>) {
        handler.removeCallbacksAndMessages(WARM)
        names.forEachIndexed { i, n ->
            handler.postAtTime({
                if (!running || shelves.containsKey(n)) return@postAtTime
                fill(n) { items ->
                    val first = items.firstOrNull() ?: return@fill
                    val c = activity.applicationContext
                    fetcher.execute { try { HeroArt.prefetch(c, first.backdrop, first.imdb) } catch (e: Throwable) {} }
                }
            }, WARM, android.os.SystemClock.uptimeMillis() + 4_000L + i * 1_200L)
        }
    }
    private val WARM = Any()

    // ---------- Coming and going ----------

    /** [who]: the person using it; someone else's films are forgotten. */
    fun start(who: String) {
        if (who != person) { person = who; shelves.clear(); place.clear() }
        // What you're in the middle of may have moved on while you were away.
        shelves.remove(WATCH); place.remove(WATCH)
        running = true
        app?.let { n -> if (n == WATCH || !shelves.containsKey(n)) open(n) }
        turnLater()
    }

    fun stop() {
        running = false
        handler.removeCallbacks(turn); handler.removeCallbacks(ahead); handler.removeCallbacksAndMessages(WARM)
        HeroArt.trim(1)
    }

    /** The home screen itself has gone. */
    fun close() { stop(); handler.removeCallbacksAndMessages(null); loader.shutdownNow(); fetcher.shutdownNow() }

    /** Apps were added or removed: look again at which services are here. */
    fun appsChanged() { providers = null; shelves.clear() }
}
