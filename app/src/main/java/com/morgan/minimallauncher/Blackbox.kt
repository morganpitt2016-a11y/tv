package com.morgan.minimallauncher

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * The restart recorder. The crash log only sees this app crashing; it can't see Android closing the app, or the whole
 * TV going off. So while "Share with Claude" is on, a small note of how the TV is doing (memory, heat, which of our
 * screens is up) is kept on the TV every half minute. After a restart, the last few minutes before it are sent with
 * Android's own reason. Nothing about other apps is noted, and nothing is kept while the switch is off.
 */
object Blackbox {
    private const val EVERY_MS = 30_000L
    private const val KEEP = 20                      // ten minutes
    private const val MAX_PENDING = 20_000

    data class Beat(val at: Long, val up: Long, val text: String)
    data class Saved(val boot: Int, val beats: List<Beat>)

    @Volatile private var running = false
    private var reported = false

    private fun notes(c: Context) = AtomicFile(File(c.noBackupFilesDir, "blackbox.txt"))
    private fun pending(c: Context) = AtomicFile(File(c.noBackupFilesDir, "blackbox_pending.txt"))

    /** Start noting (if Share with Claude is on). Safe to call again. */
    @Synchronized fun start(c: Context) {
        if (running || !Diag.enabled(c)) return
        running = true
        val app = c.applicationContext
        thread(isDaemon = true, name = "blackbox") {
            try {
                if (!reported) { reported = true; try { reportLast(app) } catch (e: Exception) {} }
                val boot = bootCount(app)
                val beats = ArrayDeque<Beat>()
                while (Diag.enabled(app)) {
                    try {
                        beats.addLast(Beat(System.currentTimeMillis(), SystemClock.elapsedRealtime(), state(app)))
                        while (beats.size > KEEP) beats.removeFirst()
                        write(notes(app), encode(Saved(boot, beats.toList())))
                    } catch (e: Exception) {}
                    Thread.sleep(EVERY_MS)
                }
                notes(app).delete(); pending(app).delete()
            } catch (e: InterruptedException) {
            } finally { running = false }
        }
    }

    /** What happened last time, kept on the TV until it has really been sent (the Wi-Fi is often not back yet). */
    private fun reportLast(app: Context) {
        val prev = read(notes(app))?.let { decode(it) }
        if (prev != null) {
            val since = prev.beats.lastOrNull()?.at ?: 0L
            val now = report(prev, bootCount(app), SystemClock.elapsedRealtime(), System.currentTimeMillis(), exits(app, since), bootReason())
            write(pending(app), listOfNotNull(read(pending(app)), now).joinToString("\n\n").takeLast(MAX_PENDING))
        }
        val text = read(pending(app)) ?: return
        Diag.sendSure(app, "restart", text) { pending(app).delete() }
    }

    // ---------- What is noted ----------

    private fun state(c: Context): String {
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val swap = try { File("/proc/meminfo").readLines().firstOrNull { it.startsWith("SwapFree") }?.filter { it.isDigit() }?.toLong()?.div(1024) } catch (e: Exception) { null }
        val ours = try { File("/proc/self/statm").readText().split(" ")[1].toLong() * 4 / 1024 } catch (e: Exception) { null }
        val heat = if (Build.VERSION.SDK_INT >= 29) try { (c.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus } catch (e: Exception) { null } else null
        val vpn = try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } catch (e: Exception) { null }
        return listOfNotNull(
            "${mi.availMem / 1_048_576} MB free" + if (mi.lowMemory) " (LOW)" else "",
            swap?.let { "swap $it MB free" },
            ours?.let { "launcher $it MB" },
            heat?.let { "heat $it/6" },
            when (vpn) { true -> "VPN on"; false -> "VPN off"; null -> "no network" },
            if (LiveSubtitles.busy()) "making subtitles" else null,
            Foreground.activity?.javaClass?.simpleName ?: "none of our screens",
        ).joinToString(", ")
    }

    private fun bootCount(c: Context) = try { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1) } catch (e: Exception) { -1 }

    /** Why the TV itself last started, where the TV lets apps read it (often blank). */
    private fun bootReason(): String = listOf("sys.boot.reason", "ro.boot.bootreason").firstNotNullOfOrNull { name ->
        try { Runtime.getRuntime().exec(arrayOf("getprop", name)).inputStream.bufferedReader().use { it.readText() }.trim().ifEmpty { null } } catch (e: Exception) { null }
    } ?: ""

    /** Android's own reasons for the launcher closing since [since] (Android 11 and later). */
    private fun exits(c: Context, since: Long): List<String> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return try {
            am.getHistoricalProcessExitReasons(c.packageName, 0, 5).filter { it.timestamp >= since - 60_000 }.map {
                "${clock(it.timestamp)}  ${exitName(it.reason)} (status ${it.status}, using ${it.rss / 1024} MB)" + (it.description?.let { d -> " - $d" } ?: "")
            }
        } catch (e: Exception) { emptyList() }
    }

    // ---------- Words and storage (no Android needed, so they can be tested) ----------

    internal fun exitName(reason: Int) = when (reason) {
        1 -> "closed itself"
        2 -> "stopped by a signal"
        3 -> "closed by Android: out of memory"
        4 -> "crashed"
        5 -> "crashed in native code"
        6 -> "stopped responding"
        7 -> "failed to start"
        8 -> "permissions changed"
        9 -> "closed by Android: using too much"
        10 -> "closed on request"
        11 -> "user stopped"
        12 -> "something it relied on closed"
        13 -> "closed by Android: other"
        14 -> "frozen by Android"
        15 -> "app changed"
        16 -> "app updated"
        else -> "reason $reason"
    }

    internal fun encode(s: Saved): String =
        (listOf(s.boot.toString()) + s.beats.map { "${it.at}\t${it.up}\t${it.text.replace('\n', ' ').replace('\t', ' ')}" }).joinToString("\n")

    /** Null if there is nothing usable (never written, or cut short by the power going). */
    internal fun decode(text: String): Saved? {
        val lines = text.split("\n")
        val boot = lines[0].trim().toIntOrNull() ?: return null
        val beats = lines.drop(1).mapNotNull { l ->
            val p = l.split("\t", limit = 3)
            if (p.size < 3) null else Beat(p[0].toLongOrNull() ?: return@mapNotNull null, p[1].toLongOrNull() ?: return@mapNotNull null, p[2])
        }
        return if (beats.isEmpty()) null else Saved(boot, beats)
    }

    internal fun wholeTvRestarted(prev: Saved, boot: Int, up: Long): Boolean =
        if (prev.boot >= 0 && boot >= 0) boot != prev.boot else up < prev.beats.last().up

    internal fun report(prev: Saved, boot: Int, up: Long, now: Long, exits: List<String>, bootReason: String): String {
        val last = prev.beats.last()
        val whole = wholeTvRestarted(prev, boot, up)
        val sb = StringBuilder()
        sb.append(if (whole) "THE WHOLE TV RESTARTED" else "ONLY THE LAUNCHER RESTARTED").append(" · back at ${clock(now)}, last note ${clock(last.at)}\n")
        if (whole) sb.append("TV on for ${up / 1000} s now; it had been on for ${last.up / 60_000} min. Start reason: ${bootReason.ifEmpty { "not given" }}\n")
        sb.append("Android's reason: ").append(if (exits.isEmpty()) "none given" else exits.joinToString("\n  ", "\n  ")).append("\n")
        sb.append("Before it:")
        prev.beats.forEach { sb.append("\n  ${clock(it.at)}  ${it.text}") }
        return sb.toString()
    }

    private fun clock(at: Long) = SimpleDateFormat("d MMM HH:mm:ss", Locale.UK).format(Date(at))

    private fun read(f: AtomicFile): String? = try { String(f.readFully()).ifBlank { null } } catch (e: Exception) { null }

    private fun write(f: AtomicFile, text: String) {
        val out = f.startWrite()
        try { out.write(text.toByteArray()); f.finishWrite(out) } catch (e: Exception) { f.failWrite(out); throw e }
    }
}
