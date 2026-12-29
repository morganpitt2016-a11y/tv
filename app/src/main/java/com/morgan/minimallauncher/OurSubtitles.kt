package com.morgan.minimallauncher

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Morgan's Subtitles, for films and episodes whose files don't have any - made on the TV itself from the film's own
 * dialogue (see [LiveSubtitles]), so they're always for the film you're watching.
 *
 * A film the TVs have already done is instant: this TV's own copy first, then the shared library (every TV adds the
 * films it finishes, so each one is only ever worked out once).
 */
object OurSubtitles {
    /** [voice]: which colour (see [Voices]), 0 for white. [sound]: a caption for a sound, not words. [sung]: words of a song. */
    data class Line(val start: Long, val end: Long, val text: String, val voice: Int = 0, val sound: Boolean = false, val sung: Boolean = false)

    /** New lines for a stretch replace the ones already there (read again after a rewind) - words for words, sounds for sounds. */
    fun merge(old: List<Line>, new: List<Line>): List<Line> {
        if (new.isEmpty()) return old
        val from = new.minOf { it.start }; val to = new.maxOf { it.end }; val sound = new[0].sound
        return (old.filter { it.sound != sound || it.start !in from until to } + new).sortedBy { it.start }
    }

    /** With sounds and voice colours, a film is kept a second time under this name: TVs without them still read the plain one. */
    private fun rich(k: String) = "$k-plus"

    private const val LIB = "https://ligqohydmupgahmlxqvy.supabase.co/rest/v1/subtitle_library"
    private const val LIBKEY = "sb_publishable_q0N-x_5djDRRq3ZHLfGAqQ_8_4_939Y"
    /** Everything we make is filed under this prefix - nothing else (old downloads) is ever read again. */
    private const val PREFIX = "gen"
    /** Made with the better model (2) or the one before (1): films done with the old one are done again, not reused. */
    private fun generation(m: SubtitleModel.Model?) = if (m == SubtitleModel.Model.MOONSHINE) "${PREFIX}1-" else "${PREFIX}2-"

    /** The film's key: its exact TMDB id when the provider gave one, otherwise its name and year. */
    fun key(title: String, year: Int, season: Int, episode: Int, tmdb: Int?, model: SubtitleModel.Model?): String {
        val gen = generation(model)
        val ep = if (season > 0) "-s${season}e$episode" else ""
        if (tmdb != null) return "${gen}tmdb$tmdb$ep-en"
        val t = title.lowercase().replace(Regex("\\s*[(\\[](19|20)\\d\\d[)\\]]\\s*$"), "").replace(Regex("[^a-z0-9]+"), "")
        return "$gen$t${if (season > 0) ep else "-${if (year > 0) year else 0}"}-en"
    }

    private fun file(c: Context, k: String) = File(c.filesDir, "subs/$k.srt")

    /** A finished film's subtitles, if this TV or the library already has them. Off the main thread. */
    fun findSaved(c: Context, k: String): List<Line>? {
        // A TV on the lighter model still takes the better one's work when another TV has done this film.
        if (k.startsWith("${PREFIX}1-")) findSaved(c, k.replaceFirst("${PREFIX}1-", "${PREFIX}2-"))?.let { return it }
        for (name in listOf(rich(k), k)) {
            val f = file(c, name)
            if (f.exists()) parse(f.readText()).takeIf { l -> l.count { !it.sound } >= 20 }?.let { return it }
            libGet(name)?.let { srt -> val l = parse(srt); if (l.count { !it.sound } >= 20) { save(f, srt); return l } }
        }
        return null
    }

    /** A film the TV has finished: kept here and shared with your other TVs. Off the main thread. */
    fun store(c: Context, k: String, lines: List<Line>) {
        val words = lines.filter { !it.sound }
        if (words.size < 20) return
        val srt = toSrt(words.map { it.copy(voice = 0, sung = false) })
        save(file(c, k), srt)
        libPut(k, "en", srt)
        if (lines.any { it.sound || it.sung || it.voice > 0 }) { val more = toSrt(lines); save(file(c, rich(k)), more); libPut(rich(k), "en", more) }
    }

    /** Once: the old downloaded subtitles (some were another film's) are cleared off this TV. */
    fun clearOldDownloads(c: Context) {
        if (Prefs.bool(c, "subs_old_cleared", false)) return
        try { File(c.filesDir, "subs").listFiles()?.filter { !it.name.startsWith(PREFIX) }?.forEach { it.delete() } } catch (_: Exception) {}
        // The old OpenSubtitles key and account aren't used any more: off the TV.
        listOf("os_api_key", "os_user", "os_pass", "os_token", "os_token_at").forEach { Prefs.setString(c, it, null) }
        Prefs.setBool(c, "subs_old_cleared", true)
    }

    // ---------- The shared library ----------

    private fun read(conn: HttpURLConnection): String {
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()
        if (code !in 200..299) throw java.io.IOException("HTTP $code")
        return text
    }

    private fun libGet(k: String): String? = try {
        val conn = URL("$LIB?key=eq.${URLEncoder.encode(k, "UTF-8")}&select=srt").openConnection() as HttpURLConnection
        conn.connectTimeout = 6000; conn.readTimeout = 12_000
        conn.setRequestProperty("apikey", LIBKEY); conn.setRequestProperty("User-Agent", Net.USER_AGENT)
        val a = org.json.JSONArray(read(conn))
        if (a.length() > 0) a.getJSONObject(0).getString("srt") else null
    } catch (e: Exception) { null }

    private fun libPut(k: String, lang: String, srt: String) {
        try {
            val conn = URL(LIB).openConnection() as HttpURLConnection
            conn.connectTimeout = 6000; conn.readTimeout = 12_000; conn.requestMethod = "POST"; conn.doOutput = true
            conn.setRequestProperty("apikey", LIBKEY); conn.setRequestProperty("User-Agent", Net.USER_AGENT)
            conn.setRequestProperty("Content-Type", "application/json"); conn.setRequestProperty("Prefer", "return=minimal,resolution=ignore-duplicates")
            conn.outputStream.use { it.write(JSONObject().put("key", k).put("lang", lang).put("srt", srt.take(590_000)).put("source", "made-on-tv").toString().toByteArray()) }
            read(conn)
        } catch (_: Exception) {}
    }

    private fun save(f: File, srt: String) { try { f.parentFile?.mkdirs(); f.writeText(srt) } catch (_: Exception) {} }

    // ---------- SRT ----------

    private val TIME = Regex("(\\d+):(\\d+):(\\d+)[,.](\\d+)\\s*-->\\s*(\\d+):(\\d+):(\\d+)[,.](\\d+)")

    private val VOICE = Regex("<voice(\\d)>")

    fun parse(srt: String): List<Line> {
        val out = ArrayList<Line>()
        for (block in srt.replace("\r", "").removePrefix("﻿").split(Regex("\n\\s*\n"))) {
            val ls = block.trim().lines()
            val ti = ls.indexOfFirst { TIME.containsMatchIn(it) }
            if (ti < 0) continue
            val m = TIME.find(ls[ti])!!.groupValues
            fun ms(o: Int) = m[o].toLong() * 3_600_000 + m[o + 1].toLong() * 60_000 + m[o + 2].toLong() * 1000 + m[o + 3].padEnd(3, '0').take(3).toLong()
            val raw = ls.drop(ti + 1).joinToString("\n")
            val text = raw.replace(Regex("<[^>]*>|\\{\\\\[^}]*\\}"), "").trim()
            if (text.isNotEmpty()) out += Line(ms(1), ms(5), text, VOICE.find(raw)?.groupValues?.get(1)?.toInt() ?: 0, raw.startsWith("<sound>"), "<sung>" in raw)
        }
        return out.sortedBy { it.start }
    }

    fun toSrt(lines: List<Line>): String {
        fun t(ms: Long) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
        val sb = StringBuilder()
        lines.sortedBy { it.start }.forEachIndexed { i, l -> sb.append(i + 1).append('\n').append(t(l.start)).append(" --> ").append(t(l.end)).append('\n')
            .append(if (l.sound) "<sound>" else "").append(if (l.voice > 0) "<voice${l.voice}>" else "").append(if (l.sung) "<sung>" else "").append(l.text).append("\n\n") }
        return sb.toString()
    }
}
