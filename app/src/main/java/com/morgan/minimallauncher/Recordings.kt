package com.morgan.minimallauncher

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Recordings made by the app itself from your provider's live channels (needs the
 * Dodgy Box login). Each one is saved on the TV and listed in My List and Watch.
 */
object Recordings {

    data class Rec(val id: String, val title: String, val channel: String, val start: Long, val stop: Long,
                   val file: String, val image: String?, val done: Boolean, val owner: String = "")

    private const val KEY = "recordings"

    fun list(c: Context): List<Rec> = try {
        val a = JSONArray(Prefs.string(c, KEY) ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Rec(it.getString("id"), it.getString("t"), it.getString("ch"), it.getLong("s"), it.getLong("e"),
                it.getString("f"), it.optString("img").ifBlank { null }, it.optBoolean("done"), it.optString("o"))
        }.filter { File(it.file).exists() || !it.done }.sortedByDescending { it.start }
    } catch (e: Exception) { emptyList() }

    @Synchronized private fun save(c: Context, items: List<Rec>) {
        val a = JSONArray()
        items.forEach { a.put(JSONObject().put("id", it.id).put("t", it.title).put("ch", it.channel).put("s", it.start).put("e", it.stop)
            .put("f", it.file).put("img", it.image ?: "").put("done", it.done).put("o", it.owner)) }
        Prefs.setString(c, KEY, a.toString())
    }

    @Synchronized private fun upsert(c: Context, r: Rec) = save(c, list(c).filter { it.id != r.id } + r)

    fun delete(c: Context, r: Rec) {
        RecordService.stop(c, r.id)
        File(r.file).delete()
        RecordingAnalyzer.sidecar(r.file).delete(); TsRetime.marker(File(r.file)).delete()
        save(c, list(c).filter { it.id != r.id })
    }

    /** Recordings go on the roomiest storage the TV has: a USB drive or SD card if one is plugged in, else the TV itself. */
    fun dir(c: Context): File {
        val roots = try { c.getExternalFilesDirs(null).filterNotNull() } catch (e: Exception) { emptyList() }
        val best = roots.filter { it.exists() || it.mkdirs() }.maxByOrNull { try { it.usableSpace } catch (e: Exception) { 0L } } ?: c.filesDir
        return File(best, "recordings").apply { mkdirs() }
    }

    /** "12.4 GB free on the TV" / "on the USB drive", for the guide. */
    fun storageSummary(c: Context): String {
        val d = dir(c)
        val internal = c.getExternalFilesDir(null)
        val where = if (internal != null && d.path.startsWith(internal.path)) "on the TV" else "on the USB drive"
        val gb = d.usableSpace / 1_000_000_000.0
        return "%.1f GB free %s".format(gb, where)
    }

    /** Start recording [channel] now until [stop] (plus a couple of minutes, in case it overruns). */
    fun start(c: Context, channel: String, title: String, stop: Long, image: String?, owner: String? = null): Boolean {
        val app = c.applicationContext
        val id = (channel + title + System.currentTimeMillis() / 60_000).hashCode().toUInt().toString(16)
        val safe = title.replace(Regex("[^A-Za-z0-9 ]"), "").trim().take(40).ifBlank { "Recording" }
        val file = File(dir(app), "$safe-$id.ts").path
        upsert(app, Rec(id, title, channel, System.currentTimeMillis(), stop + OVERRUN_MS, file, image, false, owner ?: ProfileManager.activeKey(app)))
        Shield.protect(app, title, stop)
        return try {
            ContextCompat.startForegroundService(app, Intent(app, RecordService::class.java)
                .putExtra("id", id).putExtra("channel", channel))
            true
        } catch (e: Exception) {
            // Android refused to start a background recording (e.g. no exact-alarm permission).
            save(app, list(app).filter { it.id != id })
            android.widget.Toast.makeText(app, "Couldn’t start recording $title - allow exact alarms for this app", android.widget.Toast.LENGTH_LONG).show()
            false
        }
    }

    /** A recording fed by something else (the live player's own stream) - listed straight away, no second connection. */
    fun begin(c: Context, channel: String, title: String, stop: Long, image: String?): Rec {
        val app = c.applicationContext
        val id = (channel + title + System.currentTimeMillis() / 60_000).hashCode().toUInt().toString(16)
        val safe = title.replace(Regex("[^A-Za-z0-9 ]"), "").trim().take(40).ifBlank { "Recording" }
        val r = Rec(id, title, channel, System.currentTimeMillis(), stop + OVERRUN_MS, File(dir(app), "$safe-$id.ts").path, image, false, ProfileManager.activeKey(app))
        upsert(app, r)
        return r
    }

    /** Carry on a recording in the background (the player has let go of the connection): the file is added to. */
    fun continueInBackground(c: Context, r: Rec) {
        val app = c.applicationContext
        try { ContextCompat.startForegroundService(app, Intent(app, RecordService::class.java).putExtra("id", r.id).putExtra("channel", r.channel)) }
        catch (e: Exception) { finished(app, r.id) }
    }

    internal fun finished(c: Context, id: String) {
        list(c).firstOrNull { it.id == id }?.let { r ->
            val f = File(r.file)
            if (!f.exists() || f.length() < 512 * 1024) {
                f.delete(); save(c, list(c).filter { it.id != id })
                // (Not when you stopped it yourself a moment after it started.)
                if (System.currentTimeMillis() >= r.stop - OVERRUN_MS) note(c, "Couldn’t record ${r.title}: nothing came through from Dodgy Box")
            }
            else { upsert(c, r.copy(done = true, stop = System.currentTimeMillis())); RecordingAnalyzer.enqueue(c, r.file) }
        }
    }

    // ---------- Telling you ----------

    /** Something went wrong with a recording: said on the home screen next time it's up (nobody's watching at 3 in the morning). */
    @Synchronized internal fun note(c: Context, text: String) {
        val before = Prefs.string(c, "rec_note")?.split("\n").orEmpty()
        if (text !in before) Prefs.setString(c, "rec_note", (before + text).takeLast(3).joinToString("\n"))
        Diag.send(c, "record", text)
    }
    fun mention(a: android.app.Activity) {
        val n = Prefs.string(a, "rec_note") ?: return
        Prefs.setString(a, "rec_note", null)
        GlassUi.toast(a, n)
    }

    // ---------- One at a time ----------
    // Dodgy Box allows one connection. Recordings run a little over in case the programme does, but not into the next one.

    internal const val OVERRUN_MS = 2 * 60_000L

    /** When [r] should really stop: its extra minutes are given up if [others] has one waiting to start. */
    internal fun endOf(r: Rec, others: List<Rec>, now: Long): Long =
        if (others.any { it.id != r.id && !it.done && it.start <= now && it.stop > r.stop }) r.stop - OVERRUN_MS else r.stop

    /** Should [r] hold on for a moment, because one that's running is within three minutes of its proper end? */
    internal fun mustWait(r: Rec, others: List<Rec>, now: Long): Boolean =
        others.any { it.id != r.id && !it.done && it.start < r.start && it.stop < r.stop && it.stop - OVERRUN_MS - now in 1..3 * 60_000L }

    fun isRecording(r: Rec) = !r.done && System.currentTimeMillis() < r.stop
    /** Being recorded right now (started, not finished). */
    fun isCapturing(r: Rec) = !r.done && System.currentTimeMillis().let { it >= r.start && it < r.stop }

    /** After a restart, update or power cut: carry on recordings still in their slot, finish ones whose time is up. */
    fun recover(c: Context) {
        val now = System.currentTimeMillis()
        list(c).filter { !it.done && now >= it.start }.forEach { r -> if (now < r.stop) continueInBackground(c, r) else finished(c, r.id) }
    }

    // ---------- TiviMate's own recordings ----------
    // When recording goes through TiviMate (no provider login), TiviMate saves the file
    // to its Recordings folder. These are read and shown in My List alongside app recordings.

    private val VIDEO = setOf("ts", "mp4", "mkv", "avi", "m4v", "mov")

    /** True once the app can read other apps' files (All files access). */
    fun canReadExternal(): Boolean =
        Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager()

    /** Folders TiviMate may save recordings in (a custom one first, if set). */
    private fun tiviFolders(c: Context): List<File> {
        val ext = android.os.Environment.getExternalStorageDirectory()
        return buildList {
            Prefs.string(c, "tivi_rec_dir")?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
            add(File(ext, "Download/TiviMate/Recordings"))
            add(File(ext, "TiviMate/Recordings"))
            add(File(ext, "Movies/TiviMate"))
            add(File(ext, "Recordings"))
        }.distinct()
    }

    /** Video files TiviMate (or another recorder) has saved, newest first. */
    fun tiviMate(c: Context): List<Rec> {
        if (!canReadExternal()) return emptyList()
        val out = mutableListOf<Rec>()
        for (dir in tiviFolders(c)) {
            val files = try { dir.listFiles() } catch (e: Exception) { null } ?: continue
            for (f in files) {
                if (!f.isFile || f.extension.lowercase() !in VIDEO || f.length() < 512 * 1024) continue
                val base = f.nameWithoutExtension
                // TiviMate names files like "Channel - Programme - 2026-10-30".
                val parts = base.split(" - ", " _ ", "_-_").map { it.trim() }.filter { it.isNotBlank() }
                val channel = if (parts.size >= 2) parts[0] else "Recording"
                val title = if (parts.size >= 2) parts.drop(1).joinToString(" · ").removeSuffix(".") else base
                out += Rec("tm_" + (f.path.hashCode().toUInt().toString(16)), title.take(80), channel,
                    f.lastModified(), f.lastModified(), f.path, null, true)
            }
        }
        return out.sortedByDescending { it.start }
    }

    /** Everything to show in My List: app recordings and TiviMate's, newest first. */
    /** This person's recordings (older ones with no owner are shared), plus TiviMate's own. */
    fun shown(c: Context): List<Rec> {
        val me = ProfileManager.activeKey(c)
        return (list(c).filter { it.owner.isEmpty() || it.owner == me } + tiviMate(c)).distinctBy { it.file }.sortedByDescending { it.start }
    }
}

/** Saves live channels to the TV's storage, one stream per recording, until each ends. */
class RecordService : Service() {

    private val running = ConcurrentHashMap<String, Thread>()
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recordings", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Recording")
            .setContentText("Saving a programme from Dodgy Box")
            .setOngoing(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, 7, n, type)
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "minimal:record").apply {
            setReferenceCounted(false); acquire(6 * 3600_000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("id")
        if (intent?.getBooleanExtra("stop", false) == true) { id?.let { running.remove(it)?.interrupt() }; checkIdle(); return START_NOT_STICKY }
        val channel = intent?.getStringExtra("channel")
        if (id == null || channel == null || running.containsKey(id)) { checkIdle(); return START_NOT_STICKY }
        val t = Thread { record(id, channel) }
        running[id] = t
        t.start()
        return START_NOT_STICKY
    }

    private fun record(id: String, channel: String) {
        val app = applicationContext
        try {
            val rec = Recordings.list(app).firstOrNull { it.id == id } ?: return
            fun over() = System.currentTimeMillis() >= Recordings.endOf(rec, Recordings.list(app), System.currentTimeMillis()) || Thread.currentThread().isInterrupted
            // The channel list not answering once used to lose the whole recording: keep asking while the programme's on.
            var live: Xtream.Live? = null
            var unknown = 0
            while (live == null && !over()) {
                live = try { Xtream.findLive(app, channel).also { if (it == null) unknown++ } } catch (e: java.io.IOException) { null } catch (e: RuntimeException) { null }
                if (live != null) break
                if (unknown >= 3) { Recordings.note(app, "Couldn’t record ${rec.title}: Dodgy Box has no channel called $channel"); return }
                Thread.sleep(15_000)
            }
            val from = live ?: return
            while (Recordings.mustWait(rec, Recordings.list(app), System.currentTimeMillis()) && !over()) Thread.sleep(1_000)
            val out = FileOutputStream(File(rec.file), true)
            val buf = ByteArray(64 * 1024)
            out.use {
                // Keep going until the programme ends; reconnect if the stream drops.
                var misses = 0
                while (!over()) {
                    if ((File(rec.file).parentFile ?: Recordings.dir(app)).usableSpace < 300L * 1024 * 1024) {
                        Recordings.note(app, "${rec.title} stopped recording early: the storage is nearly full"); break
                    }
                    var got = 0L
                    var conn: HttpURLConnection? = null
                    try {
                        conn = URL(Xtream.liveUrl(app, from.id)).openConnection() as HttpURLConnection
                        conn.connectTimeout = 15_000; conn.readTimeout = 20_000
                        // The same player name as watching uses: servers often refuse anything that isn't a video player.
                        conn.setRequestProperty("User-Agent", Xtream.PLAYER_AGENT)
                        if (conn.responseCode !in 200..299) { Diag.send(app, "record", "recording \"${rec.title}\": HTTP ${conn.responseCode} (often: Dodgy Box allows one connection and something else is playing)"); throw java.io.IOException("HTTP ${conn.responseCode}") }
                        conn.inputStream.use { input ->
                            var checkAt = 0L
                            while (!Thread.currentThread().isInterrupted) {
                                val now = System.currentTimeMillis()
                                if (now > checkAt) { checkAt = now + 5_000; if (over()) break }
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n); got += n
                            }
                        }
                        if (!over()) Diag.send(app, "record", "recording \"${rec.title}\": stream ended early, reconnecting")
                    } catch (e: Exception) {
                        if (!over() && (misses < 3 || misses % 20 == 0)) Diag.send(app, "record", "recording \"${rec.title}\": stream dropped (${e.javaClass.simpleName}), reconnecting")
                    } finally { conn?.disconnect() }
                    if (over()) break
                    // A breather before asking again, longer each time nothing came (a server that closes at once was asked non-stop).
                    misses = if (got > 1_000_000) 0 else misses + 1
                    try { Thread.sleep(minOf(3_000L * (misses + 1), 20_000L)) } catch (ie: InterruptedException) { break }
                }
            }
        } catch (e: Exception) {
        } finally {
            Recordings.finished(app, id)
            running.remove(id)
            checkIdle()
        }
    }

    private fun checkIdle() {
        if (running.isEmpty()) { wake?.let { if (it.isHeld) it.release() }; stopSelf() }
    }

    override fun onDestroy() {
        running.values.forEach { it.interrupt() }
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "recordings"
        fun stop(c: Context, id: String) {
            try { c.startService(Intent(c, RecordService::class.java).putExtra("id", id).putExtra("stop", true)) } catch (e: Exception) {}
        }
    }
}
