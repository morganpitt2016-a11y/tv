package com.morgan.minimallauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.os.Build
import android.util.LruCache

/**
 * The home screen's big picture, made ready off the main thread: the film's own artwork with its shading already
 * painted in (so the TV draws one picture, not three layers), a small blurred copy for the glass, and the film's real
 * logo trimmed to size.
 */
object HeroArt {
    class Art(val picture: Bitmap, val blur: Bitmap, val logo: Bitmap?)

    /** A picture or two kept ready, so going back to the app you just left is instant. */
    private val kept by lazy { LruCache<String, Art>(3) }
    fun ready(backdrop: String, watch: Boolean = false): Art? = kept.get(name(backdrop, watch))
    private fun name(backdrop: String, watch: Boolean) = if (watch) "w|$backdrop" else backdrop
    /** Another app is on screen: keep only the picture home will come back to. */
    fun trim(keep: Int) = kept.trimToSize(keep)

    /**
     * Makes the picture (blocking: call off the main thread). Null when it can't be fetched.
     * [watch]: shaded for the Watch page (words down the left, rows along the bottom) instead of home.
     */
    fun make(c: Context, backdrop: String, imdb: String?, watch: Boolean = false): Art? {
        ready(backdrop, watch)?.let { return it }
        val lite = Device.lite(c)
        val w = if (lite) 1280 else 1920          // dot for dot on the screen: never enlarged
        val h = w * 9 / 16
        // The film's official artwork first; a still from it only when there isn't any.
        val source = listOfNotNull(artUrl(imdb), sharp(c, backdrop), backdrop).distinct()
            .firstNotNullOfOrNull { u -> ImageLoader.file(c, u)?.let { f -> decode(f.path, w) ?: run { f.delete(); null } } } ?: return null
        val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        val s = maxOf(w / source.width.toFloat(), h / source.height.toFloat())
        canvas.drawBitmap(source, Matrix().apply {
            setScale(s, s); postTranslate((w - source.width * s) / 2f, (h - source.height * s) * 0.35f)
        }, Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
        source.recycle()
        if (watch) shadeWatch(canvas, w.toFloat(), h.toFloat(), brightness(picture)) else shade(canvas, w.toFloat(), h.toFloat())
        val blur = blurred(picture)
        val logo = try { logo(c, imdb) } catch (e: Throwable) { null }
        // Handed to the graphics chip here, not in the middle of the fade.
        val fast = try { picture.copy(Bitmap.Config.HARDWARE, false) } catch (e: Throwable) { null }
        if (fast != null) picture.recycle()
        return Art(fast ?: picture, blur, logo).also { kept.put(name(backdrop, watch), it) }
    }

    /** Only a poster to be had: it stands on the right, sharp, over a soft dark copy of itself. */
    fun fromPoster(c: Context, url: String): Art? {
        ready(url, watch = true)?.let { return it }
        val lite = Device.lite(c)
        val w = if (lite) 1280 else 1920; val h = w * 9 / 16
        val source = ImageLoader.file(c, url)?.let { decode(it.path, 600) } ?: return null
        val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        val small = Bitmap.createBitmap(BLUR_W, BLUR_H, Bitmap.Config.ARGB_8888)
        TileArt.fill(Canvas(small), source, BLUR_W, BLUR_H, 0.3f)
        val soft = blurred(small); small.recycle()
        TileArt.fill(canvas, soft, w, h, 0.5f)
        canvas.drawColor(0x66000000)
        shadeWatch(canvas, w.toFloat(), h.toFloat(), 0.25f)
        val ph = h * 0.62f; val pw = ph * source.width / source.height
        val at = android.graphics.RectF(w * 0.93f - pw, h * 0.1f, w * 0.93f, h * 0.1f + ph)
        val r = h * 0.02f
        canvas.drawRoundRect(at, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF16171A.toInt(); setShadowLayer(h * 0.05f, 0f, h * 0.02f, 0xB3000000.toInt()) })
        canvas.drawRoundRect(at, r, r, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = android.graphics.BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { setScale(pw / source.width, ph / source.height); postTranslate(at.left, at.top) })
            }
        })
        val blur = blurred(picture)
        return Art(picture, blur, null).also { kept.put(name(url, true), it) }
    }

    /** The largest copy JustWatch has (1920 wide); small boxes keep the 1440 one. */
    private fun sharp(c: Context, url: String) = if (Device.lite(c)) url else url.replace("/s1440", "/s1920")

    /** Fetches the files only, so the picture is quick when it's wanted. */
    fun prefetch(c: Context, backdrop: String, imdb: String?) {
        artUrl(imdb)?.let { ImageLoader.file(c, it) } ?: ImageLoader.file(c, sharp(c, backdrop))
        imdb?.let { ImageLoader.file(c, logoUrl(it)) }
    }

    fun decode(path: String, want: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= want) sample *= 2
        return try { BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) } catch (e: OutOfMemoryError) { null }
    }

    /** Darker towards the bottom (behind the apps) and in the top left corner (behind the film's logo). */
    fun shade(canvas: Canvas, w: Float, h: Float) {
        val p = Paint(Paint.DITHER_FLAG)
        p.shader = LinearGradient(0f, h, 0f, h * 0.66f, 0x8C000000.toInt(), 0x00000000, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, h * 0.66f, w, h, p)
        val r = w * 0.625f
        p.shader = RadialGradient(0f, 0f, r, 0xC7000000.toInt(), 0x00000000, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(1f, 0.517f) })
        }
        canvas.drawRect(0f, 0f, r, r * 0.517f, p)
    }

    /** How bright the picture is where the words go (left, below the middle): 0 to 1. */
    private fun brightness(b: Bitmap): Float {
        val small = Bitmap.createScaledBitmap(b, 32, 18, true)
        var sum = 0; var n = 0
        for (y in 6 until 18) for (x in 0 until 12) { val p = small.getPixel(x, y); sum += (p shr 16 and 255) * 3 + (p shr 8 and 255) * 6 + (p and 255); n++ }
        if (small !== b) small.recycle()
        return sum / (n * 2550f)
    }

    /** The Watch page: darker along the bottom (behind the rows) and down the left (behind the words), more so over a bright picture. */
    private fun shadeWatch(canvas: Canvas, w: Float, h: Float, bright: Float) {
        val more = ((bright - 0.25f) / 0.4f).coerceIn(0f, 1f)
        val p = Paint(Paint.DITHER_FLAG)
        fun black(a: Float) = Math.round(a * 255) shl 24
        p.shader = LinearGradient(0f, h, 0f, h * 0.55f, black(0.72f + 0.12f * more), 0, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, h * 0.55f, w, h, p)
        p.shader = LinearGradient(0f, 0f, w * 0.55f, 0f, intArrayOf(black(0.66f + 0.14f * more), black(0.45f + 0.23f * more), 0), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w * 0.55f, h, p)
    }

    // ---------- The blurred copy, for the glass ----------

    const val BLUR_W = 240
    const val BLUR_H = 135

    fun blurred(source: Bitmap): Bitmap {
        val small = Bitmap.createScaledBitmap(source, BLUR_W, BLUR_H, true)
        val px = IntArray(BLUR_W * BLUR_H)
        small.getPixels(px, 0, BLUR_W, 0, 0, BLUR_W, BLUR_H)
        if (small !== source) small.recycle()
        blur(px, BLUR_W, BLUR_H, 2, 3)
        return Bitmap.createBitmap(px, BLUR_W, BLUR_H, Bitmap.Config.ARGB_8888)
    }

    /** Averages each pixel with its neighbours, across then down, [times] over: as smooth as a proper blur and quick. */
    fun blur(px: IntArray, w: Int, h: Int, radius: Int, times: Int) {
        val out = IntArray(px.size)
        fun pass(from: IntArray, to: IntArray, len: Int, lines: Int, step: Int, lineStep: Int) {
            val n = radius * 2 + 1
            for (line in 0 until lines) {
                val base = line * lineStep
                var r = 0; var g = 0; var b = 0
                for (i in -radius..radius) {
                    val p = from[base + i.coerceIn(0, len - 1) * step]
                    r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255
                }
                for (i in 0 until len) {
                    to[base + i * step] = (255 shl 24) or (r / n shl 16) or (g / n shl 8) or (b / n)
                    val old = from[base + (i - radius).coerceIn(0, len - 1) * step]
                    val new = from[base + (i + radius + 1).coerceIn(0, len - 1) * step]
                    r += (new shr 16 and 255) - (old shr 16 and 255)
                    g += (new shr 8 and 255) - (old shr 8 and 255)
                    b += (new and 255) - (old and 255)
                }
            }
        }
        repeat(times) { pass(px, out, w, h, 1, w); pass(out, px, h, w, w, 1) }
    }

    // ---------- The film's own logo ----------

    /** The film's official artwork: 1920 wide, or a small copy (480) for tiles. */
    fun artUrl(imdb: String?, small: Boolean = false) = imdb?.takeIf { it.startsWith("tt") }?.let { "https://images.metahub.space/background/${if (small) "small" else "medium"}/$it/img" }
    private fun logoUrl(imdb: String) = "https://images.metahub.space/logo/medium/$imdb/img"

    /** The film's logo, trimmed, as large as fits in [maxW] x [maxH] pixels. */
    fun logo(c: Context, imdb: String?, maxW: Float = 280f * c.resources.displayMetrics.density, maxH: Float = 86f * c.resources.displayMetrics.density): Bitmap? {
        if (imdb == null || !imdb.startsWith("tt")) return null
        val file = ImageLoader.file(c, logoUrl(imdb)) ?: return null
        val raw = decode(file.path, if (maxW < 400) 400 else 600) ?: return null
        val w = raw.width; val h = raw.height
        val px = IntArray(w * h)
        raw.getPixels(px, 0, w, 0, 0, w, h)
        val look = inspect(px, w, h) ?: return null
        val (tw, th) = fit(look.right - look.left, look.bottom - look.top, maxW, maxH)
        val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(raw, Rect(look.left, look.top, look.right, look.bottom), Rect(0, 0, tw, th),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
                // A black or very dark logo wouldn't show on the picture: white instead.
                if (look.dark) colorFilter = PorterDuffColorFilter(-1, PorterDuff.Mode.SRC_IN)
            })
        raw.recycle()
        return out
    }

    class Look(val left: Int, val top: Int, val right: Int, val bottom: Int, val dark: Boolean)

    /** Finds the drawn part of a logo and whether it's too dark to see. Null if it's empty or a solid block (not a logo). */
    fun inspect(px: IntArray, w: Int, h: Int): Look? {
        var l = w; var t = h; var r = -1; var b = -1
        var n = 0L; var light = 0L; var bright = 0L
        for (y in 0 until h) for (x in 0 until w) {
            val p = px[y * w + x]
            if ((p ushr 24) < 40) continue
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
            n++
            val m = maxOf(p shr 16 and 255, p shr 8 and 255, p and 255)
            light += m
            if (m > 140) bright++
        }
        if (r - l < 8 || b - t < 4) return null
        val area = (r - l + 1).toLong() * (b - t + 1)
        if (n > area * 0.92) return null
        return Look(l, t, r + 1, b + 1, light / n < 95 && bright * 100 < n * 8)          // a dark badge with bright letters is fine as it is
    }

    /** As large as it can be inside [maxW] x [maxH]. */
    fun fit(w: Int, h: Int, maxW: Float, maxH: Float): Pair<Int, Int> {
        val s = minOf(maxW / w, maxH / h)
        return Math.round(w * s).coerceAtLeast(1) to Math.round(h * s).coerceAtLeast(1)
    }
}
