package com.morgan.minimallauncher

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The provider's own programme listings for a channel (Xtream "short EPG": what's on now and the next few
 * programmes). Fetched a few channels at a time as they scroll into view, and kept for 20 minutes.
 */
object ProviderEpg {
    private val mem = ConcurrentHashMap<Int, Pair<Long, LiveGuide.Channel?>>()
    private val pool = Executors.newFixedThreadPool(5)
    /** Everyone waiting for a channel that's being asked about now. */
    private val waiting = HashMap<Int, MutableList<(LiveGuide.Channel?) -> Unit>>()

    fun cached(id: Int): LiveGuide.Channel? = mem[id]?.takeIf { System.currentTimeMillis() - it.first < 20 * 60_000L }?.second

    /** Calls [done] (on a background thread) with the listings, or null when the provider has none. */
    fun fetch(c: Context, ch: Xtream.Live, done: (LiveGuide.Channel?) -> Unit) {
        mem[ch.id]?.let { (at, g) -> if (System.currentTimeMillis() - at < 20 * 60_000L) { done(g); return } }
        synchronized(waiting) {
            waiting[ch.id]?.let { it += done; return }
            waiting[ch.id] = mutableListOf(done)
        }
        val app = c.applicationContext
        pool.execute {
            var answered = true
            val g = try { load(app, ch) } catch (e: Exception) { answered = false; null }
            // "Nothing listed" is kept for 20 minutes; no answer at all for just one.
            mem[ch.id] = (System.currentTimeMillis() - if (answered) 0L else 19 * 60_000L) to g
            synchronized(waiting) { waiting.remove(ch.id) }.orEmpty().forEach { it(g) }
        }
    }

    private fun text(s: String): String {
        if (s.isBlank()) return ""
        val decoded = try { String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8) } catch (e: Exception) { null }
        return if (decoded != null && decoded.none { it == '�' || (it.code < 32 && it != '\n') }) decoded.trim() else s.trim()
    }

    private fun load(c: Context, ch: Xtream.Live): LiveGuide.Channel? {
        val o = JSONObject(Xtream.shortEpg(c, ch.id, 16))
        val arr = o.optJSONArray("epg_listings") ?: return null
        val out = ArrayList<LiveGuide.Programme>()
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val start = e.optString("start_timestamp").toLongOrNull()?.times(1000) ?: continue
            val stop = e.optString("stop_timestamp").toLongOrNull()?.times(1000) ?: continue
            val title = text(e.optString("title"))
            if (title.isBlank()) continue
            out += LiveGuide.Programme(title, text(e.optString("description")), start, stop, null, "")
        }
        if (out.isEmpty()) return null
        // One programme at a time: where two overlap, keep the first (the provider sometimes lists duplicates).
        val clean = ArrayList<LiveGuide.Programme>()
        for (p in out.sortedBy { it.start }) if (clean.isEmpty() || p.start >= clean.last().stop) clean += p
        return LiveGuide.Channel(ch.id.toString(), ch.name, ch.icon, clean)
    }
}
