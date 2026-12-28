package com.morgan.minimallauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import com.morgan.minimallauncher.GlassUi.dp
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// "On Your Apps": a tall card for every app, showing something that's really on it, melting into the app's own colour.

private const val YOUTUBE = "com.google.android.youtube.tv"
private const val SPOTIFY = "com.spotify.tv.android"
private const val TWITCH = "tv.twitch.android.app"
private val OWN_CARD = setOf(YOUTUBE, SPOTIFY, TWITCH)

/** One app on the Watch page and in its side menu. [kind]: service, dodgy, live or app. */
internal class AppSpot(val id: String, val name: String, val kind: String, val installed: Boolean, val pkg: String?, val provider: WatchCatalog.Provider?)

/** Your apps, the ones that play films first; services you haven't got come last. */
internal fun WatchActivity.appSpots(): List<AppSpot> {
    val (mine, others) = providers.filter { it.installed !in OWN_CARD }.partition { it.installed != null }
    fun service(p: WatchCatalog.Provider) = AppSpot(p.short, p.displayName, "service", p.installed != null, p.installed, p)
    return mine.map(::service) +
        listOfNotNull(if (Xtream.isSetUp(this)) AppSpot("dodgy", "Dodgy Box", "dodgy", true, null, null) else null) +
        AppSpot("live", "Live TV", "live", true, null, null) +
        listOf(YOUTUBE to "YouTube", SPOTIFY to "Spotify", TWITCH to "Twitch").filter { LiveGuide.launchIntent(this, it.first) != null }
            .map { (pkg, name) -> AppSpot(pkg, name, "app", true, pkg, null) } +
        others.map(::service)
}

internal fun WatchActivity.openSpot(s: AppSpot) {
    when (s.kind) {
        "dodgy" -> openDodgyBoxPage("MOVIE")
        "live" -> openGuide()
        "app" -> s.pkg?.let { LiveGuide.openApp(this, it) }
        else -> s.provider?.let { openProviderPage(it) }
    }
}

internal fun WatchActivity.appsRow() {
    val list = appSpots()
    if (list.isEmpty()) return
    val r = row("apps", "On Your Apps", height = 208f)
    r.list.adapter = WatchActivity.CardAdapter(list, { p -> appCard(p) }) { h, s -> bindSpot(h as TileHolder, s) }
    rows.addView(r.view)
}

private fun WatchActivity.appCard(parent: ViewGroup): TileHolder {
    val c = parent.context
    val root = FrameLayout(c).apply {
        layoutParams = RecyclerView.LayoutParams(dp(c, AppCards.W), dp(c, AppCards.H)).apply { marginEnd = dp(c, 16.5f) }
        clipChildren = false; isFocusable = true; isClickable = true
    }
    val tile = TileView(c, AppCards.ROUND)
    root.addView(tile, FrameLayout.LayoutParams(-1, -1))
    return TileHolder(root, tile, GlassUi.text(c, "", 12f, R.font.inter_semibold), GlassUi.text(c, "", 10f, R.font.inter_medium), null, false)
}

private fun WatchActivity.bindSpot(h: TileHolder, s: AppSpot) {
    val expired = s.kind == "dodgy" && Xtream.isExpired(this)
    h.root.contentDescription = when { expired -> "${s.name}, expired"; !s.installed -> "${s.name}, get the app"; else -> s.name }
    h.tile.badgeColour = if (s.kind == "live") 0xFFFF2D55.toInt() else 0xB8101114.toInt()
    h.tile.badge = when { s.kind == "live" -> "Live"; expired -> "Expired"; !s.installed -> "Get the App"; else -> null }
    h.root.alpha = if (expired) 0.6f else 1f
    AppCards.load(h.tile, s)
    h.root.setOnClickListener { openSpot(s) }
    h.root.setOnFocusChangeListener { _, has -> h.tile.lift(has, AppCards.GROW) }
}

/** Paints the cards, one at a time, off the main thread. Each is kept on the TV for a day. */
internal object AppCards {
    const val W = 133f
    const val H = 180f
    const val GROW = 1.07f
    const val ROUND = 13f
    private const val DAY = 24 * 3_600_000L

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "app-cards").apply { priority = Thread.MIN_PRIORITY + 1; isDaemon = true } }
    private val cache = LruCache<String, Bitmap>(16)
    /** Films already on a card, so two apps don't show the same one. */
    private val used = HashSet<String>()
    fun trim() = cache.evictAll()

    fun load(v: TileView, s: AppSpot) {
        if (v.want == s.id && v.picture != null) return
        v.want = s.id
        val c = v.context.applicationContext
        val file = File(File(c.cacheDir, "cards").apply { mkdirs() }, "v2_${s.id.replace(Regex("[^A-Za-z0-9]"), "_")}.png")
        val age = System.currentTimeMillis() - file.lastModified()
        // What's on live TV changes by the hour; the rest once a day.
        val old = !file.exists() || age > (if (s.kind == "live") 20 * 60_000L else DAY)
        val ready = cache.get(s.id)
        v.show(ready, false)
        if (ready != null && !old) return
        worker.execute {
            fun put(b: Bitmap, soft: Boolean) { cache.put(s.id, b); main.post { if (v.want == s.id) v.show(b, soft) } }
            var have = ready != null
            if (!have && file.exists()) BitmapFactory.decodeFile(file.path)?.let { put(TileArt.fast(it), true); have = true }
            if (!old && have) return@execute          // (a card that won't open is painted again)
            val (card, whole) = try { paint(c, s) } catch (e: Throwable) { return@execute }
            // No picture this time (offline): keep yesterday's card if there is one, and try again next time.
            if (!whole && have) return@execute
            if (whole) try { file.outputStream().use { card.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (e: Exception) {}
            put(TileArt.fast(card), true)
        }
    }

    // ---------- What each app looks like ----------

    private class Look(val colour: Int, val mark: String? = null, val ink: Int? = -1)
    private const val WIKI = "https://upload.wikimedia.org/wikipedia/commons/thumb"
    private fun mark(path: String) = "$WIKI/$path/500px-${path.substringAfterLast('/')}.png"

    private fun look(s: AppSpot): Look = when (s.provider?.technical ?: s.id) {
        "netflix", "netflixbasicwithads" -> Look(rgb(14, 5, 7), mark("0/08/Netflix_2015_logo.svg"), null)
        "amazonprime", "amazonprimevideowithads", "amazon" -> Look(rgb(0, 70, 170), mark("1/11/Amazon_Prime_Video_logo.svg"))
        "disneyplus" -> Look(rgb(6, 24, 84), mark("3/3e/Disney%2B_logo.svg"))
        "paramountplus" -> Look(rgb(0, 62, 214), mark("a/a5/Paramount_Plus.svg"))
        "appletvplus", "itunes" -> Look(rgb(15, 15, 17), mark("2/28/Apple_TV_Plus_Logo.svg"))
        "nowtv" -> Look(rgb(0, 62, 66)); "bbc" -> Look(rgb(66, 10, 48)); "itv" -> Look(rgb(16, 32, 44))
        "all4" -> Look(rgb(24, 58, 24)); "my5" -> Look(rgb(18, 22, 74)); "skygo" -> Look(rgb(10, 30, 96))
        "dodgy" -> Look(rgb(122, 48, 8)); "live" -> Look(rgb(16, 17, 22))
        YOUTUBE -> Look(rgb(40, 4, 10)); SPOTIFY -> Look(rgb(4, 38, 20)); TWITCH -> Look(rgb(30, 12, 66))
        else -> Look(rgb(28, 30, 38))
    }
    private fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b

    /** The card, and whether it has everything it should (a card without its picture isn't kept). */
    private fun paint(c: Context, s: AppSpot): Pair<Bitmap, Boolean> {
        val k = c.resources.displayMetrics.density * GROW / 2f          // the design is drawn at 266 x 360
        val w = Math.round(266 * k); val h = Math.round(360 * k)
        val look = look(s)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val r = 26 * k
        canvas.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Path.Direction.CW) })
        canvas.drawColor(look.colour)
        var whole = true
        if (s.kind == "app") glyph(canvas, s.pkg!!, w, h, k)
        else {
            val art = art(c, s)
            if (art != null) photo(canvas, art, w, 300 * k) else whole = false
        }
        // Melting into the app's own colour, all the way down.
        val base = look.colour and 0xFFFFFF
        fun a(f: Float) = (Math.round(f * 255) shl 24) or base
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint(Paint.DITHER_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(a(0f), a(0.30f), a(0.80f), a(1f)), floatArrayOf(0.34f, 0.50f, 0.67f, 0.82f), Shader.TileMode.CLAMP)
        })
        if (!name(c, canvas, s, look, w, h, k)) whole = false
        val t = 1.5f * k
        canvas.drawRoundRect(RectF(t / 2, t / 2, w - t / 2, h - t / 2), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = t
            shader = LinearGradient(0f, 0f, 0f, h * 0.35f, 0x4DFFFFFF, 0x1FFFFFFF, Shader.TileMode.CLAMP)
        })
        return out to whole
    }

    /** The app's real wordmark, or its name. False if the wordmark should be there but couldn't be fetched. */
    private fun name(c: Context, canvas: Canvas, s: AppSpot, look: Look, w: Int, h: Int, k: Float): Boolean {
        val middle = h - 50 * k
        val logo = look.mark?.let { TileArt.open(c, it, 300) }
        if (logo != null) {
            val (lw, lh) = HeroArt.fit(logo.width, logo.height, 156 * k, 58 * k)
            val left = (w - lw) / 2f
            canvas.drawBitmap(logo, null, RectF(left, middle - lh / 2f, left + lw, middle + lh / 2f), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
                look.ink?.let { colorFilter = PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) }
            })
            logo.recycle()
            return true
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = -1; textSize = 33 * k; typeface = GlassUi.font(c, R.font.inter_semibold); isFakeBoldText = true; letterSpacing = -0.03f; textAlign = Paint.Align.CENTER
        }
        val room = w - 36 * k
        if (p.measureText(s.name) > room) p.textSize *= room / p.measureText(s.name)
        canvas.drawText(s.name, w / 2f, middle - (p.ascent() + p.descent()) / 2f, p)
        return look.mark == null
    }

    // ---------- The picture ----------

    private class Pick(val url: String, val imdb: String?)

    private fun art(c: Context, s: AppSpot): Bitmap? = when (s.kind) {
        "live" -> onAir(c)
        "dodgy" -> film(c, dodgyFilms(c))
        else -> film(c, titles { done -> WatchCatalog.titles(c, sort = "TRENDING", packages = listOf(s.id), first = 12, done = done) })
    }

    /** Waits (off the main thread) for a list from the catalogue. */
    private fun titles(ask: ((List<WatchCatalog.Title>?) -> Unit) -> Unit): List<WatchCatalog.Title> {
        val done = CountDownLatch(1)
        var got: List<WatchCatalog.Title>? = null
        main.post { ask { l -> if (got == null) got = l; done.countDown() } }
        done.await(15, TimeUnit.SECONDS)
        return got.orEmpty()
    }

    private fun dodgyFilms(c: Context): List<WatchCatalog.Title> {
        if (Xtream.isExpired(c)) return emptyList()
        // A war film Dodgy Box has, a different one each day.
        val day = System.currentTimeMillis() / DAY
        val names = warFilms(c).take(20).shuffled(java.util.Random(day)).take(6).map { Xtream.clean(it.name) }
        return names.mapNotNull { n -> titles { done -> findResumeTitle(c, n, "film") { t -> done(listOfNotNull(t)) } }.firstOrNull() }
    }

    /** The one that will look best cut tall: a clear face, and not on another card already. */
    private fun film(c: Context, list: List<WatchCatalog.Title>): Bitmap? {
        val fresh = list.filter { it.backdrop != null }.let { l -> l.filterNot { it.id in used }.ifEmpty { l } }.take(8)
        val best = fresh.maxByOrNull { t ->
            val small = TileArt.open(c, HeroArt.artUrl(t.imdbId, small = true) ?: return@maxByOrNull -1f, 480) ?: return@maxByOrNull -1f
            faces(small).maxOfOrNull { it.size }.also { small.recycle() } ?: 0f
        } ?: return null
        used += best.id
        return listOfNotNull(HeroArt.artUrl(best.imdbId), best.backdrop).firstNotNullOfOrNull { TileArt.open(c, it, 900) }
    }

    /** Something on air now with a picture worth showing. */
    private fun onAir(c: Context): Bitmap? {
        val done = CountDownLatch(1)
        var guide: List<LiveGuide.Channel>? = LiveGuide.cached()
        if (guide == null) { main.post { LiveGuide.load(c) { guide = it; done.countDown() } }; done.await(40, TimeUnit.SECONDS) }
        val now = System.currentTimeMillis()
        val on = guide.orEmpty().mapNotNull { it.now(now) }.filter { it.image != null }.distinctBy { it.title }
        // Films first (the long ones), then whatever the first channels have.
        for (p in on.sortedByDescending { it.stop - it.start in 85 * 60_000L..240 * 60_000L }.take(8)) {
            val b = TileArt.open(c, p.image!!, 900) ?: continue
            if (b.width >= 480 && b.height >= 270) return b
            b.recycle()
        }
        return null
    }

    /** Faces in the picture: where across it (0 to 1) and how big. Found on the TV itself. */
    private fun faces(b: Bitmap): List<CardFace> = try {
        val w = 480; val h = (w * b.height / b.width) and 1.inv()
        val plain = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        TileArt.fill(Canvas(plain), b, w, h, 0f)
        val found = arrayOfNulls<android.media.FaceDetector.Face>(6)
        val n = android.media.FaceDetector(w, h, 6).findFaces(plain, found)
        plain.recycle()
        val at = android.graphics.PointF()
        (0 until n).mapNotNull { found[it] }.filter { it.confidence() > 0.45f }.map { it.getMidPoint(at); CardFace(at.x / w, it.eyesDistance() / w) }
    } catch (e: Throwable) { emptyList() }

    /** Draws the picture [tall] pixels high across the card, cut around whoever is in it. */
    private fun photo(canvas: Canvas, b: Bitmap, w: Int, tall: Float) {
        val s = maxOf(tall * 1.04f / b.height, w / b.width.toFloat())
        val share = w / (b.width * s)
        val left = cardCut(faces(b), share, detail(b))
        canvas.save(); canvas.clipRect(0f, 0f, w.toFloat(), tall + 1)
        canvas.drawBitmap(b, Matrix().apply { setScale(s, s); postTranslate(-left * b.width * s, 0f) }, Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
        canvas.restore()
        b.recycle()
    }

    /** How busy each of 48 strips across the picture is (people and things are busier than sky). */
    private fun detail(b: Bitmap): FloatArray {
        val w = 96; val h = 54
        val small = Bitmap.createScaledBitmap(b, w, h, true)
        val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== b) small.recycle()
        fun light(i: Int) = (px[i] shr 16 and 255) * 3 + (px[i] shr 8 and 255) * 6 + (px[i] and 255)
        val out = FloatArray(48)
        for (y in 0 until h - 1) for (x in 0 until w - 1) { val i = y * w + x; out[x / 2] += Math.abs(light(i) - light(i + 1)) + Math.abs(light(i) - light(i + w)).toFloat() }
        return out
    }

    /** Apps with no films of their own: their logo, large, lit and tilted. */
    private fun glyph(canvas: Canvas, pkg: String, w: Int, h: Int, k: Float) {
        class G(val light: Int, val deep: Int, val glow: Int, val size: Float, val x: Float, val y: Float, val turn: Float)
        val g = when (pkg) {
            YOUTUBE -> G(0xFFFF5A5F.toInt(), 0xFFE0001F.toInt(), 0x8CFF283C.toInt(), 250f, 34f, -8f, -10f)
            SPOTIFY -> G(0xFF5DFB98.toInt(), 0xFF0F9D45.toInt(), 0x6B1ED760, 230f, 52f, 14f, -10f)
            else -> G(0xFFC9A4FF.toInt(), 0xFF6A2BE0.toInt(), 0x80965AFF.toInt(), 220f, 50f, 20f, -10f)
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint(Paint.DITHER_FLAG).apply {
            shader = RadialGradient(w * 0.62f, h * 0.26f, 225 * k, g.glow, g.glow and 0xFFFFFF, Shader.TileMode.CLAMP)
        })
        val path = BrandTiles.shape(pkg) ?: return
        canvas.save()
        canvas.translate(g.x * k, g.y * k)
        canvas.rotate(g.turn, g.size * k / 2, g.size * k / 2)
        val s = g.size * k / 24f
        canvas.scale(s, s)
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 14.4f, 24f, g.light, g.deep, Shader.TileMode.CLAMP)
            setShadowLayer(2.2f, 0f, 1.8f, 0x73000000)
        })
        if (pkg == YOUTUBE) canvas.drawPath(Path().apply { moveTo(9.5f, 8.35f); lineTo(15.9f, 12f); lineTo(9.5f, 15.65f); close() },
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1 })
        canvas.restore()
    }
}

/** A face in a picture: where across it (0 to 1) and how big. */
internal class CardFace(val x: Float, val size: Float)

/**
 * Where to cut a tall card out of a wide picture: the left edge, 0 to 1, for a cut [share] of its width. Around the
 * biggest face (with any others that fit beside it); with no faces, around the busiest part, leaning to the middle.
 */
internal fun cardCut(faces: List<CardFace>, share: Float, detail: FloatArray): Float {
    val most = (1f - share).coerceAtLeast(0f)
    val lead = faces.maxByOrNull { it.size }
    if (lead != null) {
        val near = faces.filter { it.size > lead.size * 0.55f && Math.abs(it.x - lead.x) < share * 0.62f }
        val middle = (near.minOf { it.x } + near.maxOf { it.x }) / 2f
        return (middle - share / 2f).coerceIn(0f, most)
    }
    if (detail.isEmpty()) return most / 2f
    val n = detail.size; val win = Math.round(share * n).coerceIn(1, n)
    val best = (0..n - win).maxByOrNull { i ->
        val sum = (i until i + win).sumOf { detail[it].toDouble() }
        sum * (1.0 - 0.35 * Math.abs((i + win / 2.0) / n - 0.5))
    } ?: 0
    return (best / n.toFloat()).coerceIn(0f, most)
}
