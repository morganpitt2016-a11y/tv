package com.morgan.minimallauncher

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Your TV provider's own line-up, through its Xtream Codes login (the same login
 * TiviMate uses). The login is typed on the TV and kept only on the TV.
 * Lists are cached on the TV for half a day; nothing is sent anywhere but the provider.
 */
object Xtream {

    data class Live(val id: Int, val num: Int, val name: String, val icon: String?, val category: String)
    data class Vod(val id: Int, val name: String, val ext: String, val icon: String?, val category: String)
    data class Series(val id: Int, val name: String, val cover: String?, val category: String)
    data class Episode(val id: String, val season: Int, val number: Int, val title: String, val ext: String,
                       val image: String? = null, val plot: String = "", val minutes: Int = 0)

    // ---------- Login ----------

    fun server(c: Context) = Prefs.string(c, "xt_server")?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() }?.let {
        if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it"
    }
    private fun user(c: Context) = Prefs.string(c, "xt_user")?.trim().orEmpty()
    private fun pass(c: Context) = Prefs.string(c, "xt_pass")?.trim().orEmpty()

    fun isSetUp(c: Context) = server(c) != null && user(c).isNotEmpty() && pass(c).isNotEmpty()

    fun save(c: Context, server: String, user: String, pass: String) {
        Prefs.setString(c, "xt_server", server.trim())
        Prefs.setString(c, "xt_user", user.trim())
        Prefs.setString(c, "xt_pass", pass.trim())
        clearCache(c)
    }

    /**
     * Many providers use the same server, username and password in the guide (XMLTV) link as for streaming.
     * With the owner's say-so, try signing in with the ones in the saved guide link, entirely on this TV.
     * Returns a status line (never the details themselves), or throws with the reason.
     */
    fun signInFromGuideLink(c: Context): String {
        val link = LiveGuide.customUrl(c) ?: throw Exception("No guide link is saved on this TV")
        val uri = android.net.Uri.parse(link)
        val user = uri.getQueryParameter("username") ?: throw Exception("The guide link has no username in it")
        val pass = uri.getQueryParameter("password") ?: throw Exception("The guide link has no password in it")
        val host = uri.host ?: throw Exception("The guide link has no server in it")
        val server = (uri.scheme ?: "http") + "://" + host + (if (uri.port > 0) ":${uri.port}" else "")
        val before = Triple(Prefs.string(c, "xt_server"), Prefs.string(c, "xt_user"), Prefs.string(c, "xt_pass"))
        save(c, server, user, pass)
        return try { check(c) } catch (e: Exception) {
            Prefs.setString(c, "xt_server", before.first); Prefs.setString(c, "xt_user", before.second); Prefs.setString(c, "xt_pass", before.third)
            clearCache(c)
            throw e
        }
    }

    /** A quiet reminder when the subscription is about to run out (at most once a day). */
    fun expiryNotice(activity: android.app.Activity) {
        if (!isSetUp(activity)) return
        val app = activity.applicationContext
        val today = (System.currentTimeMillis() / 86_400_000L).toString()
        // Ask the provider again (it may have been renewed) - at most every 15 minutes; the reminder itself shows once a day.
        val now = System.currentTimeMillis()
        if (now - lastStatusCheck < 15 * 60_000L) return
        lastStatusCheck = now
        Thread {
            try { check(app) } catch (e: Exception) { return@Thread }
            if (Prefs.string(app, "xt_notice_day") == today) return@Thread
            val exp = Prefs.string(app, "xt_exp")?.toLongOrNull() ?: return@Thread
            val days = ((exp - System.currentTimeMillis()) / 86_400_000L).toInt()
            if (days <= 7) {
                Prefs.setString(app, "xt_notice_day", today)
                activity.runOnUiThread {
                    if (!activity.isDestroyed) GlassUi.toast(activity, when {
                        days < 0 -> "Your Dodgy Box subscription has ended - ask your seller to renew it"
                        days == 0 -> "Your Dodgy Box subscription ends today"
                        days == 1 -> "Your Dodgy Box subscription ends tomorrow"
                        else -> "Your Dodgy Box subscription ends in $days days"
                    })
                }
            }
        }.start()
    }

    // ---------- Subscription ended ----------

    @Volatile private var lastStatusCheck = 0L

    /** Shown as expired? Ask the provider now (renewals show straight away), then [done] on the main thread with the answer. */
    fun recheckIfExpired(c: Context, done: (stillExpired: Boolean) -> Unit) {
        if (!isExpired(c)) return
        val app = c.applicationContext
        Thread {
            try { check(app) } catch (e: Exception) {}
            val still = isExpired(app)
            android.os.Handler(android.os.Looper.getMainLooper()).post { done(still) }
        }.start()
    }

    /** True once the subscription has run out (by its end date, or the provider saying so). */
    fun isExpired(c: Context): Boolean {
        if (!isSetUp(c)) return false
        if (Prefs.string(c, "xt_status")?.equals("Expired", true) == true) return true
        val exp = Prefs.string(c, "xt_exp")?.toLongOrNull() ?: return false
        return exp in 1 until System.currentTimeMillis()
    }

    fun expiredOn(c: Context): String? = Prefs.string(c, "xt_exp")?.toLongOrNull()?.let {
        java.text.SimpleDateFormat("EEEE d MMMM", java.util.Locale.UK).format(java.util.Date(it))
    }

    /** The message shown instead of playing. "Check again" asks the provider, in case it's been renewed. */
    fun showExpired(activity: android.app.Activity, then: (() -> Unit)? = null) {
        val app = activity.applicationContext
        val on = expiredOn(app)?.let { " on $it" }.orEmpty()
        GlassDialog(activity).title("Dodgy Box Subscription Expired")
            .message("The Dodgy Box subscription ran out$on, so films, shows and live channels from Dodgy Box can’t play.\n\nRenew it with your seller - it works again straight away.")
            .button("OK", GlassDialog.Style.BOLD)
            .button("Check Again") {
                GlassUi.toast(activity, "Checking with Dodgy Box…")
                Thread {
                    val ok = try { check(app); !isExpired(app) } catch (e: Exception) { false }
                    activity.runOnUiThread {
                        if (activity.isDestroyed) return@runOnUiThread
                        if (ok) { GlassUi.toast(activity, "Renewed - Dodgy Box is back"); then?.invoke() }
                        else GlassUi.toast(activity, "Still expired - renew it with your seller")
                    }
                }.start()
            }.show()
    }

    fun signOut(c: Context) {
        listOf("xt_server", "xt_user", "xt_pass").forEach { Prefs.setString(c, it, null) }
        clearCache(c)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---------- Being gentle with the provider ----------
    // Too many requests at once and the provider shuts the door for a while (it answers "HTTP 466").
    // So: at most two at a time, a short gap between them, and a pause if it complains.
    private val gate = java.util.concurrent.Semaphore(2, true)
    private val spacing = Object()
    @Volatile private var lastAt = 0L
    @Volatile private var coolUntil = 0L

    private fun busy(e: Exception) = e.message.orEmpty().let { it.contains("HTTP 466") || it.contains("HTTP 429") || it.contains("HTTP 503") }

    fun <T> gated(block: () -> T): T {
        var attempt = 0
        while (true) {
            val wait = coolUntil - System.currentTimeMillis()
            if (wait > 0) Thread.sleep(minOf(wait, 8_000L))
            gate.acquire()
            try {
                synchronized(spacing) {
                    val gap = lastAt + 250 - System.currentTimeMillis()
                    if (gap > 0) Thread.sleep(gap)
                    lastAt = System.currentTimeMillis()
                }
                return block()
            } catch (e: Exception) {
                if (!busy(e) || attempt >= 2) throw e
                attempt++
                coolUntil = System.currentTimeMillis() + 3_000L * attempt
            } finally { gate.release() }
        }
    }

    /** Some providers turn away anything that doesn't look like a video player, so ask as one. */
    val PLAYER_AGENT = "MinimalLauncher/1.0 (Linux;Android ${android.os.Build.VERSION.RELEASE}) AndroidXMedia3/1.3.1"

    private fun apiGet(c: Context, action: String? = null, extra: String = "", timeoutMs: Int = 15_000): String = gated {
        val vpn = vpnOn(c)
        try {
            Net.get(api(c, action, extra), mapOf("User-Agent" to PLAYER_AGENT), timeoutMs = timeoutMs)
                .also { if (!vpn) Prefs.setBool(c, "xt_needs_vpn", false) }          // works without one here
                .also { r -> if (action != null && r.trimStart().startsWith("[") && r.length > 2 && isExpired(c)) {
                    // The provider is handing out lists again, so it's been renewed: forget the old end date until the next check.
                    Prefs.setString(c, "xt_status", "Active"); Prefs.setString(c, "xt_exp", null)
                } }
        } catch (e: Exception) {
            if (!vpn && e.message.orEmpty().contains("HTTP 466")) Prefs.setBool(c, "xt_needs_vpn", true)   // turned away without it
            throw e
        }
    }

    fun apiForDiag(c: Context, action: String) = api(c, action)

    private fun api(c: Context, action: String? = null, extra: String = ""): String =
        "${server(c)}/player_api.php?username=${enc(user(c))}&password=${enc(pass(c))}" +
            (action?.let { "&action=$it" } ?: "") + extra

    /** Checks the login. Returns a short status ("Active until 3 Mar 2027") or throws with the reason. */
    fun check(c: Context): String {
        val o = org.json.JSONObject(apiGet(c))
        val info = o.optJSONObject("user_info") ?: throw Exception("The server didn’t accept the login")
        if (info.optInt("auth", 1) == 0) throw Exception("Wrong username or password")
        val status = info.optString("status", "Active")
        Prefs.setString(c, "xt_status", status)
        val exp = info.optString("exp_date").toLongOrNull()
        if (exp != null) Prefs.setString(c, "xt_exp", (exp * 1000).toString())
        val until = exp?.let { " until " + java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.UK).format(java.util.Date(it * 1000)) }.orEmpty()
        return status + until
    }

    // ---------- Stream links ----------

    // ---------- Getting a stream ready before it's played ----------

    private val resolvedUrls = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /**
     * Follows Dodgy Box's redirect for a film or episode now (in the background) and remembers where it leads for a
     * minute, so pressing play goes straight to the video server instead of waiting on that hop.
     */
    fun preResolve(url: String) {
        if (!url.startsWith("http")) return
        resolvedUrls[url]?.let { if (System.currentTimeMillis() - it.second < 50_000L) return }
        Thread {
            try {
                var u = url
                for (hop in 0 until 4) {
                    val conn = URL(u).openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 6_000; conn.readTimeout = 6_000
                    conn.setRequestProperty("User-Agent", PLAYER_AGENT)
                    conn.setRequestProperty("Range", "bytes=0-0")
                    val code = conn.responseCode
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (code in 300..399 && loc != null) { u = URL(URL(u), loc).toString(); continue }
                    if (code in 200..299 && u != url) resolvedUrls[url] = u to System.currentTimeMillis()
                    break
                }
            } catch (_: Exception) {}
        }.start()
    }

    /** Where [url] leads, if it was looked up in the last minute. */
    fun resolved(url: String): String? = resolvedUrls[url]?.takeIf { System.currentTimeMillis() - it.second < 60_000L }?.first

    /** Catch-up ("Start Over") for providers that keep an archive: [start] in ms, [minutes] long. */
    fun archiveUrl(c: Context, id: Int, start: Long, minutes: Int): String {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm", java.util.Locale.US)
        return "${server(c)}/timeshift/${enc(user(c))}/${enc(pass(c))}/$minutes/${f.format(java.util.Date(start))}/$id.ts"
    }

    fun liveUrl(c: Context, id: Int, hls: Boolean = false) = "${server(c)}/live/${enc(user(c))}/${enc(pass(c))}/$id.${if (hls) "m3u8" else "ts"}"
    fun vodUrl(c: Context, v: Vod) = "${server(c)}/movie/${enc(user(c))}/${enc(pass(c))}/${v.id}.${v.ext}"
    fun episodeUrl(c: Context, e: Episode) = "${server(c)}/series/${enc(user(c))}/${enc(pass(c))}/${e.id}.${e.ext}"

    private val SAVED = Regex("^(https?://[^/]+)/(movie|series)/[^/]+/[^/]+/(\\d+\\.\\w+)$")

    /** A saved film or episode's address with today's login in it (the login can change after it was saved). */
    fun current(c: Context, url: String): String {
        val (host, kind, file) = SAVED.find(url)?.destructured ?: return url
        val now = server(c) ?: return url
        return if (!isSetUp(c) || !host.equals(now, true)) url else "$now/$kind/${enc(user(c))}/${enc(pass(c))}/$file"
    }

    // ---------- Lists (blocking; call off the main thread) ----------

    /** One of the big lists, kept in memory and fetched again quietly once it's two hours old (this app is the home screen: it runs for weeks). */
    private class Shelf<T>(val name: String) {
        @Volatile var list: List<T>? = null
        @Volatile var at = 0L
        @Volatile var renewing = false
    }
    private const val KEEP_MS = 2 * 3600_000L
    private val liveShelf = Shelf<Live>("get_live_streams")
    private val vodShelf = Shelf<Vod>("get_vod_streams")
    private val seriesShelf = Shelf<Series>("get_series")
    /** Goes up when the account changes, so a list still on its way for the old one is thrown away. */
    @Volatile private var account = 0

    private fun <T> keep(c: Context, s: Shelf<T>, load: (Boolean) -> List<T>): List<T> {
        val app = c.applicationContext
        s.list?.let { l ->
            if (System.currentTimeMillis() - s.at > KEEP_MS && !s.renewing && !PlayerActivity.watching)
                Thread({ renew(s, load) }, "dodgy-list").apply { priority = Thread.MIN_PRIORITY }.start()
            return l
        }
        // One download, however many ask at once.
        return synchronized(s) {
            s.list ?: load(false).also { l -> if (l.isNotEmpty()) { s.at = File(dir(app), "${s.name}.bin").lastModified(); s.list = l } }
        }
    }

    private fun <T> renew(s: Shelf<T>, load: (Boolean) -> List<T>) {
        synchronized(s) { if (s.renewing) return; s.renewing = true }
        val was = account
        try {
            val l = load(true)
            if (l.isNotEmpty() && was == account) { s.list = l; s.at = System.currentTimeMillis() }
        } catch (e: Exception) {
            if (was == account) s.at = System.currentTimeMillis() - KEEP_MS + 20 * 60_000L           // no answer: again in twenty minutes
        } finally { s.renewing = false }
    }

    /** The hourly look for new films, shows and channels: waits for them, and has the indexes ready too. Off the main thread. */
    fun refreshLists(c: Context) {
        if (!isSetUp(c)) return
        val app = c.applicationContext
        val now = System.currentTimeMillis()
        if (vodShelf.list != null && now - vodShelf.at > KEEP_MS) renew(vodShelf) { loadVod(app, it) }
        if (seriesShelf.list != null && now - seriesShelf.at > KEEP_MS) renew(seriesShelf) { loadSeries(app, it) }
        if (liveShelf.list != null && now - liveShelf.at > KEEP_MS) renew(liveShelf) { loadLive(app, it) }
        vodByKey(app); seriesByKey(app)
    }

    private fun dir(c: Context) = File(c.cacheDir, "xtream").apply { mkdirs() }

    /** Load the lists in the background so the first film or channel doesn't wait for a big download. */
    fun warm(c: Context) {
        if (!isSetUp(c)) return
        val app = c.applicationContext
        Thread {
            // The UK channel groups first (small, and what the TV Guide opens on), several at once.
            try {
                val cats = liveCategories(app)
                val ids = cats.filter { it.value.trim().startsWith("UK", true) }.keys.toList()
                val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
                ids.forEach { id -> pool.execute { try { liveInCategory(app, id) } catch (e: Exception) {} } }
                pool.shutdown(); pool.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS)
            } catch (e: Exception) {}
            try { vod(app) } catch (e: Exception) {}
            try { series(app) } catch (e: Exception) {}
            try { live(app) } catch (e: Exception) {}
        }.start()
    }

    fun clearCache(c: Context) {
        account++
        liveShelf.list = null; vodShelf.list = null; seriesShelf.list = null
        catMem = null; vodCatMem = null; seriesCatMem = null
        liveCatMem.clear(); episodeMem.clear(); infoMem.clear(); tmdbCache.clear(); spareCopies.clear()
        vodIndex = null; seriesIndex = null
        dir(c).listFiles()?.forEach { it.delete() }
    }

    private const val MAGIC = 0x58544931

    /**
     * Provider lists can be huge (a hundred thousand films), so the first read downloads and parses the JSON
     * once and keeps a compact binary copy; every later start reads that in a fraction of the time, and an
     * old copy is refreshed quietly in the background.
     */
    private fun <T> list(
        c: Context, action: String, enc: (java.io.DataOutputStream, T) -> Unit, dec: (java.io.DataInputStream) -> T,
        extra: String = "", cacheName: String = action, kept: Boolean = false, force: Boolean = false, parse: (JsonReader) -> T?,
    ): List<T> {
        val was = account
        val bin = File(dir(c), "$cacheName.bin")
        fun write(items: List<T>) {
            if (items.isEmpty() || was != account) return
            val tmp = File(bin.path + ".part")
            java.io.DataOutputStream(java.io.BufferedOutputStream(tmp.outputStream(), 64 * 1024)).use { o ->
                o.writeInt(MAGIC); o.writeInt(items.size); items.forEach { enc(o, it) }
            }
            tmp.renameTo(bin)
        }
        if (!force && bin.exists()) {
            val items = try {
                java.io.DataInputStream(java.io.BufferedInputStream(bin.inputStream(), 64 * 1024)).use { i ->
                    if (i.readInt() != MAGIC) throw java.io.IOException("format")
                    List(i.readInt()) { dec(i) }
                }
            } catch (e: Exception) { bin.delete(); null }
            if (!items.isNullOrEmpty()) {
                if (!kept && System.currentTimeMillis() - bin.lastModified() > KEEP_MS) {
                    bin.setLastModified(System.currentTimeMillis())      // one refresh at a time
                    Thread { try { write(listJson(c, action, extra, cacheName, parse, force = true)) } catch (e: Exception) {} }.start()
                }
                return items
            }
        }
        return listJson(c, action, extra, cacheName, parse, force).also { write(it) }
    }

    private fun <T> listJson(c: Context, action: String, extra: String, cacheName: String, parse: (JsonReader) -> T?, force: Boolean): List<T> {
        val f = File(dir(c), "$cacheName.json")
        if (force || !f.exists() || System.currentTimeMillis() - f.lastModified() > 2 * 3600_000L) {
            val tmp = File(dir(c), "$cacheName.tmp")
            gated {
                val conn = URL(api(c, action, extra)).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000; conn.readTimeout = 60_000
                conn.setRequestProperty("User-Agent", PLAYER_AGENT)
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) throw java.io.IOException("HTTP $code")
                    conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                } finally { conn.disconnect() }
            }
            tmp.renameTo(f)
        }
        val out = ArrayList<T>()
        JsonReader(InputStreamReader(f.inputStream(), Charsets.UTF_8)).use { r ->
            if (r.peek() != JsonToken.BEGIN_ARRAY) { f.delete(); return out }
            r.beginArray()
            while (r.hasNext()) parse(r)?.let { out += it }
            r.endArray()
        }
        if (out.isEmpty()) f.delete()   // an empty answer is probably an error - ask again next time
        f.delete()                      // the binary copy replaces it; keeps the cache small
        return out
    }

    /** Reads one JSON object as a flat map of its simple values. */
    private fun obj(r: JsonReader): Map<String, String> {
        val m = HashMap<String, String>()
        r.beginObject()
        while (r.hasNext()) {
            val k = r.nextName()
            when (r.peek()) {
                JsonToken.STRING -> m[k] = r.nextString()
                JsonToken.NUMBER -> m[k] = r.nextString()
                JsonToken.BOOLEAN -> m[k] = r.nextBoolean().toString()
                else -> r.skipValue()
            }
        }
        r.endObject()
        return m
    }

    private fun icon(s: String?) = s?.takeIf { it.startsWith("http") }

    @Volatile private var catMem: Map<String, String>? = null

    /** Channel group names ("UK ~ Entertainment") by category id. */
    fun liveCategories(c: Context): Map<String, String> = catMem ?: try {
        val a = org.json.JSONArray(apiGet(c, "get_live_categories"))
        (0 until a.length()).associate { val o = a.getJSONObject(it); o.optString("category_id") to o.optString("category_name") }
    } catch (e: Exception) { emptyMap() }.also { if (it.isNotEmpty()) catMem = it }

    // ---------- The library, for browsing and search ----------

    @Volatile private var vodCatMem: Map<String, String>? = null
    @Volatile private var seriesCatMem: Map<String, String>? = null

    private fun cats(c: Context, action: String): Map<String, String> = try {
        val a = org.json.JSONArray(apiGet(c, action))
        (0 until a.length()).associate { val o = a.getJSONObject(it); o.optString("category_id") to o.optString("category_name").trim() }
    } catch (e: Exception) { emptyMap() }

    fun vodCategories(c: Context): Map<String, String> = vodCatMem ?: cats(c, "get_vod_categories").also { if (it.isNotEmpty()) vodCatMem = it }
    fun seriesCategories(c: Context): Map<String, String> = seriesCatMem ?: cats(c, "get_series_categories").also { if (it.isNotEmpty()) seriesCatMem = it }

    private val TAG_IN_FRONT = Regex("^\\s*(\\|[^|]{1,6}\\||\\[[^\\]]{1,6}]|[A-Z]{2,4}\\s*[-:|]\\s+)\\s*")

    /** A tidy name for the screen: without the "EN - " / "|UK| " style tags providers put in front. */
    fun clean(name: String): String = name.replace(TAG_IN_FRONT, "").replace(Regex("\\s{2,}"), " ").trim()

    /** Most recently added first (the provider numbers things as it adds them). */
    fun newestFilms(c: Context, n: Int = 40): List<Vod> = vod(c).sortedByDescending { it.id }.distinctBy { TextMatch.vodKey(clean(it.name)) }.take(n)
    fun newestSeries(c: Context, n: Int = 40): List<Series> = series(c).sortedByDescending { it.id }.distinctBy { TextMatch.vodKey(clean(it.name)) }.take(n)

    /** Category name -> its films (newest first), in the provider's own order of categories. */
    fun filmsByCategory(c: Context): List<Pair<String, List<Vod>>> {
        val groups = vod(c).groupBy { it.category }
        return vodCategories(c).mapNotNull { (id, name) -> groups[id]?.takeIf { it.isNotEmpty() }?.let { name to it.sortedByDescending { v -> v.id } } }
    }

    fun seriesByCategory(c: Context): List<Pair<String, List<Series>>> {
        val groups = series(c).groupBy { it.category }
        return seriesCategories(c).mapNotNull { (id, name) -> groups[id]?.takeIf { it.isNotEmpty() }?.let { name to it.sortedByDescending { v -> v.id } } }
    }

    /** Films and series whose name matches what was typed - everything here really plays. */
    fun searchLibrary(c: Context, query: String, n: Int = 40): Pair<List<Vod>, List<Series>> {
        val q = TextMatch.vodKey(query).removePrefix("the ").trim()
        if (q.isBlank()) return emptyList<Vod>() to emptyList()
        val qw = q.split(" ").filter { it.isNotBlank() }
        /** 0 exact · 1 starts with · 2 every word there (any order) · 3 contained · 4 every word there allowing a typo · -1 no. */
        fun score(key: String): Int {
            val k = key.removePrefix("the ").trim()
            if (k == q) return 0
            if (k.startsWith(q)) return 1
            val kw = k.split(" ")
            if (qw.all { w -> kw.any { it.startsWith(w) } }) return 2
            if (k.contains(q)) return 3
            if (qw.all { w -> w.length < 4 && kw.any { it.startsWith(w) } || w.length >= 4 && kw.any { near(it, w) } }) return 4
            return -1
        }
        // Searches the saved index (names already tidied), so it's quick even over tens of thousands of titles.
        fun <T> rank(index: Map<String, List<T>>, id: (T) -> Int): List<T> = index.entries
            .mapNotNull { (key, items) -> score(key).takeIf { it >= 0 }?.let { s -> s to items.maxBy(id) } }
            .sortedWith(compareBy({ it.first }, { -id(it.second) })).map { it.second }.take(n)
        return rank(vodByKey(c)) { it.id } to rank(seriesByKey(c)) { it.id }
    }

    /** Something in your library that may be what was said: [sure] as in [SpokenWords.Guess]. */
    class Heard(val name: String, val sure: Float, val film: Vod?, val show: Series?)

    /** How every title sounds, worked out once (while you're still speaking) and let go if the TV needs the room. */
    private class Sounds(val films: Any, val shows: Any, val titles: List<String>, val sounds: List<String>)
    @Volatile private var soundsRef: java.lang.ref.SoftReference<Sounds>? = null
    private val soundsLock = Any()
    private fun soundsOf(c: Context): Sounds {
        val films = vodByKey(c); val shows = seriesByKey(c)
        fun ready() = soundsRef?.get()?.takeIf { it.films === films && it.shows === shows }
        return ready() ?: synchronized(soundsLock) {
            ready() ?: (films.keys + shows.keys).toList().let { t -> Sounds(films, shows, t, t.map { SpokenWords.sounds(it) }) }
                .also { soundsRef = java.lang.ref.SoftReference(it) }
        }
    }
    fun warmSounds(c: Context) { try { if (isSetUp(c)) soundsOf(c) } catch (_: Exception) {} }

    /** What was said, matched by its sound to your library, best first. Off the main thread. */
    fun heard(c: Context, said: String, n: Int = 4, run: Boolean = false): List<Heard> {
        val films = vodByKey(c); val shows = seriesByKey(c)
        // "Twelve Strong" is written 12 Strong: tried both ways.
        val ways = listOfNotNull(said, SpokenWords.figures(said))
        // Spelt just like a title: that's the one, whatever else sounds like it. Comparing every sound takes seconds.
        val found = (ways.firstNotNullOfOrNull { SpokenWords.spelt(it, films.keys + shows.keys, n) }
            ?: soundsOf(c).let { s -> ways.flatMap { SpokenWords.rank(it, s.titles, s.sounds, n, run) } })
            .sortedByDescending { it.sure }.distinctBy { it.title }.take(n)
        return found.flatMap { g ->
            // Two films with one name (Extraction, 2015 and 2020) are both offered; copies of the same film aren't.
            fun <T> each(all: List<T>?, name: (T) -> String, id: (T) -> Int): List<T> {
                val years = all.orEmpty().groupBy { year.findAll(name(it)).lastOrNull()?.value }
                return years.filterKeys { it != null }.ifEmpty { years }.values.map { same -> same.maxByOrNull(id)!! }
            }
            each(shows[g.title], { it.name }, { it.id }).map { Heard(clean(it.name), g.sure, null, it) } +
                each(films[g.title], { it.name }, { it.id }).map { Heard(clean(it.name), g.sure, it, null) }
        }.take(n)
    }
    /** There's a film or series called exactly this. Off the main thread. */
    fun titled(c: Context, said: String) = SpokenWords.spelt(said, vodByKey(c).keys + seriesByKey(c).keys) != null
    /** Several titles have what was said in their names, and none is just that. Quick; off the main thread. */
    fun several(c: Context, said: String) = try { SpokenWords.several(said, vodByKey(c).keys + seriesByKey(c).keys) } catch (e: Exception) { false }
    private val year = Regex("(?<=[(\\[])(19|20)\\d{2}(?=[)\\]])")
    /** [run]: what was heard, when it had no "play" in it. */
    fun certain(h: List<Heard>, run: String? = null) = h.map { SpokenWords.Guess(it.name, it.sure) }.let { if (run == null) SpokenWords.certain(it) else SpokenWords.certain(it, SpokenWords.need(run)) }

    /** Same word give or take a slip: one letter wrong, missing or extra (two for long words); also a prefix of it. */
    private fun near(word: String, typed: String): Boolean {
        if (word.startsWith(typed)) return true
        val w = if (word.length > typed.length + 2) word.substring(0, typed.length + 1) else word
        val max = if (typed.length >= 8) 2 else 1
        if (kotlin.math.abs(w.length - typed.length) > max) return false
        var prev = IntArray(typed.length + 1) { it }
        for (i in 1..w.length) {
            val cur = IntArray(typed.length + 1); cur[0] = i
            var best = cur[0]
            for (j in 1..typed.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (w[i - 1] == typed[j - 1]) 0 else 1)
                if (cur[j] < best) best = cur[j]
            }
            if (best > max) return false
            prev = cur
        }
        return prev[typed.length] <= max
    }

    // ---------- VPN ----------

    /** Is a VPN connected on this TV right now? */
    fun vpnOn(c: Context): Boolean = try {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        @Suppress("DEPRECATION")
        cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true }
    } catch (e: Exception) { false }

    /** Learned from use: on this TV, Dodgy Box only answers through the VPN. */
    fun needsVpn(c: Context) = Prefs.bool(c, "xt_needs_vpn", false)

    private fun java.io.DataOutputStream.str(x: String?) = writeUTF((x ?: "").take(600))

    fun live(c: Context): List<Live> = keep(c, liveShelf) { loadLive(c.applicationContext, it) }
    private fun loadLive(c: Context, force: Boolean): List<Live> = list(c, "get_live_streams",
        { o, v: Live -> o.writeInt(v.id); o.writeInt(v.num); o.str(v.name); o.str(v.icon); o.str(v.category) },
        { i -> Live(i.readInt(), i.readInt(), i.readUTF(), i.readUTF().ifEmpty { null }, i.readUTF()) }, kept = true, force = force) { r ->
        val m = obj(r)
        val id = m["stream_id"]?.toIntOrNull() ?: return@list null
        Live(id, m["num"]?.toIntOrNull() ?: 0, m["name"].orEmpty().trim(), icon(m["stream_icon"]), m["category_id"].orEmpty())
    }

    /** The provider's "what's on" listings for a channel, as raw JSON. */
    fun shortEpg(c: Context, streamId: Int, limit: Int = 14): String =
        apiGet(c, "get_short_epg", "&stream_id=$streamId&limit=$limit", 10_000)

    /** One group's channels (small and quick), instead of the whole line-up. */
    private val liveCatMem = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Live>>>()

    /** A live category's channels: kept in memory for 10 minutes (the guide asks for several at once, often). */
    fun liveInCategory(c: Context, categoryId: String): List<Live> {
        liveCatMem[categoryId]?.let { (at, l) -> if (System.currentTimeMillis() - at < 10 * 60_000L) return l }
        return liveInCategoryLoad(c, categoryId).also { if (it.isNotEmpty()) liveCatMem[categoryId] = System.currentTimeMillis() to it }
    }

    private fun liveInCategoryLoad(c: Context, categoryId: String): List<Live> =
        liveShelf.list?.filter { it.category == categoryId }?.takeIf { it.isNotEmpty() } ?: list(c, "get_live_streams",
            { o, v: Live -> o.writeInt(v.id); o.writeInt(v.num); o.str(v.name); o.str(v.icon); o.str(v.category) },
            { i -> Live(i.readInt(), i.readInt(), i.readUTF(), i.readUTF().ifEmpty { null }, i.readUTF()) },
            extra = "&category_id=$categoryId", cacheName = "live_cat_$categoryId") { r ->
            val m = obj(r)
            val id = m["stream_id"]?.toIntOrNull() ?: return@list null
            Live(id, m["num"]?.toIntOrNull() ?: 0, m["name"].orEmpty().trim(), icon(m["stream_icon"]), m["category_id"].orEmpty().ifEmpty { categoryId })
        }

    private val qualityNoise = Regex("(?i)\\b(uhd|fhd|hd|sd|4k|hevc|h\\.?265|1080p?|720p?|50fps|60fps)\\b|\\(f\\)|\\[[^\\]]*\\]")
    /**
     * Which copy of a channel to use. Full HD first: providers' "UHD/4K" live channels are mostly very heavy (often just
     * upscaled) and stutter on a streaming stick, while FHD/HD look as good and play smoothly.
     */
    private fun qualityRank(n: String): Int = when {
        isFhd.containsMatchIn(n) -> 4
        isHd.containsMatchIn(n) && !isUhd.containsMatchIn(n) -> 3
        isUhd.containsMatchIn(n) -> 2
        isSd.containsMatchIn(n) -> 0
        else -> 1
    }
    // Made once: finding a channel goes through tens of thousands of names.
    private val isFhd = Regex("(?i)\\bfhd\\b|1080")
    private val isHd = Regex("(?i)\\bhd\\b|720")
    private val isUhd = Regex("(?i)\\b(uhd|4k)\\b")
    private val isSd = Regex("(?i)\\bsd\\b")

    /** Copies of one channel have the same key: "SkySp Main Event UHD" and "SkySp Main Event FHD". */
    internal fun stationKey(name: String): String = TextMatch.normalise(qualityNoise.replace(name, " ")).ifEmpty { name.lowercase() }

    /** 4K 3, Full HD 2, HD (or not said) 1, SD 0. */
    internal fun sharpness(n: String): Int = when { isUhd.containsMatchIn(n) -> 3; isFhd.containsMatchIn(n) -> 2; isSd.containsMatchIn(n) -> 0; else -> 1 }
    internal fun sharpestFirst(l: List<Live>) = l.sortedWith(compareByDescending<Live> { sharpness(it.name) }.thenBy { it.num })

    /** The next copy down of the channel being watched (4K to Full HD), or null. Off the main thread. */
    fun lighterCopy(c: Context, id: Int): Live? {
        val all = try { live(c) } catch (e: Exception) { return null }
        val me = all.firstOrNull { it.id == id }?.takeIf { sharpness(it.name) == 3 } ?: return null
        val key = stationKey(me.name)
        return sharpestFirst(all.filter { it.category == me.category && sharpness(it.name) < sharpness(me.name) && stationKey(it.name) == key }).firstOrNull()
    }

    /** One entry per channel: the highest-definition version (UHD, then FHD, HD, SD), in channel-number order. */
    fun best(list: List<Live>): List<Live> =
        list.groupBy { stationKey(it.name) }.values
            .map { g -> g.sortedWith(compareByDescending<Live> { qualityRank(it.name) }.thenBy { it.num }).first() }
            .sortedBy { it.num }

    // ---------- Channels in TV-guide order (BBC One 1, BBC Two 2, ITV1 3 ...) ----------

    private val GUIDE_ORDER = listOf("bbc one", "bbc two", "itv1", "channel 4", "5", "itv2", "bbc three", "bbc four", "itv3", "itv4",
        "e4", "more4", "film4", "5star", "5usa", "5action", "dave", "drama", "yesterday", "quest", "really", "gold", "alibi", "w", "comedy central",
        "sky showcase", "sky atlantic", "sky max", "sky witness", "sky comedy", "sky crime", "sky documentaries", "sky nature", "sky history", "sky arts",
        "sky cinema premiere", "sky cinema select", "sky cinema hits", "sky cinema action", "sky cinema comedy", "sky cinema family", "sky cinema thriller",
        "sky cinema drama", "sky cinema sci fi horror", "sky cinema animation", "sky cinema greats",
        "sky sports main event", "sky sports premier league", "sky sports football", "sky sports f1", "sky sports cricket", "sky sports golf",
        "sky sports racing", "sky sports arena", "sky sports action", "sky sports mix", "sky sports news",
        "tnt sports 1", "tnt sports 2", "tnt sports 3", "tnt sports 4", "premier sports 1", "premier sports 2", "eurosport 1", "eurosport 2",
        "bbc news", "sky news", "gb news", "cnn", "al jazeera",
        "cbbc", "cbeebies", "cartoon network", "cartoonito", "nickelodeon", "nick jr", "disney junior", "pop",
        "discovery", "national geographic", "animal planet", "history", "crime investigation", "investigation discovery")

    /** "UK: BBC ONE FHD (F)" -> "BBC ONE"; tidier for the guide. */
    fun displayName(name: String): String = name
        .replace(Regex("(?i)^\\s*(uk|gb|vip)\\s*[:|~\\-]+\\s*"), "")
        .replace(Regex("(?i)\\b(uhd|fhd|hd|sd|4k|hevc|h\\.?265|1080p?|720p?|50fps|60fps|backup|raw)\\b|\\(f\\)|\\[[^\\]]*\\]"), "")
        .replace(Regex("\\s{2,}"), " ").trim(' ', '-', '|', ':').ifBlank { name }

    /** The big channels first in the usual UK order and numbered from 1, then everything else; quality tags dropped from names. */
    fun guideOrder(list: List<Live>): List<Live> {
        val left = list.toMutableList()
        val first = mutableListOf<Live>()
        for (key in GUIDE_ORDER) {
            val exact = left.firstOrNull { TextMatch.normalise(it.name) == key }
            val hit = exact ?: if (key.length >= 4) left.firstOrNull { TextMatch.matches(TextMatch.normalise(it.name), key) && !TextMatch.normalise(it.name).contains("+1") } else null
            if (hit != null) { first += hit; left.remove(hit) }
        }
        return (first + left).mapIndexed { i, l -> l.copy(num = i + 1, name = displayName(l.name)) }
    }

    /** Every main UK channel in TV-guide order (BBC One 1, BBC Two 2 ...), as the guide's "All channels" shows them. */
    fun ukGuideList(c: Context): List<Live> {
        val cats = liveCategories(c)
        val wanted = listOf("entertainment", "documentar", "kids", "movies", "news", "music", "sport")
        val ids = cats.filter { (_, n) -> n.trim().startsWith("UK", true) && !n.contains("radio", true) && wanted.any { n.contains(it, true) } }.keys
        val merged = ids.flatMap { try { liveInCategory(c, it) } catch (e: Exception) { emptyList() } }
        return guideOrder(best(merged))
    }

    /** A group's channels, one per station. */
    fun liveGroup(c: Context, categoryId: String): List<Live> = best(liveInCategory(c, categoryId))

    // Favourites (channel ids), kept on the TV.
    fun favourites(c: Context): Set<Int> = (Prefs.string(c, ProfileManager.scope(c, "fav_live")) ?: "").split(",").mapNotNull { it.toIntOrNull() }.toSet()
    fun toggleFavourite(c: Context, id: Int): Boolean {
        val f = favourites(c).toMutableSet()
        val added = if (id in f) { f.remove(id); false } else { f.add(id); true }
        Prefs.setString(c, ProfileManager.scope(c, "fav_live"), f.joinToString(","))
        return added
    }
    fun liveById(c: Context, ids: Set<Int>): List<Live> = try { live(c).filter { it.id in ids } } catch (e: Exception) { emptyList() }

    fun vod(c: Context): List<Vod> = keep(c, vodShelf) { loadVod(c.applicationContext, it) }
    private fun loadVod(c: Context, force: Boolean): List<Vod> = list(c, "get_vod_streams",
        { o, v: Vod -> o.writeInt(v.id); o.str(v.name); o.str(v.ext); o.str(v.icon); o.str(v.category) },
        { i -> Vod(i.readInt(), i.readUTF(), i.readUTF(), i.readUTF().ifEmpty { null }, i.readUTF()) }, kept = true, force = force) { r ->
        val m = obj(r)
        val id = m["stream_id"]?.toIntOrNull() ?: return@list null
        Vod(id, m["name"].orEmpty().trim(), m["container_extension"]?.takeIf { it.isNotBlank() } ?: "mp4", icon(m["stream_icon"]), m["category_id"].orEmpty())
    }

    fun series(c: Context): List<Series> = keep(c, seriesShelf) { loadSeries(c.applicationContext, it) }
    private fun loadSeries(c: Context, force: Boolean): List<Series> = list(c, "get_series",
        { o, v: Series -> o.writeInt(v.id); o.str(v.name); o.str(v.cover); o.str(v.category) },
        { i -> Series(i.readInt(), i.readUTF(), i.readUTF().ifEmpty { null }, i.readUTF()) }, kept = true, force = force) { r ->
        val m = obj(r)
        val id = m["series_id"]?.toIntOrNull() ?: return@list null
        Series(id, m["name"].orEmpty().trim(), icon(m["cover"]), m["category_id"].orEmpty())
    }

    private val episodeMem = java.util.concurrent.ConcurrentHashMap<Int, Pair<Long, List<Episode>>>()

    /** Look the series up and fetch its episodes in the background, ready for when Watch is pressed. */
    fun prefetchSeries(c: Context, title: String, year: Int) {
        Thread { try { seriesEpisodes(c, title, year) } catch (e: Exception) {} }.start()
    }

    /** The show's episodes, with the provider's doubled-up entries folded together (see [tidy]). */
    fun episodes(c: Context, s: Series): List<Episode> = tidy(rawEpisodes(c, s))

    // Spare copies of an episode found inside the same listing, by the kept episode's id.
    private val spareCopies = java.util.concurrent.ConcurrentHashMap<String, List<Episode>>()

    /** Other copies of the episode at [url] that the same listing carries (tried first when it won't play). */
    fun spareCopyUrls(c: Context, url: String): List<String> {
        val id = url.substringAfterLast('/').substringBeforeLast('.')
        return spareCopies[id].orEmpty().map { episodeUrl(c, it) }
    }

    /**
     * Dodgy Box sometimes lists one episode twice in a row (The Office US S1: "2. Diversity Day", "3. Diversity Day",
     * then Health Care as 4), which showed a duplicate and pushed the rest of the season up one. Back-to-back entries
     * with the same name are one episode: the first is kept, the other is kept aside as a spare copy, and a season
     * that was numbered 1, 2, 3… straight through is numbered straight through again.
     */
    internal fun tidy(list: List<Episode>): List<Episode> {
        val out = mutableListOf<Episode>()
        for ((_, eps) in list.groupBy { it.season }) {
            val kept = mutableListOf<Episode>()
            for (e in eps) {
                val prev = kept.lastOrNull()
                val key = e.title.lowercase().replace(Regex("[^a-z0-9]"), "")
                val same = prev != null && key.isNotEmpty() && !key.matches(Regex("episode\\d*")) &&
                    key == prev.title.lowercase().replace(Regex("[^a-z0-9]"), "")
                if (same) spareCopies[prev!!.id] = (spareCopies[prev.id].orEmpty().filter { it.id != e.id }) + e
                else kept += e
            }
            val straight = eps.map { it.number } == (1..eps.size).toList()
            out += if (straight && kept.size < eps.size) kept.mapIndexed { i, e -> e.copy(number = i + 1) } else kept
        }
        return out
    }

    private fun rawEpisodes(c: Context, s: Series): List<Episode> {
        episodeMem[s.id]?.let { (at, list) -> if (System.currentTimeMillis() - at < 30 * 60_000L) return list }
        val f = File(dir(c), "eps_${s.id}.bin")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 6 * 3600_000L) try {
            java.io.DataInputStream(java.io.BufferedInputStream(f.inputStream())).use { i ->
                if (i.readInt() == MAGIC) {
                    val list = List(i.readInt()) { Episode(i.readUTF(), i.readInt(), i.readInt(), i.readUTF(), i.readUTF(), i.readUTF().ifEmpty { null }, i.readUTF(), i.readInt()) }
                    if (list.isNotEmpty()) { episodeMem[s.id] = System.currentTimeMillis() to list; return list }
                }
            }
        } catch (_: Exception) {}
        return fetchEpisodes(c, s).also { list ->
            if (list.isEmpty()) return@also
            episodeMem[s.id] = System.currentTimeMillis() to list
            try {
                java.io.DataOutputStream(java.io.BufferedOutputStream(f.outputStream())).use { o ->
                    o.writeInt(MAGIC); o.writeInt(list.size)
                    for (e in list) { o.writeUTF(e.id); o.writeInt(e.season); o.writeInt(e.number); o.writeUTF(e.title); o.writeUTF(e.ext)
                        o.writeUTF(e.image ?: ""); o.writeUTF(e.plot.take(4000)); o.writeInt(e.minutes) }
                }
            } catch (_: Exception) {}
        }
    }

    private fun fetchEpisodes(c: Context, s: Series): List<Episode> {
        val o = org.json.JSONObject(apiGet(c, "get_series_info", "&series_id=${s.id}", 20_000))
        // Usually {"1": [...], "2": [...]}, but some servers send a list of seasons [[...], [...]] or one flat list.
        val seasons = mutableListOf<Pair<String, org.json.JSONArray>>()
        o.optJSONObject("episodes")?.let { e -> for (k in e.keys()) e.optJSONArray(k)?.let { seasons += k to it } }
        o.optJSONArray("episodes")?.let { e ->
            if (e.length() > 0 && e.optJSONObject(0) != null) seasons += "1" to e
            else for (i in 0 until e.length()) e.optJSONArray(i)?.let { seasons += (i + 1).toString() to it }
        }
        if (seasons.isEmpty()) Diag.send(c, "player", "No episodes in the reply for \"${s.name}\": keys=${o.keys().asSequence().toList().take(6)} episodes=${o.opt("episodes")?.javaClass?.simpleName}")
        val out = mutableListOf<Episode>()
        for ((season, arr) in seasons) {
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                val info = e.optJSONObject("info")
                val secs = info?.optString("duration_secs")?.toIntOrNull()
                    ?: info?.optString("duration")?.split(":")?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 3 }?.let { it[0] * 3600 + it[1] * 60 + it[2] } ?: 0
                val num = e.optInt("episode_num", i + 1)
                // "Show - S01E03 - Name" -> "Name"
                val raw = e.optString("title")
                val name = Regex("S\\d+\\s*E\\d+\\s*[-–:]?\\s*(.*)$", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: raw
                out += Episode(e.optString("id"), e.optInt("season", season.toIntOrNull() ?: 1), num, name, e.optString("container_extension").ifBlank { "mp4" },
                    info?.optString("movie_image")?.takeIf { it.startsWith("http") }, info?.optString("plot").orEmpty().trim(), (secs / 60))
            }
        }
        return out.sortedWith(compareBy({ it.season }, { it.number }))
    }

    // ---------- Matching ----------

    /** A provider channel for a guide channel name ("BBC One" → "UK: BBC ONE FHD"). */
    fun findLive(c: Context, name: String): Live? {
        val wanted = TiviTuner.normalise(name)
        val all = live(c)
        val keyed = all.map { it to TiviTuner.normalise(it.name.replace(Regex("^[A-Za-z]{2,3}\\s*[:|\\-]\\s*"), "")) }
        // Exact name first; prefer the best quality (FHD/HD over SD) when there are several.
        val exact = keyed.filter { it.second == wanted }.map { it.first }
        if (exact.isNotEmpty()) return exact.maxByOrNull { quality(it.name) }
        return keyed.filter { (_, k) -> Regex("(^| )" + Regex.escape(wanted) + "( |$)").containsMatchIn(k) && !k.contains("+1") == !wanted.contains("+1") && k.length <= wanted.length + 10 }
            .map { it.first }.maxByOrNull { quality(it.name) }
    }

    private fun quality(n: String): Int {
        val s = n.lowercase()
        return when { "uhd" in s || "4k" in s -> 2; "fhd" in s -> 4; "hd" in s -> 3; "sd" in s -> 0; else -> 1 }
    }

    /** The year a name gives: the one in brackets if there is one ("1917 (2019)" is from 2019). */
    internal fun yearOf(n: String) = bracketYear(n) ?: ANY_YEAR.find(n)?.value?.toIntOrNull()
    private val ANY_YEAR = Regex("\\b(19|20)\\d{2}\\b")
    private val BRACKET_YEAR = Regex("[(\\[]((?:19|20)\\d{2})[)\\]]")
    private fun bracketYear(n: String) = BRACKET_YEAR.find(n)?.groupValues?.get(1)?.toIntOrNull()

    // Name → titles, built once per list (scanning tens of thousands of names on every press took seconds).
    @Volatile private var vodIndex: Pair<List<Vod>, Map<String, List<Vod>>>? = null
    @Volatile private var seriesIndex: Pair<List<Series>, Map<String, List<Series>>>? = null
    private fun vodByKey(c: Context): Map<String, List<Vod>> {
        val list = vod(c)
        vodIndex?.let { (l, m) -> if (l === list) return m }
        synchronized(indexLock) {
            vodIndex?.let { (l, m) -> if (l === list) return m }
            val keys = keysFor(c, "get_vod_streams", list.size) { i -> list[i].name }
            return list.indices.groupBy({ keys[it] }, { list[it] }).also { vodIndex = list to it }
        }
    }
    private fun seriesByKey(c: Context): Map<String, List<Series>> {
        val list = series(c)
        seriesIndex?.let { (l, m) -> if (l === list) return m }
        synchronized(indexLock) {
            seriesIndex?.let { (l, m) -> if (l === list) return m }
            val keys = keysFor(c, "get_series", list.size) { i -> list[i].name }
            return list.indices.groupBy({ keys[it] }, { list[it] }).also { seriesIndex = list to it }
        }
    }
    private val indexLock = Any()
    /** Goes up whenever [TextMatch.vodKey] changes, so keys saved the old way are made again. */
    private const val KEYS_VERSION = 2L

    /** Each title's tidied name, saved next to the list (tidying 50,000 names is the slow part). */
    private fun keysFor(c: Context, cacheName: String, n: Int, name: (Int) -> String): List<String> {
        val bin = File(dir(c), "$cacheName.bin")
        val f = File(dir(c), "$cacheName.keys")
        // Fingerprint of every name in order: the same size list in a new order must not reuse old keys.
        var h = 1125899906842597L
        for (i in 0 until n) h = 31 * h + name(i).hashCode()
        val stamp = bin.length() xor n.toLong() xor h xor (KEYS_VERSION shl 48)
        if (f.exists()) try {
            java.io.DataInputStream(java.io.BufferedInputStream(f.inputStream(), 64 * 1024)).use { i ->
                if (i.readLong() == stamp && i.readInt() == n) return List(n) { i.readUTF() }
            }
        } catch (_: Exception) {}
        val keys = List(n) { TiviTuner.vodKey(name(it)) }
        try {
            java.io.DataOutputStream(java.io.BufferedOutputStream(f.outputStream(), 64 * 1024)).use { o ->
                o.writeLong(stamp); o.writeInt(n); keys.forEach { o.writeUTF(it) }
            }
        } catch (_: Exception) {}
        return keys
    }

    /** Load the film and series lists (and their indexes) in the background, so Watch on Dodgy Box is instant. */
    fun warmUp(c: Context) {
        if (!isSetUp(c)) return
        val app = c.applicationContext
        Thread { try { val t0 = Perf.now(); vodByKey(app); seriesByKey(app); Perf.note("Dodgy Box lists ready", t0) } catch (_: Exception) {} }.start()
    }

    /**
     * Other copies of the same film on Dodgy Box (it often has one twice: HD/SD, an older upload, another file type),
     * as addresses, leaving out [tried]. Same year first when the name has one; the file types the TV reads best first.
     */
    fun otherFilmCopies(c: Context, title: String, tried: Set<String>): List<String> {
        val wanted = TiviTuner.vodKey(title)
        val year = bracketYear(title)
        val rank = mapOf("mkv" to 0, "mp4" to 0, "ts" to 1, "m4v" to 1, "avi" to 3)
        return vodByKey(c)[wanted].orEmpty()
            .filter { TiviTuner.vodKey(it.name) == wanted }
            .filter { year == null || bracketYear(it.name).let { y -> y == null || y == year } }
            .sortedBy { rank[it.ext.lowercase()] ?: 2 }
            .map { vodUrl(c, it) }.filter { it !in tried }.distinct()
    }

    fun findVod(c: Context, title: String, year: Int): Vod? {
        val wanted = TiviTuner.vodKey(title)
        if (wanted.isEmpty()) return null
        val all = vodByKey(c)
        val hits = all[wanted].orEmpty().filter { TiviTuner.vodKey(it.name) == wanted }   // never trust a stale index
        return rightYear(hits, year) { it.name } ?: if (year > 0) all["$wanted $year"]?.firstOrNull() else null
    }

    /**
     * The one from [year] (or that doesn't say, or a year out: countries differ). Never one that says it's from another
     * year: that's a different film with the same name (Extraction, 2015 and 2020).
     */
    internal fun <T> rightYear(hits: List<T>, year: Int, name: (T) -> String): T? {
        if (year <= 0) return hits.firstOrNull { bracketYear(name(it)) == null } ?: hits.firstOrNull()
        return hits.firstOrNull { bracketYear(name(it)) == year } ?: hits.firstOrNull { bracketYear(name(it)) == null }
            ?: hits.firstOrNull { kotlin.math.abs((bracketYear(name(it)) ?: 0) - year) == 1 }
    }

    /** The picture and sound of a film (its file info) or a show (its first episode with file info), from the server. */
    fun avInfo(c: Context, title: String, year: Int, show: Boolean): AvBadges.Av? {
        if (!show) {
            val v = findVod(c, title, year) ?: return null
            return AvBadges.parse(org.json.JSONObject(apiGet(c, "get_vod_info", "&vod_id=${v.id}", 15_000)).optJSONObject("info"))
        }
        val picked = Prefs.int(c, "xpick2_" + TiviTuner.vodKey(title), -1)
        val s = seriesCandidates(c, title, year).let { l -> l.firstOrNull { it.id == picked } ?: l.firstOrNull() } ?: return null
        val o = org.json.JSONObject(apiGet(c, "get_series_info", "&series_id=${s.id}", 20_000))
        val eps = mutableListOf<org.json.JSONObject>()
        o.optJSONObject("episodes")?.let { e -> for (k in e.keys()) e.optJSONArray(k)?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { eps += it } } }
        o.optJSONArray("episodes")?.let { e -> for (i in 0 until e.length()) { e.optJSONObject(i)?.let { eps += it }; e.optJSONArray(i)?.let { a -> for (j in 0 until a.length()) a.optJSONObject(j)?.let { eps += it } } } }
        // The newest episode's file is the best guess for what you'll watch.
        return eps.asReversed().firstNotNullOfOrNull { AvBadges.parse(it.optJSONObject("info")) }
    }

    /** Real stills from the film or show (the provider's backdrops), for the lights when the picture can't be read. */
    fun stills(c: Context, title: String, year: Int, show: Boolean): List<String> {
        val info = try {
            if (!show) findVod(c, title, year)?.let { org.json.JSONObject(apiGet(c, "get_vod_info", "&vod_id=${it.id}", 15_000)).optJSONObject("info") }
            else seriesCandidates(c, title, year).firstOrNull()?.let { org.json.JSONObject(apiGet(c, "get_series_info", "&series_id=${it.id}", 20_000)).optJSONObject("info") }
        } catch (e: Exception) { null } ?: return emptyList()
        val out = mutableListOf<String>()
        info.optJSONArray("backdrop_path")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.startsWith("http") }?.let { out += it } }
        info.optString("backdrop_path").takeIf { it.startsWith("http") }?.let { out += it }
        listOf("movie_image", "cover_big", "cover").forEach { k -> info.optString(k).takeIf { it.startsWith("http") }?.let { out += it } }
        return out.distinct().take(10)
    }

    /** What Dodgy Box knows about a film or show, for its details page. */
    data class Info(val plot: String, val backdrop: String?, val genres: List<String>, val rating: Double?, val year: Int,
                    val cast: List<String>, val directors: List<String>, val trailer: String?, val minutes: Int, val age: String)
    private val infoMem = java.util.concurrent.ConcurrentHashMap<String, Info>()

    /** A film's ([vodId]) or show's ([seriesId]) details from the server. Off the main thread; null if it has none. */
    fun info(c: Context, vodId: Int?, seriesId: Int?): Info? {
        val k = if (vodId != null) "v$vodId" else "s$seriesId"
        infoMem[k]?.let { return it }
        val o = org.json.JSONObject(if (vodId != null) apiGet(c, "get_vod_info", "&vod_id=$vodId", 15_000)
                                    else apiGet(c, "get_series_info", "&series_id=$seriesId", 20_000))
        val i = o.optJSONObject("info") ?: return null
        fun s(vararg keys: String) = keys.firstNotNullOfOrNull { key -> i.optString(key).trim().takeIf { it.isNotEmpty() && it != "null" && it != "[]" } }
        fun list(v: String?) = v?.split(',', '/', '|')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val back = when (val b = i.opt("backdrop_path")) {
            is org.json.JSONArray -> (0 until b.length()).map { b.optString(it) }.firstOrNull { it.startsWith("http") }
            is String -> b.takeIf { it.startsWith("http") }
            else -> null
        } ?: s("cover_big", "movie_image", "cover")?.takeIf { it.startsWith("http") }
        val trailer = s("youtube_trailer", "trailer")?.let { t ->
            Regex("(?:v=|youtu\\.be/|embed/)([A-Za-z0-9_-]{11})").find(t)?.groupValues?.get(1) ?: t.takeIf { Regex("[A-Za-z0-9_-]{11}").matches(it) }
        }
        val mins = i.optInt("duration_secs").takeIf { it > 0 }?.let { it / 60 }
            ?: s("episode_run_time")?.toIntOrNull()
            ?: s("duration")?.let { d -> Regex("(\\d+):(\\d+)").find(d)?.groupValues?.let { it[1].toInt() * 60 + it[2].toInt() } } ?: 0
        val info = Info(
            plot = s("plot", "description").orEmpty(),
            backdrop = back,
            genres = list(s("genre")).take(3),
            rating = s("rating")?.toDoubleOrNull()?.takeIf { it > 0 } ?: s("rating_5based")?.toDoubleOrNull()?.takeIf { it > 0 }?.times(2),
            year = s("releasedate", "releaseDate", "release_date", "year")?.let { Regex("(19|20)\\d\\d").find(it)?.value?.toInt() } ?: 0,
            cast = list(s("cast", "actors")).take(5),
            directors = list(s("director")).take(2),
            trailer = trailer,
            minutes = mins,
            age = s("mpaa_rating", "age", "certification").orEmpty(),
        )
        infoMem[k] = info
        return info
    }

    private val tmdbCache = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * The film's or show's TMDB id, as the provider lists it (null if it doesn't) - the exact film, so subtitles can't
     * be for a different film that shares the name. A film's own link carries its id; a show is found by name.
     */
    fun tmdbId(c: Context, url: String, title: String, year: Int, show: Boolean): Int? {
        val k = (if (show) "s:" else "m:") + title.lowercase() + ":" + year
        tmdbCache[k]?.let { return it.takeIf { it > 0 } }
        val info = try {
            if (!show) {
                val id = Regex("/movie/[^/]+/[^/]+/(\\d+)\\.").find(url)?.groupValues?.get(1)?.toIntOrNull() ?: findVod(c, title, year)?.id
                id?.let { org.json.JSONObject(apiGet(c, "get_vod_info", "&vod_id=$it", 15_000)).optJSONObject("info") }
            } else seriesCandidates(c, title, year).firstOrNull()?.let { org.json.JSONObject(apiGet(c, "get_series_info", "&series_id=${it.id}", 20_000)).optJSONObject("info") }
        } catch (e: Exception) { null }
        val id = info?.let { i -> listOf("tmdb_id", "tmdb").firstNotNullOfOrNull { i.optString(it).trim().toIntOrNull()?.takeIf { n -> n > 0 } } }
        tmdbCache[k] = id ?: 0
        return id
    }

    fun findSeries(c: Context, title: String, year: Int): Series? = seriesCandidates(c, title, year).firstOrNull()

    /**
     * Every list entry that could be this show, best first. Providers often list a show several times
     * (other languages, a 4K copy, an old empty entry), so the one that last had episodes comes first,
     * then the right year, then the rest. Names like "EN: Black Mirror" or "Black Mirror 2011" count too.
     */
    fun seriesCandidates(c: Context, title: String, year: Int): List<Series> {
        val wanted = TiviTuner.vodKey(title)
        if (wanted.isEmpty()) return emptyList()
        val byKey = seriesByKey(c)
        fun same(k: String) = k == wanted || k.replace(trailingYear, "") == wanted || k.replace(leadingLang, "") == wanted || k.replace(leadingLang, "").replace(trailingYear, "") == wanted
        var hits = byKey[wanted].orEmpty()
        if (hits.isEmpty()) hits = byKey.entries.filter { (k, _) -> same(k) }.flatMap { it.value }
        hits = hits.filter { same(TiviTuner.vodKey(it.name)) }                                          // never trust a stale index
        if (hits.isEmpty()) return emptyList()
        val picked = Prefs.int(c, "xpick2_$wanted", -1)
        return hits.sortedBy { s ->
            when {
                s.id == picked -> 0
                year > 0 && yearOf(s.name) == year -> 1
                yearOf(s.name) == null -> 2
                else -> 3
            }
        }.distinctBy { it.id }
    }
    private val trailingYear = Regex(" (19|20)\\d{2}$")
    private val leadingLang = Regex("^[a-z]{2,3} ")

    /** The show and its episodes: tries each matching entry until one actually has episodes, and remembers it. */
    fun seriesEpisodes(c: Context, title: String, year: Int): Pair<Series, List<Episode>>? {
        val wanted = TiviTuner.vodKey(title)
        val list = seriesCandidates(c, title, year).take(6)
        fun eps(s: Series) = try { episodes(c, s) } catch (e: Exception) { try { episodes(c, s) } catch (e2: Exception) { emptyList() } }
        // The one that worked last time, if it still has episodes.
        val picked = Prefs.int(c, "xpick2_$wanted", -1)
        list.firstOrNull { it.id == picked }?.let { s -> eps(s).takeIf { it.isNotEmpty() }?.let { return s to it } }
        // Same name twice with nothing to tell them apart ("The Office" UK and US): the fuller one.
        val yearHit = list.filter { year > 0 && yearOf(it.name) == year }
        val pool = yearHit.ifEmpty { list }
        val best = pool.map { it to eps(it) }.filter { it.second.isNotEmpty() }.maxByOrNull { it.second.size }
            ?: list.minus(pool.toSet()).map { it to eps(it) }.firstOrNull { it.second.isNotEmpty() }
            ?: return null
        Prefs.setInt(c, "xpick2_$wanted", best.first.id)
        return best
    }
}
