package com.morgan.minimallauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Live TV guide for UK free-to-air channels, from the public Freeview
 * EPG (github.com/dp247/Freeview-EPG, rebuilt every 8 hours). The 20 MB
 * XML file is streamed and boiled down to the next ~12 hours of TV
 * channels, kept on the TV and refreshed every few hours.
 *
 * Programmes play in TiviMate (it can't be told which channel to open,
 * so it opens on your last channel) or, for BBC / ITV / Channel 4 / 5,
 * in their own apps.
 */
object LiveGuide {
    private const val EPG_URL = "https://raw.githubusercontent.com/dp247/Freeview-EPG/master/epg.xml"
    /** The same guide, pre-shrunk to ~1 MB of JSON every few hours by .github/workflows/guide.yml. */
    private const val SMALL_URL = "https://raw.githubusercontent.com/morganpitt2016-a11y/tv/guide-data/guide.json"
    private const val MAX_AGE = 4 * 3600_000L
    const val TIVIMATE = "ar.tvplayer.tv"
    private val main = Handler(Looper.getMainLooper())

    data class Programme(val title: String, val desc: String, val start: Long, val stop: Long, val image: String?, val episode: String) {
        fun isOn(now: Long = System.currentTimeMillis()) = now in start until stop
        fun progress(now: Long = System.currentTimeMillis()) = ((now - start).toFloat() / (stop - start).coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    data class Channel(val id: String, val name: String, val logo: String?, val programmes: List<Programme>) {
        fun now(t: Long = System.currentTimeMillis()) = programmes.firstOrNull { it.isOn(t) }
        fun upcoming(t: Long = System.currentTimeMillis()) = programmes.filter { it.stop > t }
    }

    @Volatile private var memory: List<Channel>? = null
    @Volatile private var loading = false
    /** The guide with finished programmes dropped, ready to show, and when that was made. */
    @Volatile private var shown: List<Channel>? = null
    @Volatile private var shownAt = 0L

    private fun cacheFile(c: Context) = File(c.filesDir, if (customUrl(c) != null) "guide_custom.json" else "guide.json")

    /** Your own guide link (e.g. the EPG link in TiviMate › Settings › EPG), so names match TiviMate's channels. */
    fun customUrl(c: Context): String? = Prefs.string(c, "epg_url")?.takeIf { it.isNotBlank() }

    fun setCustomUrl(c: Context, url: String?) {
        Prefs.setString(c, "epg_url", url?.trim()?.takeIf { it.isNotBlank() })
        memory = null
        shown = null
        File(c.filesDir, "guide_custom.json").delete()
    }

    /**
     * The guide, shown straight away from memory or the saved copy however old it is; an old
     * one is refreshed quietly for next time. Only the very first run waits for a download.
     * The callback is on the main thread.
     */
    private val waiting = mutableListOf<(List<Channel>?) -> Unit>()

    fun load(c: Context, done: (List<Channel>?) -> Unit) {
        val app = c.applicationContext
        val t0 = Perf.now()
        val ready = shown
        if (ready != null && System.currentTimeMillis() - shownAt < 90_000L) {
            Perf.note("TV guide (memory)", t0)
            done(ready)
            refreshIfStale(app)
            return
        }
        // Already being read (another screen asked a moment ago): wait for that read instead of starting a second one.
        synchronized(waiting) {
            waiting += done
            if (waiting.size > 1) return
        }
        Thread {
            val f = cacheFile(app)
            var from = "memory"
            var list: List<Channel>? = null
            try {
                var result: List<Channel>? = memory
                if (result == null && f.exists()) { result = readCache(f); from = "saved copy" }
                if (result == null) { from = "download"; result = fetchNow(app, f) }
                list = result?.let { trimmed(it) }          // done here, not on the main thread
                // A saved copy so old that everything in it is over is no guide at all: get today's now.
                if (from == "saved copy" && list.isNullOrEmpty()) fetchNow(app, f)?.let { from = "download"; result = it; list = trimmed(it) }
                if (result != null) { memory = result; shown = list; shownAt = System.currentTimeMillis() }
            } catch (t: Throwable) { from = "failed: ${t.javaClass.simpleName}" }
            val ms = Perf.now() - t0
            main.post {
                Perf.record("TV guide ($from): $ms ms")
                val all = synchronized(waiting) { waiting.toList().also { waiting.clear() } }
                all.forEach { it(list) }
            }
            refreshIfStale(app)
        }.start()
    }

    private fun isFresh(f: File) = f.exists() && System.currentTimeMillis() - f.lastModified() < MAX_AGE

    /** If our copy is old, fetch a newer one in the background for next time. */
    private fun refreshIfStale(app: Context) {
        if (loading || isFresh(cacheFile(app))) return
        Thread {
            val fresh = fetchNow(app, cacheFile(app))
            if (fresh != null) { memory = fresh; shown = trimmed(fresh); shownAt = System.currentTimeMillis() }
        }.start()
    }

    private fun fetchNow(app: Context, f: File): List<Channel>? {
        if (loading) return if (f.exists()) readCache(f) else null
        loading = true
        return try {
            val custom = customUrl(app)
            val r = if (custom != null) downloadXml(custom, custom = true) else download()
            writeCache(f, r)
            r
        } catch (e: Exception) {
            if (f.exists()) readCache(f) else null
        } finally { loading = false }
    }

    /** For the speed test: how long reading the saved guide takes. */
    fun benchmarkDisk(c: Context): String {
        val f = cacheFile(c.applicationContext)
        if (!f.exists()) return "no guide saved yet"
        val t0 = Perf.now()
        val list = readCache(f) ?: return "couldn't read it"
        return "${list.size} channels, read in ${Perf.now() - t0} ms"
    }

    /** Drop finished programmes and channels with nothing left. */
    private fun trimmed(list: List<Channel>): List<Channel> {
        val now = System.currentTimeMillis()
        return dedupeRegions(list).map { it.copy(programmes = it.programmes.filter { p -> p.stop > now }) }.filter { it.programmes.isNotEmpty() }
    }

    // ---------- Download + parse ----------

    private fun download(): List<Channel> {
        // Fast path: the small pre-built file; fall back to the full XML.
        try {
            val json = JSONObject(Net.get(SMALL_URL, timeoutMs = 30_000))
            val arr = json.getJSONArray("channels")
            val list = parseJsonChannels(arr)
            if (list.isNotEmpty()) return order(dedupeRegions(list.filter { !isRadio(it.id, it.name) }.map { it.copy(name = cleanName(it.name)) }))
        } catch (e: Exception) {}
        return downloadXml()
    }

    private fun parseJsonChannels(arr: JSONArray): List<Channel> = (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        val ps = o.getJSONArray("p")
        Channel(o.getString("id"), o.getString("name"), o.optString("logo").takeIf { it.isNotBlank() && it != "null" },
            (0 until ps.length()).map { j ->
                val p = ps.getJSONObject(j)
                Programme(p.optString("t"), p.optString("d"), p.getLong("s"), p.getLong("e"),
                    p.optString("i").takeIf { it.isNotBlank() && it != "null" }, p.optString("n"))
            })
    }

    private fun downloadXml(url: String = EPG_URL, custom: Boolean = false): List<Channel> {
        var current = URL(url)
        // Follow redirects ourselves (including http <-> https, which Android won't).
        repeat(5) {
            val conn = current.openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 90_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", Net.USER_AGENT)
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    current = URL(current, conn.getHeaderField("Location") ?: throw java.io.IOException("Bad redirect"))
                    return@repeat
                }
                if (code !in 200..299) throw java.io.IOException("HTTP $code")
                // Guides are often gzipped (.xml.gz): spot it from the first two bytes.
                val raw = java.io.BufferedInputStream(conn.inputStream, 64 * 1024)
                raw.mark(4)
                val gz = raw.read() == 0x1f && raw.read() == 0x8b
                raw.reset()
                val input = if (gz) java.util.zip.GZIPInputStream(raw, 64 * 1024) else raw
                return parse(input, custom)
            } finally { conn.disconnect() }
        }
        throw java.io.IOException("Too many redirects")
    }

    private fun parse(input: java.io.InputStream, custom: Boolean = false): List<Channel> {
        val now = System.currentTimeMillis()
        val from = now - 30 * 60_000L
        // A provider's own guide usually has several days - keep a week so series recording
        // can see future episodes. The free Freeview guide is short, so this just keeps what there is.
        val to = now + (if (custom) 7 * 24 else 14) * 3600_000L
        val fmt = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        val names = LinkedHashMap<String, Pair<String, String?>>()
        val progs = HashMap<String, MutableList<Programme>>()

        val xp = Xml.newPullParser()
        xp.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        xp.setInput(input.buffered(), null)
        var ev = xp.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (xp.name) {
                    "channel" -> {
                        val id = xp.getAttributeValue(null, "id")
                        var name = id; var logo: String? = null
                        while (true) {
                            val e = xp.next()
                            if (e == XmlPullParser.END_DOCUMENT || (e == XmlPullParser.END_TAG && xp.name == "channel")) break
                            if (e != XmlPullParser.START_TAG) continue
                            when (xp.name) {
                                "display-name" -> name = xp.nextText().trim()
                                "icon" -> logo = xp.getAttributeValue(null, "src")
                            }
                        }
                        names[id] = name to logo
                    }
                    "programme" -> {
                        val ch = xp.getAttributeValue(null, "channel")
                        val start = try { fmt.parse(xp.getAttributeValue(null, "start"))!!.time } catch (e: Exception) { 0L }
                        val stop = try { fmt.parse(xp.getAttributeValue(null, "stop"))!!.time } catch (e: Exception) { 0L }
                        val keep = stop > from && start < to && !isRadio(ch, names[ch]?.first)
                        var title = ""; var desc = ""; var image: String? = null; var ep = ""
                        while (true) {
                            val e = xp.next()
                            if (e == XmlPullParser.END_DOCUMENT || (e == XmlPullParser.END_TAG && xp.name == "programme")) break
                            if (!keep || e != XmlPullParser.START_TAG) continue
                            when (xp.name) {
                                "title" -> title = xp.nextText().trim()
                                "desc" -> desc = xp.nextText().trim()
                                "icon" -> image = xp.getAttributeValue(null, "src")
                                "episode-num" -> if (xp.getAttributeValue(null, "system") == "onscreen") ep = xp.nextText().trim()
                            }
                        }
                        if (keep && title.isNotBlank()) progs.getOrPut(ch) { mutableListOf() } += Programme(title, if (start > now + 16 * 3600_000L) "" else desc, start, stop, if (start > now + 16 * 3600_000L) null else image, ep)
                    }
                }
            }
            ev = xp.next()
        }
        val channels = names.mapNotNull { (id, nl) ->
            val p = progs[id]?.sortedBy { it.start }?.take(600) ?: return@mapNotNull null
            if (isRadio(id, nl.first)) null else Channel(id, if (custom) nl.first.replace("&amp;", "&").trim() else cleanName(nl.first), nl.second, p)
        }
        // Your own guide: keep its channel names and order exactly, like TiviMate.
        return if (custom) channels else order(dedupeRegions(channels))
    }

    private val TALK = Regex("(?i)\\btalk ?(sport|radio)|\\bLBC\\b|\\b2FM\\b")
    internal fun isRadio(id: String?, name: String?) = name != null && TALK.containsMatchIn(name) ||
        id?.startsWith("BBCR") == true || name?.contains("Radio", true) == true ||
            name?.contains("Asian Network", true) == true || name?.contains(" FM", false) == true

    private fun cleanName(n: String) = n.replace("&amp;", "&").removeSuffix(" HD").trim()

    /** Main channels first, in Freeview order. */
    private fun order(list: List<Channel>): List<Channel> {
        val top = listOf("BBC One", "BBC Two", "ITV1", "ITV 1", "Channel 4", "5", "ITV2", "BBC Three", "BBC Four", "E4", "More4", "Film4",
            "ITV3", "ITV4", "Dave", "Drama", "5USA", "5 USA", "Yesterday", "Quest", "Really", "BBC News", "Sky News", "GB News", "CBBC", "CBeebies")
        fun rank(c: Channel): Int {
            val i = top.indexOfFirst { c.name.equals(it, true) }
            return if (i >= 0) i else 1000 + (if (c.name.contains("+1")) 500 else 0)
        }
        return list.sortedWith(compareBy({ rank(it) }, { it.name }))
    }

    // ---------- Cache ----------

    // Saved as a compact binary file (about 10x quicker to read than JSON on a Chromecast);
    // an older JSON copy is still understood and gets rewritten on the next refresh.
    private const val MAGIC = 0x47444532

    private fun writeCache(f: File, list: List<Channel>) {
        val keepFrom = System.currentTimeMillis() - 3_600_000L
        val keepTo = System.currentTimeMillis() + 30 * 3_600_000L      // tonight and tomorrow is plenty; more just makes the file slow to read
        java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(f), 64 * 1024)).use { o ->
            o.writeInt(MAGIC)
            o.writeInt(list.size)
            for (c in list) {
                o.writeUTF(c.id); o.writeUTF(c.name); o.writeUTF(c.logo ?: "")
                val ps = c.programmes.filter { it.stop > keepFrom && it.start < keepTo }
                o.writeInt(ps.size)
                for (p in ps) {
                    o.writeUTF(p.title.take(300)); o.writeUTF(p.desc.take(400)); o.writeLong(p.start); o.writeLong(p.stop)
                    o.writeUTF(p.image ?: ""); o.writeUTF(p.episode.take(100))
                }
            }
        }
    }

    private fun readCache(f: File): List<Channel>? = try {
        java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(f), 64 * 1024)).use { i ->
            if (i.readInt() != MAGIC) throw java.io.IOException("old format")
            List(i.readInt()) {
                val id = i.readUTF(); val name = i.readUTF(); val logo = i.readUTF().ifEmpty { null }
                Channel(id, name, logo, List(i.readInt()) {
                    Programme(i.readUTF(), i.readUTF(), i.readLong(), i.readLong(), i.readUTF().ifEmpty { null }, i.readUTF())
                })
            }
        }
    } catch (e: Exception) {
        try {
            val old = parseJsonChannels(JSONArray(f.readText()))
            Thread { try { writeCache(f, old) } catch (e3: Exception) {} }.start()   // convert once; the next read is fast
            old
        } catch (e2: Exception) { null }
    }

    // ---------- Watching ----------

    /** The broadcaster's own app for a channel, if it has one installed. */
    fun broadcasterApp(c: Context, channel: Channel): Pair<String, String>? {
        val n = channel.name.lowercase()
        val options = when {
            n.startsWith("bbc") || n.startsWith("cbbc") || n.startsWith("cbeebies") -> listOf("uk.co.bbc.iplayer" to "BBC iPlayer")
            n.startsWith("itv") || n.startsWith("stv") || n.startsWith("utv") -> listOf("air.ITVMobilePlayer" to "ITVX", "com.itv.loki" to "ITVX", "com.stv.android.player" to "STV Player")
            n.startsWith("channel 4") || n in listOf("e4", "more4", "film4", "4seven") || n.startsWith("e4") || n.startsWith("more4") || n.startsWith("film4") ->
                listOf("com.channel4.ondemand" to "Channel 4")
            n == "5" || n.startsWith("5") -> listOf("com.channel5.my5" to "My5", "com.channel5.androidtv" to "My5")
            n.startsWith("dave") || n.startsWith("drama") || n.startsWith("yesterday") -> listOf("uk.co.uktv.dave" to "U")
            else -> emptyList()
        }
        return options.firstOrNull { (pkg, _) -> launchIntent(c, pkg) != null }
    }

    /** The guide already in memory, if any. */
    fun cached(): List<Channel>? = shown ?: memory

    private val matchCache = java.util.concurrent.ConcurrentHashMap<String, Any>()
    @Volatile private var cacheList: Any? = null

    @Volatile private var normIndex: List<Pair<String, Channel>> = emptyList()

    /** The guide's entry for a provider channel name ("BBC ONE UHD" -> BBC One), or null. */
    fun guideFor(providerName: String): Channel? {
        val list = shown ?: memory ?: return null
        if (cacheList !== list) {
            matchCache.clear(); cacheList = list
            normIndex = list.map { TextMatch.normalise(it.name) to it }.filter { it.first.isNotEmpty() }   // normalised once, not per lookup
        }
        (matchCache[providerName])?.let { return it as? Channel }
        val k = TextMatch.normalise(providerName)
        val idx = normIndex
        val ch = idx.firstOrNull { it.first == k }?.second ?: idx.firstOrNull { TextMatch.matches(k, it.first) }?.second
        matchCache[providerName] = ch ?: Unit
        return ch
    }

    /** "Now  ·  Next: …" for a channel (by its provider name), from the guide already in memory. */
    /** The guide's channel for a provider channel name (from what's already loaded), or null. */
    fun channelFor(providerName: String): Channel? {
        val list = shown ?: memory ?: return null
        val k = TextMatch.normalise(providerName)
        return list.firstOrNull { TextMatch.normalise(it.name) == k }
            ?: list.firstOrNull { TextMatch.normalise(it.name).let { n -> n.isNotEmpty() && TextMatch.matches(k, n) } }
    }

    fun nowNext(c: Context, providerName: String): String? {
        val list = shown ?: memory ?: return null
        val k = TextMatch.normalise(providerName)
        val ch = list.firstOrNull { TextMatch.normalise(it.name) == k }
            ?: list.firstOrNull { TextMatch.normalise(it.name).let { n -> n.isNotEmpty() && TextMatch.matches(k, n) } } ?: return null
        val now = ch.now() ?: return null
        val next = ch.upcoming().firstOrNull { it.start >= now.stop }
        return listOfNotNull(now.title, next?.let { "Next: ${it.title}" }).joinToString("  ·  ")
    }

    fun hasTiviMate(c: Context) = launchIntent(c, TIVIMATE) != null

    private val ACRONYMS = setOf("BBC", "ITV", "HD", "FHD", "UHD", "4K", "E4", "US", "UK", "CNN", "TNT", "BT", "MTV", "TLC", "QVC", "CBBC", "S4C", "RTE", "TG4", "GB", "ID",
        "PBS", "AMC", "NBC", "CBS", "ABC", "TCM", "TV", "UTV", "STV", "ITVX", "FX", "DMAX", "W", "U", "5USA", "NHK", "RT", "CNBC", "EWTN", "ESPN", "F1", "TWO", "USA", "5STAR", "5ACTION", "ITV1", "ITV2", "ITV3", "ITV4")
    /** A channel name as people write it: "BBC ONE" -> "BBC One", "BBC Four (7PM START)" -> "BBC Four". */
    fun pretty(name: String): String {
        val n = name.replace(Regex("""\s*\([^)]*\)"""), "").replace(Regex("""^(UK|EN|GB)\s*[:|]\s*""", RegexOption.IGNORE_CASE), "").trim()
        return n.split(" ").joinToString(" ") { w ->
            if (w.uppercase() in ACRONYMS && w.uppercase() != "TWO") w.uppercase()
            else if (w.length > 1 && w == w.uppercase() && w.any { it.isLetter() }) w.lowercase().replaceFirstChar { it.uppercase() }
            else w
        }.ifBlank { name }
    }

    /** Opens TiviMate (it resumes on the last channel you watched). */
    fun openTiviMate(activity: Activity, channel: Channel?, then: ((Boolean) -> Unit)? = null) {
        // Signed in to the provider: play the channel straight away in the app's own player.
        if (channel != null && then == null && Xtream.isSetUp(activity)) {
            val app = activity.applicationContext
            Thread {
                val hit = try { Xtream.findLive(app, channel.name) } catch (e: Exception) { null }
                activity.runOnUiThread {
                    if (activity.isDestroyed) return@runOnUiThread
                    if (hit != null) {
                        PlayerActivity.play(activity, Xtream.liveUrl(app, hit.id), channel.name, live = true,
                            subtitle = channel.now()?.title, eyebrow = "LIVE", alt = Xtream.liveUrl(app, hit.id, hls = true), liveId = hit.id, liveCat = hit.category)
                    } else openViaTiviMate(activity, channel, null)
                }
            }.start()
            return
        }
        openViaTiviMate(activity, channel, then)
    }

    private fun openViaTiviMate(activity: Activity, channel: Channel?, then: ((Boolean) -> Unit)?) {
        val intent = launchIntent(activity, TIVIMATE)
        if (intent == null) {
            GlassUi.toast(activity, "TiviMate isn’t installed")
            return
        }
        try {
            // Once the picker knows the channel list, resume TiviMate (fast) - it restarts it only
            // if TiviMate comes back on another screen. The first time, start it fresh on live TV.
            // Cover the screen first, so TiviMate's guide is never seen.
            if (channel != null && TiviTuner.canTune()) TiviTuner.showCover(channel.name)
            val fresh = channel != null && !TiviTuner.hasLearned(activity)
            val flags = if (fresh) Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK else Intent.FLAG_ACTIVITY_NEW_TASK
            activity.startActivity(Intent(intent).addFlags(flags))
        } catch (e: Exception) { GlassUi.toast(activity, "TiviMate couldn’t be opened"); return }
        if (channel == null) return
        TiviTuner.returnToGuide = true
        val app = activity.applicationContext
        // A system toast, so it shows on top of TiviMate.
        fun say(t: String) = android.widget.Toast.makeText(app, t, android.widget.Toast.LENGTH_LONG).show()
        if (TiviTuner.canTune()) {
            val restart = {
                try { app.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) } catch (e: Exception) {}
            }
            TiviTuner.tune(channel.name, restart) { ok ->
                if (!ok) say("Couldn’t find ${channel.name} on Dodgy Box - choose it from the list")
                then?.invoke(ok)
            }
        } else {
            say("Choose ${channel.name} on Dodgy Box")
        }
    }

    fun openApp(activity: Activity, pkg: String) {
        val intent = launchIntent(activity, pkg) ?: return
        try { activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) {}
    }

    fun launchIntent(c: Context, pkg: String): Intent? =
        c.packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: c.packageManager.getLaunchIntentForPackage(pkg)
}

/** BBC One, ITV1 etc. come in many regional versions: keep one of each (London if there). */
internal fun dedupeRegions(list: List<LiveGuide.Channel>): List<LiveGuide.Channel> {
    val families = listOf("BBC One", "BBC Two", "ITV1", "ITV 1", "Channel 4", "STV", "UTV")
    val seen = HashMap<String, LiveGuide.Channel>()
    val out = mutableListOf<LiveGuide.Channel>()
    for (ch in list) {
        val fam = families.firstOrNull { ch.name.startsWith(it) && !ch.name.contains("+1") }
        if (fam == null) { out += ch; continue }
        val existing = seen[fam]
        if (existing == null) { seen[fam] = ch; out += ch }
        else if (ch.name.contains("London") && !existing.name.contains("London")) {
            out[out.indexOf(existing)] = ch.copy(name = fam); seen[fam] = ch
        }
    }
    return out.map { ch -> families.firstOrNull { ch.name.startsWith(it) && !ch.name.contains("+1") }?.let { ch.copy(name = it) } ?: ch }
}
