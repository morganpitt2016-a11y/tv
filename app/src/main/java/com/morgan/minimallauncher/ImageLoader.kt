package com.morgan.minimallauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

/**
 * Loads poster/backdrop/guide images from the web, cached in memory and
 * on disk. Every image is decoded at the size it's shown at (TV guide
 * pictures can be huge originals - decoding those full size runs the TV
 * out of memory).
 */
object ImageLoader {
    const val POSTER = 320
    const val CARD = 440
    const val HERO = 1280
    const val ICON = 128

    /** Newest requests first (what's on screen now), and obsolete ones are cancelled. */
    private val pool = java.util.concurrent.ThreadPoolExecutor(4, 4, 30, java.util.concurrent.TimeUnit.SECONDS,
        object : java.util.concurrent.LinkedBlockingDeque<Runnable>() {
            override fun offer(e: Runnable) = offerFirst(e)
        })
    private val pending = java.util.WeakHashMap<ImageView, java.util.concurrent.Future<*>>()
    private val main = Handler(Looper.getMainLooper())
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Another app is on screen (Netflix, YouTube): give the picture memory back to it. Pictures reload from disk. */
    fun trim(all: Boolean) { if (all) memory.evictAll() else memory.trimToSize(8 * 1024 * 1024) }

    fun load(view: ImageView, url: String?, maxWidth: Int = POSTER, fade: Boolean = true, again: Boolean = false, done: ((Bitmap?) -> Unit)? = null) {
        synchronized(pending) { pending.remove(view)?.cancel(false) }
        view.tag = url
        if (url == null) { view.setImageDrawable(null); done?.invoke(null); return }
        val key = "$maxWidth|$url"
        memory.get(key)?.let { view.setImageBitmap(it); view.alpha = 1f; done?.invoke(it); return }
        view.setImageDrawable(null)
        val c = view.context.applicationContext
        val job = pool.submit(Runnable {
            val bmp = try { fetch(c, url, maxWidth) } catch (e: Throwable) { null }
            main.post {
                if (view.tag != url) return@post
                // Didn't arrive: one more go in a few seconds, if it's still wanted (it used to stay blank until you left the page).
                if (bmp == null && !again) {
                    main.postDelayed({ if (view.tag == url && view.isAttachedToWindow) load(view, url, maxWidth, fade, true, done) else if (view.tag == url) done?.invoke(null) }, 3_000)
                    return@post
                }
                view.setImageBitmap(bmp)
                if (fade && bmp != null) { view.alpha = 0f; view.animate().alpha(1f).setDuration(220).start() }
                done?.invoke(bmp)
            }
        })
        synchronized(pending) { pending[view] = job }
    }

    /** A team's crest on a dark page: a football club's own version for dark backgrounds where it has one (Tottenham's navy vanishes otherwise). */
    fun crest(view: ImageView, url: String) {
        val dark = url.replace("/soccer/500/", "/soccer/500-dark/")
        if (dark == url) load(view, url, ICON) else load(view, dark, ICON, again = true) { if (it == null) load(view, url, ICON) }
    }

    /** Downloads and caches in the background, for images about to be shown. */
    fun prefetch(c: Context, url: String, maxWidth: Int = POSTER) {
        val app = c.applicationContext
        pool.execute(Runnable { try { fetch(app, url, maxWidth) } catch (e: Throwable) {} })
    }

    @Volatile private var lastTrim = 0L
    /** Keep the folder from growing without end - checked every few minutes, not on every image (listing it is slow). */
    private fun trimDisk(dir: File) {
        val now = System.currentTimeMillis()
        if (now - lastTrim < 5 * 60_000L) return
        lastTrim = now
        pool.execute { try { dir.listFiles()?.takeIf { it.size > 800 }?.sortedBy { it.lastModified() }?.take(300)?.forEach { it.delete() } } catch (e: Exception) {} }
    }

    private val downloading = Array(32) { Any() }

    /** The picture's file on this TV, downloaded if it isn't here yet (blocking). */
    fun file(c: Context, url: String): File? {
        val dir = File(c.cacheDir, "img").apply { mkdirs() }
        val file = File(dir, (url.hashCode().toLong() and 0xffffffffL).toString() + ".img")
        if (file.exists()) return file
        // Two tiles after the same picture: the second waits for the first's download instead of racing it.
        return synchronized(downloading[(url.hashCode() and 0x7fffffff) % downloading.size]) {
            if (file.exists()) file else try { file.takeIf { Net.download(url, it) } } catch (e: Exception) { null }
        }
    }

    /** Fetches (blocking), scaled down to at most [maxWidth] pixels wide. */
    fun fetch(c: Context, url: String, maxWidth: Int): Bitmap? {
        val key = "$maxWidth|$url"
        memory.get(key)?.let { return it }
        val file = file(c, url) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) { file.delete(); return null }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2
        val decoded = try {
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
                inSampleSize = sample
                // Posters, stills and backdrops have no see-through parts: half the memory per picture.
                // Logos and icons (small sizes) keep full colour with transparency.
                // The big full-screen pictures keep it too: skies and dark scenes showed bands with fewer colours.
                if (maxWidth in POSTER until HERO) inPreferredConfig = Bitmap.Config.RGB_565
            })
        } catch (e: OutOfMemoryError) { null } ?: return null
        // Finish the job exactly so the memory cache stays small.
        val bmp = if (decoded.width > maxWidth * 1.3f) {
            Bitmap.createScaledBitmap(decoded, maxWidth, (decoded.height * maxWidth.toFloat() / decoded.width).toInt().coerceAtLeast(1), true)
                .also { if (it !== decoded) decoded.recycle() }
        } else decoded
        bmp.prepareToDraw()             // hand it to the graphics chip now, not in the middle of a scroll
        memory.put(key, bmp)
        file.setLastModified(System.currentTimeMillis())
        file.parentFile?.let { trimDisk(it) }
        return bmp
    }
}
