package com.morgan.minimallauncher

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Upcoming events from a calendar's private iCal (.ics) link - e.g.
 * Google Calendar › Settings › your calendar › "Secret address in iCal
 * format", or iCloud's public calendar link. Read-only; refreshed every
 * 30 minutes. Repeating events are expanded, less any dates taken out of them.
 */
object CalendarFeed {
    private const val PREFS = "calendar"
    private const val MAX_AGE = 30 * 60 * 1000L
    private val main = Handler(Looper.getMainLooper())

    data class Event(val title: String, val start: Long, val allDay: Boolean)

    @Volatile private var events: List<Event> = emptyList()
    @Volatile private var fetchedAt = 0L

    fun getUrl(c: Context): String? = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("url", null)?.takeIf { it.isNotBlank() }

    fun setUrl(c: Context, url: String?) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("url", url?.trim()).apply()
        fetchedAt = 0L
        events = emptyList()
    }

    /** Events from now on (all-day events from today), soonest first. Main-thread callback. */
    fun upcoming(c: Context, done: (List<Event>?) -> Unit) {
        val url = getUrl(c) ?: run { done(null); return }
        if (System.currentTimeMillis() - fetchedAt < MAX_AGE) { done(filtered()); return }
        Thread {
            val list = try {
                parse(Net.get(url.replaceFirst("webcal://", "https://")))
            } catch (e: Exception) { null }
            if (list != null) { events = list; fetchedAt = System.currentTimeMillis() }
            main.post { done(if (list == null && events.isEmpty()) null else filtered()) }
        }.start()
    }

    private fun filtered(): List<Event> {
        val now = System.currentTimeMillis()
        val today = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return events.filter { if (it.allDay) it.start >= today else it.start >= now - 15 * 60_000 }.sortedBy { it.start }
    }

    /** "Today 18:30", "Tomorrow", "Sat 09:00"… */
    fun whenText(c: Context, e: Event): String {
        val cal = Calendar.getInstance()
        val today = cal.get(Calendar.DAY_OF_YEAR) to cal.get(Calendar.YEAR)
        cal.add(Calendar.DAY_OF_YEAR, 1)
        val tomorrow = cal.get(Calendar.DAY_OF_YEAR) to cal.get(Calendar.YEAR)
        val ev = Calendar.getInstance().apply { timeInMillis = e.start }
        val day = ev.get(Calendar.DAY_OF_YEAR) to ev.get(Calendar.YEAR)
        val dayText = when (day) {
            today -> "Today"
            tomorrow -> "Tomorrow"
            else -> SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(ev.time)
        }
        if (e.allDay) return dayText
        val time = android.text.format.DateFormat.getTimeFormat(c).format(ev.time)
        return "$dayText $time"
    }

    // ---------- iCal parsing ----------

    private class Raw {
        var uid = ""; var title = ""; var start: Pair<Long, Boolean>? = null; var zone: TimeZone = TimeZone.getDefault()
        var rrule: String? = null; var cancelled = false; var replaces: Long? = null; val without = HashSet<Long>()
    }

    internal fun parse(text: String, now: Long = System.currentTimeMillis()): List<Event> {
        // Unfold continuation lines (RFC 5545 §3.1).
        val lines = text.replace("\r\n", "\n").replace("\n ", "").replace("\n\t", "").split("\n")
        val horizon = now + 60L * 24 * 3600 * 1000
        val past = now - 24L * 3600 * 1000
        val all = ArrayList<Raw>()
        var e: Raw? = null
        var alarm = false          // an event's own reminder has a title and times too
        for (line in lines) {
            val r = e
            when {
                line == "BEGIN:VEVENT" -> { e = Raw(); alarm = false }
                r == null -> {}
                line == "END:VEVENT" -> { all += r; e = null }
                line == "BEGIN:VALARM" -> alarm = true
                line == "END:VALARM" -> alarm = false
                alarm -> {}
                line.startsWith("UID") -> r.uid = line.substringAfter(':').trim()
                line.startsWith("SUMMARY") -> r.title = unescape(line.substringAfter(':'))
                line.startsWith("DTSTART") -> { r.start = parseDate(line); r.zone = zoneOf(line) }
                line.startsWith("RRULE:") -> r.rrule = line.removePrefix("RRULE:")
                line.startsWith("STATUS:") -> r.cancelled = line.substringAfter(':').trim().equals("CANCELLED", true)
                line.startsWith("RECURRENCE-ID") -> r.replaces = parseDate(line)?.first
                line.startsWith("EXDATE") -> line.substringAfter(':').split(",").forEach { d -> parseDate(line.substringBefore(':') + ":" + d)?.let { r.without += it.first } }
            }
        }
        // One date of a repeating event moved or called off comes as an event of its own: the original date goes.
        val replaced = all.filter { it.replaces != null }.map { it.uid to it.replaces }.toSet()
        val out = ArrayList<Event>()
        for (r in all) {
            val s = r.start ?: continue
            if (r.cancelled) continue
            for (t in occurrences(s.first, r.rrule, past, horizon, r.zone))
                if (t !in r.without && (r.replaces != null || (r.uid to t) !in replaced)) out += Event(r.title.ifBlank { "Event" }, t, s.second)
        }
        return out.filter { it.start in past..horizon }
    }

    private val WEEKDAYS = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
    private fun weekday(c: Calendar) = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7          // Monday is 0

    /** When a repeating event falls, by the clock where it was made (so 9:00 stays 9:00 when the clocks change). */
    internal fun occurrences(first: Long, rrule: String?, from: Long, to: Long, zone: TimeZone = TimeZone.getDefault()): List<Long> {
        if (rrule == null) return listOf(first)
        val parts = rrule.trim().split(";").associate { it.substringBefore('=') to it.substringAfter('=') }
        val field = when (parts["FREQ"]) {
            "DAILY" -> Calendar.DAY_OF_YEAR
            "WEEKLY" -> Calendar.WEEK_OF_YEAR
            "MONTHLY" -> Calendar.MONTH
            "YEARLY" -> Calendar.YEAR
            else -> return listOf(first)
        }
        val interval = parts["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        // "Until the 5th" includes the 5th.
        val until = parts["UNTIL"]?.let { u -> parseDate("X:$u")?.let { if (it.second) it.first + 86_399_999L else it.first } } ?: Long.MAX_VALUE
        var left = parts["COUNT"]?.toIntOrNull() ?: Int.MAX_VALUE
        // "MO", or "2TU" (the second Tuesday), or "-1FR" (the last Friday).
        val days = parts["BYDAY"]?.split(",")?.mapNotNull { d ->
            val at = WEEKDAYS.indexOf(d.trim().takeLast(2))
            if (at < 0) null else (d.trim().dropLast(2).removePrefix("+").toIntOrNull() ?: 0) to at
        }.orEmpty()
        val monthDays = parts["BYMONTHDAY"]?.split(",")?.mapNotNull { it.trim().toIntOrNull() }.orEmpty()
        val nth = parts["BYSETPOS"]?.toIntOrNull()
        fun start() = Calendar.getInstance(zone).apply { timeInMillis = first }
        val day = start().get(Calendar.DAY_OF_MONTH)
        /** Every time in the month [c] is in. */
        fun month(c: Calendar): List<Long> {
            val last = c.getActualMaximum(Calendar.DAY_OF_MONTH)
            val on = when {
                days.isNotEmpty() -> (1..last).filter { d ->
                    c.set(Calendar.DAY_OF_MONTH, d); val w = weekday(c)
                    days.any { (n, at) -> at == w && (n == 0 || n == (d - 1) / 7 + 1 || n == -((last - d) / 7 + 1)) }
                }
                monthDays.isNotEmpty() -> monthDays.map { if (it < 0) last + 1 + it else it }.filter { it in 1..last }.sorted()
                else -> listOf(day).filter { it <= last }          // the 31st: only months that have one
            }.let { l -> if (nth == null) l else listOfNotNull(l.getOrNull(if (nth > 0) nth - 1 else l.size + nth)) }
            return on.map { c.set(Calendar.DAY_OF_MONTH, it); c.timeInMillis }
        }
        val result = ArrayList<Long>()
        for (i in 0 until 20_000) {
            // Each counted from the first date, never from the one before: 31 Jan, 28 Feb, then 28 March for ever was the old way.
            val c = start()
            if (field == Calendar.MONTH || field == Calendar.YEAR) c.set(Calendar.DAY_OF_MONTH, 1)
            c.add(field, i * interval)
            if (c.timeInMillis - 32 * 86_400_000L > minOf(to, until)) break
            val some = when (field) {
                Calendar.DAY_OF_YEAR -> if (days.isEmpty() || days.any { it.second == weekday(c) }) listOf(c.timeInMillis) else emptyList()
                Calendar.WEEK_OF_YEAR -> if (days.isEmpty()) listOf(c.timeInMillis) else {
                    val here = weekday(c)
                    days.map { it.second }.distinct().sorted().map { d -> (c.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, d - here) }.timeInMillis }
                }
                else -> month(c)
            }
            for (t in some) {
                if (t < first) continue
                if (left <= 0 || t > until || t > to) return result
                left--
                if (t >= from) result += t
            }
        }
        return result
    }

    private fun zoneOf(line: String): TimeZone {
        if (line.trim().endsWith("Z")) return TimeZone.getTimeZone("UTC")
        val id = Regex("TZID=\"?([^;:\"]+)").find(line.substringBefore(':'))?.groupValues?.get(1) ?: return TimeZone.getDefault()
        return TimeZone.getTimeZone(id)
    }

    /** Returns (millis, allDay). */
    private fun parseDate(line: String): Pair<Long, Boolean>? = try {
        val value = line.substringAfter(':').trim()
        if (value.length == 8) {
            val f = SimpleDateFormat("yyyyMMdd", Locale.US)
            f.parse(value)!!.time to true
        } else {
            val f = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US)
            f.timeZone = zoneOf(line)
            f.parse(value.removeSuffix("Z"))!!.time to false
        }
    } catch (e: Exception) { null }

    private fun unescape(s: String) = s.replace("\\,", ",").replace("\\;", ";").replace("\\n", " ").replace("\\\\", "\\")
}
