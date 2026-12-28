package com.morgan.minimallauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.morgan.minimallauncher.GlassUi.dp
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

// The Watch page's film tiles: wide official art with the film's own logo, Apple TV style. Each one is painted once,
// off the main thread, into a single picture (art, shading, logo, rounded corners), so a row slides as one image per tile.

/** What a tile shows. [wide]: a still; [tall]: a poster, used only when there's nothing wide; [quiet]: no name over a wide picture (it's written underneath); [mark]: the channel's logo, for its corner. */
internal class Film(val name: String, val wide: String?, val tall: String?, val imdb: String?, val quiet: Boolean = false, val mark: String? = null) {
    constructor(t: WatchCatalog.Title) : this(t.name, t.backdrop, t.poster, t.imdbId)
    val key get() = imdb ?: wide ?: tall ?: name
}

internal object TileArt {
    const val W = 160f
    const val H = 90f
    /** How much a tile grows when you're on it. It's painted at that size, so the one you're looking at is the sharpest. */
    const val GROW = 1.08f
    const val ROUND = 10f

    private val main = Handler(Looper.getMainLooper())
    private val pool = ThreadPoolExecutor(3, 3, 20, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread(r, "tiles").apply { priority = Thread.MIN_PRIORITY + 1; isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    private val cache = object : LruCache<String, Bitmap>(22 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.width * value.height * 4
    }
    /** Another app is on screen: hand the memory back (tiles are painted again from the saved files). */
    fun trim() = cache.evictAll()

    fun load(v: TileView, film: Film, raised: Boolean = false) = fetch(v, "${film.key}|$raised|${film.mark.orEmpty()}", { paint(it, film, raised) }) { c ->
        // Its picture wouldn't load: its name instead of an empty card (not kept, so the picture is tried again next time).
        nameOnly(c, film.name, c.resources.displayMetrics.density * GROW, film.mark)
    }

    /** A match: both crests on their teams' colours. [score]: written between them. */
    fun match(v: TileView, m: Sport.Match, score: String?) {
        val one = if (m.teamGame) m.homeLogo ?: m.follow.logo else m.follow.logo
        val two = if (m.teamGame) m.awayLogo else null
        fetch(v, "match|$one|$two|${score.orEmpty()}|${if (one == null) m.title else ""}", { c -> crests(c, m, one, two, score) }) { c -> nameOnly(c, m.title, c.resources.displayMetrics.density * GROW) }
    }

    private fun crests(c: Context, m: Sport.Match, one: String?, two: String?, score: String?): Bitmap? {
        val plainA = one?.let { open(c, it, 200) } ?: return null
        val plainB = two?.let { open(c, it, 200) }
        val d = c.resources.displayMetrics.density * GROW
        val w = Math.round(W * d); val h = Math.round(H * d)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out); val r = ROUND * d
        canvas.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Path.Direction.CW) })
        canvas.drawColor(0xFF17181D.toInt())
        fun soft(colour: Int) = HeroArt.calm(colour) and 0xFFFFFF or (0xB3 shl 24)
        val ca = HeroArt.teamColour(LiveScores.colourOf(m.homeColor, m.homeAbbr, m.homeAlt), plainA)
        val cb = HeroArt.teamColour(LiveScores.colourOf(m.awayColor, m.awayAbbr, m.awayAlt), plainB)
        val a = HeroArt.onColour(plainA, ca, one) { u -> open(c, u, 200) }
        val b = plainB?.let { HeroArt.onColour(it, cb, two) { u -> open(c, u, 200) } }
        HeroArt.glow(canvas, w * 0.12f, h * 0.35f, w * 0.62f, soft(ca)); HeroArt.glow(canvas, w * 0.88f, h * 0.35f, w * 0.62f, soft(if (b != null) cb else ca))
        val size = 46f * d
        fun put(crest: Bitmap, x: Float) {
            HeroArt.glow(canvas, x, h / 2f, size * 0.8f, 0x33FFFFFF)
            val s = size / maxOf(crest.width, crest.height)
            canvas.drawBitmap(crest, null, RectF(x - crest.width * s / 2, h / 2f - crest.height * s / 2, x + crest.width * s / 2, h / 2f + crest.height * s / 2), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            crest.recycle()
        }
        if (b != null) { put(a, w * 0.24f); put(b, w * 0.76f) } else put(a, w * 0.5f)
        if (score != null && b != null) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; textSize = 17f * d; typeface = GlassUi.font(c, R.font.inter_semibold); textAlign = Paint.Align.CENTER; letterSpacing = -0.02f
                setShadowLayer(4f * d, 0f, 0f, 0x99000000.toInt()) }
            val room = w * 0.52f - size
            p.measureText(score).let { if (it > room) p.textSize *= (room / it).coerceAtLeast(0.6f) }
            canvas.drawText(score, w / 2f, h / 2f - (p.ascent() + p.descent()) / 2f, p)
        }
        rim(canvas, w, h, r, d)
        return fast(out)
    }

    /** The channel's logo in the corner of a programme's picture. */
    private fun mark(canvas: Canvas, c: Context, url: String, d: Float) {
        val raw = open(c, url, 220) ?: return
        val logo = HeroArt.trimmed(raw, 30f * d, 13f * d) ?: HeroArt.fit(raw.width, raw.height, 30f * d, 15f * d).let { (a, b) -> Bitmap.createScaledBitmap(raw, a, b, true) }
        val box = RectF(6f * d, 6f * d, 6f * d + logo.width + 12f * d, 6f * d + 20f * d)
        canvas.drawRoundRect(box, 6f * d, 6f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC101114.toInt() })
        canvas.drawBitmap(logo, box.left + 6f * d, box.centerY() - logo.height / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
        if (logo !== raw) logo.recycle(); raw.recycle()
    }

    /** A kind of film ("Comedy") written over a still from one. */
    fun kind(v: TileView, name: String, url: String?) = fetch(v, "kind|$name|$url", { c ->
        val d = c.resources.displayMetrics.density * GROW
        val w = Math.round(W * d); val h = Math.round(H * d)
        url?.let { open(c, it.replace("/s1440", "/s640"), w) ?: open(c, it, w) }?.let { b ->
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out); val r = ROUND * d
            canvas.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Path.Direction.CW) })
            fill(canvas, b, w, h, 0.25f); b.recycle()
            canvas.drawPaint(Paint(Paint.DITHER_FLAG).apply { shader = LinearGradient(0f, h * 0.2f, 0f, h.toFloat(), 0x1A000000, 0xCC000000.toInt(), Shader.TileMode.CLAMP) })
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; textSize = 15.5f * d; typeface = GlassUi.font(c, R.font.inter_semibold); letterSpacing = -0.015f; setShadowLayer(5f * d, 0f, d, 0x80000000.toInt()) }
            canvas.drawText(name, 11f * d, h - 12f * d, p)
            rim(canvas, w, h, r, d)
            fast(out)
        }
    }) { c -> nameOnly(c, name, c.resources.displayMetrics.density * GROW) }

    /** Someone's photo, round, or their initials when there isn't one. [size]: how wide it's drawn. */
    fun face(v: TileView, p: WatchCatalog.Person, size: Float) = fetch(v, "face|${p.photo ?: p.name}",
        { c -> if (p.photo == null) initials(c, p.name, size) else photo(c, p.photo, size) }) { c -> initials(c, p.name, size) }

    /** A small upright poster (what else an actor's been in). */
    fun poster(v: TileView, url: String, w: Float, h: Float) = fetch(v, "poster|$url", { c ->
        open(c, url, 160)?.let { b ->
            val d = c.resources.displayMetrics.density
            val out = Bitmap.createBitmap(Math.round(w * d), Math.round(h * d), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out); val r = 5f * d
            canvas.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, out.width.toFloat(), out.height.toFloat()), r, r, Path.Direction.CW) })
            fill(canvas, b, out.width, out.height, 0.3f); b.recycle()
            rim(canvas, out.width, out.height, r, d)
            fast(out)
        }
    }) { null }

    private fun disc(c: Context, size: Float, draw: (Canvas, Int) -> Unit): Bitmap {
        val d = c.resources.displayMetrics.density * 1.12f
        val w = Math.round(size * d)
        val out = Bitmap.createBitmap(w, w, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawCircle(w / 2f, w / 2f, w / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A2B31.toInt() })
        // Cut to the circle by painting, not clipping: a clipped edge is jagged.
        val layer = canvas.saveLayer(0f, 0f, w.toFloat(), w.toFloat(), Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_ATOP) })
        draw(canvas, w)
        canvas.restoreToCount(layer)
        rim(canvas, w, w, w / 2f, d)
        return fast(out)
    }

    private fun photo(c: Context, url: String, size: Float): Bitmap? {
        val source = open(c, url, 150) ?: return null
        return disc(c, size) { canvas, w -> fill(canvas, source, w, w, 0.2f) }.also { source.recycle() }
    }

    private fun initials(c: Context, name: String, size: Float) = disc(c, size) { canvas, w ->
        canvas.drawPaint(Paint(Paint.DITHER_FLAG).apply { shader = LinearGradient(0f, 0f, 0f, w.toFloat(), 0xFF4A4C57.toInt(), 0xFF24252B.toInt(), Shader.TileMode.CLAMP) })
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt(); textSize = w * 0.34f; typeface = GlassUi.font(c, R.font.inter_semibold); textAlign = Paint.Align.CENTER }
        canvas.drawText(initialsOf(name), w / 2f, w / 2f - (p.ascent() + p.descent()) / 2f, p)
    }

    /** "James Badge Dale" is JD. */
    internal fun initialsOf(name: String): String {
        val words = name.split(' ').filter { it.isNotBlank() }
        return (words.firstOrNull()?.take(1).orEmpty() + if (words.size > 1) words.last().take(1) else "").uppercase()
    }

    private fun fetch(v: TileView, key: String, make: (Context) -> Bitmap?, spare: (Context) -> Bitmap?) {
        if (v.want == key && v.picture != null) return
        v.want = key
        cache.get(key)?.let { v.show(it, false); return }
        v.show(null, false)
        val c = v.context.applicationContext
        pool.execute {
            if (v.want != key) return@execute                       // scrolled away before its turn
            val bmp = cache.get(key) ?: try { make(c) } catch (e: Throwable) { null }
            if (bmp != null) cache.put(key, bmp)
            val show = bmp ?: try { spare(c) } catch (e: Throwable) { null }
            main.post { if (v.want == key) v.show(show, true) }
        }
    }

    private fun paint(c: Context, film: Film, raised: Boolean): Bitmap? {
        val d = c.resources.displayMetrics.density * GROW
        val w = Math.round(W * d); val h = Math.round(H * d)
        val small = film.wide?.replace("/s1440", "/s640")
        val wide = listOfNotNull(HeroArt.artUrl(film.imdb, small = true), small, film.wide).distinct().firstNotNullOfOrNull { open(c, it, w) }
        val tall = if (wide == null) film.tall?.let { open(c, it, h) } else null
        val source = wide ?: tall ?: return if (film.wide == null && film.tall == null) nameOnly(c, film.name, d, film.mark) else null
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val r = ROUND * d
        canvas.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Path.Direction.CW) })
        val poster = source.height > source.width
        if (poster) {
            // Only a tall poster: whole on the right, over a soft copy of itself, with the name beside it.
            val soft = HeroArt.blurred(cover(source, 240, 135, 0.3f))
            fill(canvas, soft, w, h, 0.5f)
            canvas.drawColor(0x73000000)
            val pw = h * source.width / source.height.toFloat()
            // Its left edge melts into the soft copy: no line down the middle of the card.
            // (When the name is written underneath anyway, it sits in the middle and melts on both sides.)
            val middle = film.quiet
            val left = if (middle) (w - pw) / 2f else w - pw
            val at = RectF(left, 0f, left + pw, h.toFloat())
            val layer = canvas.saveLayer(at, null)
            canvas.drawBitmap(source, null, at, Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.drawRect(at, Paint(Paint.DITHER_FLAG).apply {
                xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
                shader = if (middle) LinearGradient(at.left, 0f, at.right, 0f, intArrayOf(0, 0xFF000000.toInt(), 0xFF000000.toInt(), 0), floatArrayOf(0f, 0.2f, 0.8f, 1f), Shader.TileMode.CLAMP)
                    else LinearGradient(at.left, 0f, at.left + pw * 0.42f, 0f, 0, 0xFF000000.toInt(), Shader.TileMode.CLAMP)
            })
            canvas.restoreToCount(layer)
        } else fill(canvas, source, w, h, 0.35f)
        source.recycle()
        val shade = Paint(Paint.DITHER_FLAG).apply { shader = LinearGradient(0f, h.toFloat(), 0f, h * 0.35f, 0x99000000.toInt(), 0, Shader.TileMode.CLAMP) }
        canvas.drawRect(0f, h * 0.35f, w.toFloat(), h.toFloat(), shade)
        val side = 9.5f * d
        val base = h - (if (raised) 17f else 9f) * d
        val logo = if (poster) null else try { HeroArt.logo(c, film.imdb, 92f * d, 36f * d) } catch (e: Throwable) { null }
        if (logo != null) {
            canvas.drawBitmap(logo, side, base - logo.height, Paint(Paint.FILTER_BITMAP_FLAG))
            logo.recycle()
        } else if (!film.quiet) {
            val room = if (poster) w - h * 0.67f - side * 2 else w * 0.78f
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = -1; textSize = 12.5f * d; typeface = GlassUi.font(c, R.font.inter_semibold); letterSpacing = -0.01f
                setShadowLayer(3f * d, 0f, 0f, 0x99000000.toInt())
            }
            wholeWords(p, film.name, room)
            val l = StaticLayout.Builder.obtain(film.name, 0, film.name.length, p, room.toInt().coerceAtLeast(1))
                .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
            canvas.save(); canvas.translate(side, base - l.height); l.draw(canvas); canvas.restore()
        }
        film.mark?.let { mark(canvas, c, it, d) }
        rim(canvas, w, h, r, d)
        return fast(out)
    }

    /** Smaller writing when a long word wouldn't fit across, so no word is broken over two lines. */
    private fun wholeWords(p: TextPaint, name: String, room: Float) {
        val widest = name.split(' ').maxOfOrNull { p.measureText(it) } ?: return
        if (widest > room && room > 0) p.textSize *= (room / widest * 0.98f).coerceAtLeast(0.6f)
    }

    /** No picture anywhere: its name on a quiet dark card (or its channel's logo, when the name is written underneath). */
    private fun nameOnly(c: Context, name: String, d: Float, logo: String? = null): Bitmap {
        val w = Math.round(W * d); val h = Math.round(H * d)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out); val r = ROUND * d
        canvas.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Path.Direction.CW) })
        canvas.drawPaint(Paint(Paint.DITHER_FLAG).apply { shader = LinearGradient(0f, 0f, w * 0.4f, h.toFloat(), 0xFF34363F.toInt(), 0xFF17181C.toInt(), Shader.TileMode.CLAMP) })
        logo?.let { open(c, it, 400) }?.let { raw ->
            val b = HeroArt.trimmed(raw, 78f * d, 38f * d) ?: raw
            val (bw, bh) = HeroArt.fit(b.width, b.height, 78f * d, 38f * d)
            canvas.drawBitmap(b, null, RectF((w - bw) / 2f, (h - bh) / 2f, (w + bw) / 2f, (h + bh) / 2f), Paint(Paint.FILTER_BITMAP_FLAG))
            rim(canvas, w, h, r, d)
            return fast(out)
        }
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt(); textSize = 13f * d; typeface = GlassUi.font(c, R.font.inter_semibold); letterSpacing = -0.01f }
        wholeWords(p, name, w - 24 * d)
        val l = StaticLayout.Builder.obtain(name, 0, name.length, p, (w - 24 * d).toInt()).setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        canvas.translate(12 * d, (h - l.height) / 2f); l.draw(canvas); canvas.translate(-12 * d, -(h - l.height) / 2f)
        rim(canvas, w, h, r, d)
        return fast(out)
    }

    /** Handed to the graphics chip here, off the main thread, not while a row is moving. */
    fun fast(b: Bitmap): Bitmap = (try { b.copy(Bitmap.Config.HARDWARE, false) } catch (e: Throwable) { null })?.also { b.recycle() } ?: b

    fun open(c: Context, url: String, want: Int): Bitmap? =
        ImageLoader.file(c, url)?.let { f -> HeroArt.decode(f.path, want) ?: run { f.delete(); null } }

    /** Fills [w] x [h] with the picture, keeping its shape; [lean]: 0 keeps the top, 1 the bottom. */
    fun fill(canvas: Canvas, b: Bitmap, w: Int, h: Int, lean: Float) {
        val s = maxOf(w / b.width.toFloat(), h / b.height.toFloat())
        canvas.drawBitmap(b, Matrix().apply { setScale(s, s); postTranslate((w - b.width * s) / 2f, (h - b.height * s) * lean) },
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
    }

    private fun cover(b: Bitmap, w: Int, h: Int, lean: Float) =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { fill(Canvas(it), b, w, h, lean) }

    /** A hairline of light round the edge, brightest along the top. */
    fun rim(canvas: Canvas, w: Int, h: Int, r: Float, d: Float) {
        val t = 0.75f * d
        canvas.drawRoundRect(RectF(t / 2, t / 2, w - t / 2, h - t / 2), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = t
            shader = LinearGradient(0f, 0f, 0f, h * 0.5f, 0x3DFFFFFF, 0x1AFFFFFF, Shader.TileMode.CLAMP)
        })
    }
}

/** One picture with rounded corners, plus what changes: a small label, a progress line, a brighter edge when you're on it. */
internal class TileView(c: Context, private val round: Float = TileArt.ROUND) : View(c) {
    @Volatile var want: String? = null
    var picture: Bitmap? = null; private set
    var badge: String? = null; set(v) { if (v != field) { field = v; invalidate() } }
    var badgeColour = 0xB8101114.toInt()
    /** Bottom right: 4K, Dolby. */
    var corner: String? = null; set(v) { if (v != field) { field = v; invalidate() } }
    /** How far through you are (0 to 1); less than 0 = no line. */
    var progress = -1f; set(v) { if (v != field) { field = v; invalidate() } }
    /** Its name, written small until the picture arrives. */
    var waiting: String? = null; set(v) { if (v != field) { field = v?.let { TextUtils.ellipsize(it, namePaint, 138f * d, TextUtils.TruncateAt.END).toString() }; invalidate() } }
    private val namePaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt(); textSize = 12f * c.resources.displayMetrics.density; typeface = GlassUi.font(c, R.font.inter_medium) }
    /** Words in the middle instead of a picture ("See More"). */
    var words: String? = null

    private val d = c.resources.displayMetrics.density
    private val box = RectF()
    private val art = Paint(Paint.FILTER_BITMAP_FLAG)
    private val flat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d; color = 0x66FFFFFF }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; textSize = 8.5f * d; typeface = GlassUi.font(c, R.font.inter_semibold) }
    private var fade: ValueAnimator? = null
    private var on = false

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, round * d) }
        }
    }

    fun show(b: Bitmap?, soft: Boolean) {
        fade?.cancel(); fade = null
        picture = b
        art.alpha = 255
        if (b != null && soft && !Device.lite(context)) {
            art.alpha = 0
            fade = ValueAnimator.ofInt(0, 255).apply { duration = 200; addUpdateListener { art.alpha = it.animatedValue as Int; invalidate() }; start() }
        }
        invalidate()
    }

    /** The highlight arrives or leaves: it lifts off the page with a shadow, like an Apple TV tile. */
    fun lift(has: Boolean, grow: Float) {
        on = has
        clipToOutline = has                       // the light that sweeps across keeps to the rounded corners
        Motion.float(this, has, grow, 12f, round * d)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { box.set(0f, 0f, w.toFloat(), h.toFloat()) }
    override fun hasOverlappingRendering() = false

    override fun onDraw(canvas: Canvas) {
        val r = round * d
        val b = picture
        if (b == null || art.alpha < 255) { flat.color = if (words != null) 0x24FFFFFF else 0xFF1B1C20.toInt(); canvas.drawRoundRect(box, r, r, flat) }
        if (b != null) canvas.drawBitmap(b, null, box, art)
        else if (words == null) waiting?.let { canvas.drawText(it, 11f * d, height - 12f * d, namePaint) }
        words?.let {
            label.textSize = 12.5f * d
            canvas.drawText(it, (width - label.measureText(it)) / 2f, height / 2f - (label.ascent() + label.descent()) / 2f, label)
        }
        badge?.let { chip(canvas, it, 7f * d, 7f * d, badgeColour) }
        corner?.let { label.textSize = 7.5f * d; chip(canvas, it, width - 6f * d - label.measureText(it) - 9f * d, height - 6f * d - 14f * d, 0x99101114.toInt()) }
        if (progress >= 0f) {
            val left = 9f * d; val room = width - left * 2; val top = height - 10.5f * d; val th = 3f * d
            flat.color = 0x59FFFFFF; canvas.drawRoundRect(left, top, left + room, top + th, th / 2, th / 2, flat)
            flat.color = -1; canvas.drawRoundRect(left, top, left + (room * progress.coerceIn(0f, 1f)).coerceAtLeast(th), top + th, th / 2, th / 2, flat)
        }
        if (on) { val i = edge.strokeWidth / 2; canvas.drawRoundRect(i, i, width - i, height - i, r - i, r - i, edge) }
    }

    private fun chip(canvas: Canvas, s: String, x: Float, y: Float, colour: Int) {
        if (x < width / 2f) label.textSize = 8.5f * d
        flat.color = colour
        val h = if (x < width / 2f) 16f * d else 14f * d
        canvas.drawRoundRect(x, y, x + label.measureText(s) + 9f * d, y + h, 4.5f * d, 4.5f * d, flat)
        canvas.drawText(s, x + 4.5f * d, y + h / 2f - (label.ascent() + label.descent()) / 2f, label)
    }
}

/** A tile with its name underneath: always there in a Top 10 (with its big number) and Continue Watching, otherwise when you're on it. */
internal class TileHolder(root: FrameLayout, val tile: TileView, name: TextView, val about: TextView, val rank: TextView?, val always: Boolean) :
    WatchActivity.Holder(root, ImageView(root.context), name, about)

/** The rows' heights: tile, words underneath and the space before the next row. */
internal const val TILE_ROW = 146f
internal const val RANK_ROW = 172f
/** The page's side margin (81 of 1920). */
internal const val SIDE = 40.5f

internal fun WatchActivity.filmTile(parent: ViewGroup, ranked: Boolean = false, always: Boolean = ranked): TileHolder = newTile(parent, ranked, always)

internal fun newTile(parent: ViewGroup, ranked: Boolean = false, always: Boolean = ranked): TileHolder {
    val c = parent.context
    val root = FrameLayout(c).apply {
        layoutParams = RecyclerView.LayoutParams(dp(c, TileArt.W), dp(c, TileArt.H + 38f)).apply { marginEnd = dp(c, 20f) }
        clipChildren = false; clipToPadding = false
        isFocusable = true; isClickable = true
    }
    val tile = TileView(c)
    root.addView(tile, FrameLayout.LayoutParams(-1, dp(c, TileArt.H)))
    val rank = if (!ranked) null else GlassUi.text(c, "", 31f, R.font.inter_semibold, 0x6BFFFFFF).apply {
        GlassUi.flex(this, 800, 80)
        root.addView(this, FrameLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, TileArt.H + 9f) })
        root.setTag(R.id.blur_anim, this)                // the row fills in its place (1, 2, 3...)
    }
    val left = if (ranked) 25f else 1f
    fun line(size: Float, colour: Int, top: Float) = GlassUi.text(c, "", size, R.font.inter_medium, colour).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; alpha = if (always) 1f else 0f
        root.addView(this, FrameLayout.LayoutParams(-1, -2).apply { leftMargin = dp(c, left); topMargin = dp(c, TileArt.H + top) })
    }
    return TileHolder(root, tile, line(12f, 0xE6FFFFFF.toInt(), 11f), line(10.5f, 0x85FFFFFF.toInt(), 26f), rank, always)
}

/** The highlight on a tile: the picture lifts, its words come up. */
internal fun tileFocus(h: TileHolder, onFocus: () -> Unit) {
    h.root.setOnFocusChangeListener { _, has ->
        h.tile.lift(has, TileArt.GROW)
        if (!h.always) for (v in listOf(h.label, h.about)) v.animate().alpha(if (has) 1f else 0f).setDuration(160).start()
        for (v in listOf(h.label, h.about)) v.animate().translationY(if (has) dp(v.context, 3f).toFloat() else 0f)
        if (has) onFocus()
    }
}

/** A film or show from the catalogue on a tile. */
internal fun WatchActivity.bindFilm(h: TileHolder, t: WatchCatalog.Title) {
    h.label.text = t.name; h.tile.waiting = t.name
    h.about.text = (if (h.rank != null) t.genres.take(2) else listOfNotNull(t.year.takeIf { it > 0 }?.toString(), t.imdb?.let { "IMDb %.1f".format(it) }, t.genres.firstOrNull())).joinToString(" · ")
    h.root.contentDescription = t.name
    TileArt.load(h.tile, Film(t))
    // A quiet label: new, a new episode, very well rated (a Top 10 row has its numbers instead).
    h.tile.badge = badgeFor(t)?.takeIf { h.rank == null }
    h.tile.corner = avLabel(t.name)
    h.root.setOnClickListener { openDetail(t, h.root) }
    // Hold OK: Play / Go to Film / My List (Apple TV app).
    h.root.setOnLongClickListener { titleMenu(t, h.root); true }
    tileFocus(h) { showTitleHero(t) }
}

/** The last tile of a row: "See More". */
internal fun WatchActivity.seeMoreTile(parent: ViewGroup): TileHolder = filmTile(parent).also { h ->
    h.tile.words = "See More"
    h.root.contentDescription = "See More"
    tileFocus(h) { }
}

/** A Dodgy Box film or show: its official art and logo once found by name, or its own poster if nobody knows it. */
internal fun WatchActivity.dressLibrary(h: TileHolder, name: String, poster: String?, kind: String) {
    h.label.text = name
    h.root.contentDescription = name
    h.about.text = Regex("\\b(19|20)\\d{2}\\b").find(name)?.value.orEmpty()
    fun dress(t: WatchCatalog.Title?) {
        h.label.text = t?.name ?: name
        if (t != null) h.about.text = listOfNotNull(t.year.takeIf { it > 0 }?.toString(), t.imdb?.let { "IMDb %.1f".format(it) }, t.genres.firstOrNull()).joinToString(" · ")
        TileArt.load(h.tile, Film(name.replace(Regex("\\s*\\((19|20)\\d{2}\\)\\s*$"), ""), t?.backdrop, poster ?: t?.poster, t?.imdbId))
    }
    if (resumeTitles.containsKey(name)) return dress(resumeTitles[name])
    h.tile.want = "find|$name"; h.tile.show(null, false)
    resumeTitle(name, kind) { t -> if (h.root.contentDescription == name) dress(t) }
}
