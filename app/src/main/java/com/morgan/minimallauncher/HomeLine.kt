package com.morgan.minimallauncher

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The home's own internet connection, for the few services that turn away anyone on a VPN (Ring answers "406"). Only what
 * asks for it goes this way; everything else on the TV stays on the VPN. Some VPN apps don't allow it, and then it's the VPN after all.
 */
internal object HomeLine {
    @Volatile private var refusedAt = 0L
    /** How the last one went, for the TV's log. */
    @Volatile var route = "not used yet"; private set

    /** The Wi-Fi or cable underneath, or null when there's no VPN on (so nothing to go round). */
    private fun under(c: Context): Network? {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return null
        val now = cm.getNetworkCapabilities(cm.activeNetwork ?: return null) ?: return null
        if (!now.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            val k = cm.getNetworkCapabilities(n)
            k != null && k.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) && k.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (k.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || k.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
    }

    /** [setUp] fills in the request; the answer is one that's connected, so nothing has been sent if the first way fails. */
    fun open(c: Context, url: String, setUp: (HttpURLConnection) -> Unit): HttpURLConnection {
        val u = URL(url)
        val n = if (refusedAt != 0L && SystemClock.elapsedRealtime() - refusedAt < 10 * 60_000L) null else under(c)
        if (n != null) {
            val conn = n.openConnection(u) as HttpURLConnection
            try { setUp(conn); conn.connect(); route = "straight out"; return conn }
            catch (e: IOException) { conn.disconnect(); refusedAt = SystemClock.elapsedRealtime(); route = "through the VPN (${e.javaClass.simpleName} ${e.message.orEmpty().take(60)})" }
        } else if (refusedAt == 0L) route = "the usual way"
        return (u.openConnection() as HttpURLConnection).also(setUp)
    }
}
