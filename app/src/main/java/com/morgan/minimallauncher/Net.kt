package com.morgan.minimallauncher

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Tiny HTTP helper for the widgets and ambient photos (blocking; call off the main thread). */
object Net {
    /** How the app introduces itself to every website it asks: the app's name only, nothing about who owns it. */
    const val USER_AGENT = "MinimalTVLauncher/1.0 (Android TV launcher)"

    fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 12_000): String {
        val conn = open(url, headers, timeoutMs)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }

    fun download(url: String, to: File, headers: Map<String, String> = emptyMap()): Boolean {
        val conn = open(url, headers, 20_000)
        val tmp = File(to.path + "." + Thread.currentThread().id + ".part")      // two asking for the same file mustn't share it
        return try {
            if (conn.responseCode !in 200..299) return false
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            tmp.renameTo(to)
        } catch (e: Exception) {
            false
        } finally {
            tmp.delete()          // half a download (once finished it has its own name)
            conn.disconnect()
        }
    }

    private fun open(url: String, headers: Map<String, String>, timeoutMs: Int): HttpURLConnection {
        var current = URL(url)
        // Follow redirects, including http -> https (HttpURLConnection won't by itself).
        repeat(5) {
            val conn = current.openConnection() as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", USER_AGENT)
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: return conn
                conn.disconnect()
                current = URL(current, loc)
            } else {
                return conn
            }
        }
        throw java.io.IOException("Too many redirects")
    }
}
