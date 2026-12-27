package com.morgan.minimallauncher

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * ESPN's public scores feed. The same feed answers at two addresses: the usual one refuses anyone on a VPN (HTTP 403,
 * which left the Sport tab empty), the other doesn't - so that one is asked first and the usual one is the spare.
 */
object EspnFeed {
    private val HOSTS = listOf("site.web.api.espn.com", "site.api.espn.com")
    @Volatile private var working = HOSTS[0]

    /** [path] is everything after "/apis/". Call off the main thread. */
    fun get(path: String, timeoutMs: Int = 12_000): String {
        var last: Exception? = null
        for (host in listOf(working) + (HOSTS - working)) {
            try {
                return Net.get("https://$host/apis/$path", timeoutMs = timeoutMs).also { working = host }
            } catch (e: Exception) {
                last = e
                if (!worthAskingElsewhere(e.message)) break
            }
        }
        throw last ?: java.io.IOException("No answer")
    }

    /** "Not found" or "bad request" is the feed's real answer; anything else may be that address refusing or failing. */
    fun worthAskingElsewhere(error: String?) = error != "HTTP 404" && error != "HTTP 400"

    /** The months ("202612") touched by a stretch of time: football no longer takes from-to dates, but every sport takes a month. */
    fun months(from: Long, to: Long): List<String> {
        val utc = TimeZone.getTimeZone("UTC")
        val name = SimpleDateFormat("yyyyMM", Locale.US).apply { timeZone = utc }
        val c = Calendar.getInstance(utc, Locale.US).apply {
            timeInMillis = from
            set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val out = ArrayList<String>()
        while (c.timeInMillis <= to) { out.add(name.format(Date(c.timeInMillis))); c.add(Calendar.MONTH, 1) }
        return out
    }
}
