package com.morgan.minimallauncher

import android.content.Context
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * An Xbox plugged into the same TV, as a tile on the home screen. No box plugged into a TV may tell it to change input,
 * so this wakes the Xbox over the home network instead: as it comes on, the Xbox pulls the TV to itself.
 * The Xbox gives out the ID it wakes to when asked, so there is nothing to type in.
 */
object Xbox {
    /** Stands in for a package name, so the tile can be moved, added to the bar and hidden like any app. */
    const val PKG = "xbox"
    const val SHOW = "xbox_show"
    private const val KEY_ID = "xbox_id"
    private const val KEY_IP = "xbox_ip"
    /** The TV socket it's plugged into, if someone chose one in Settings ("HDMI_1"); otherwise the TV's own name for each says. */
    const val HDMI = "xbox_hdmi"
    private const val PORT = 5050
    private const val EVERYONE = "255.255.255.255"

    class Found(val id: String, val ip: String)

    fun known(c: Context) = Prefs.string(c, KEY_ID) != null
    fun here(c: Context) = known(c) && Prefs.bool(c, SHOW, true)

    fun entry(c: Context): AppEntry {
        val app = c.applicationContext
        return AppEntry("Xbox", PKG, { BitmapDrawable(app.resources, BrandTiles.draw(app, PKG, 144, 144)) },
            Intent(app, XboxActivity::class.java))
    }

    /** Looks for an Xbox on this network and remembers it. [fresh] runs (on the main thread) only when it's a new one. */
    fun look(c: Context, fresh: () -> Unit) {
        val app = c.applicationContext
        Bg.run {
            val x = find(2_500) ?: return@run
            val new = !known(app)
            remember(app, x)
            if (new) { AppListHelper.invalidate(); Handler(Looper.getMainLooper()).post(fresh) }
        }
    }

    private fun remember(c: Context, x: Found) { Prefs.setString(c, KEY_ID, x.id); Prefs.setString(c, KEY_IP, x.ip) }

    /** Asks everyone on the network, a few times over (broadcasts get lost), until an Xbox that is on answers. */
    fun find(ms: Long): Found? = try {
        DatagramSocket().use { s ->
            s.broadcast = true; s.soTimeout = 400
            val end = SystemClock.uptimeMillis() + ms
            var found: Found? = null
            while (found == null && SystemClock.uptimeMillis() < end) {
                s.send(DatagramPacket(ASK, ASK.size, InetAddress.getByName(EVERYONE), PORT))
                val p = DatagramPacket(ByteArray(4096), 4096)
                try {
                    s.receive(p)
                    val id = idIn(p.data.copyOf(p.length)); val ip = p.address.hostAddress
                    if (id != null && ip != null) found = Found(id, ip)
                } catch (_: SocketTimeoutException) {}
            }
            found
        }
    } catch (_: Exception) { null }

    /** One go at waking it: straight to where it was last, and to everyone in case its address has changed. */
    fun wake(c: Context) {
        val id = Prefs.string(c, KEY_ID) ?: return
        val b = wakeMessage(id)
        try {
            DatagramSocket().use { s ->
                s.broadcast = true
                for (to in listOfNotNull(Prefs.string(c, KEY_IP), EVERYONE)) s.send(DatagramPacket(b, b.size, InetAddress.getByName(to), PORT))
            }
        } catch (_: Exception) {}
    }

    /** Asks an LG TV to change to the Xbox, which works whether or not the Xbox has only just come on. */
    fun show(c: Context, asking: () -> Unit): LgTv.Said {
        LgTv.why = null
        val said = try { LgTv.switchTo(c.applicationContext, asking) { input(it, Prefs.string(c, HDMI)) } } catch (_: Exception) { LgTv.Said.FAILED }
        Diag.send(c, "lg", "$said ${LgTv.why.orEmpty()}")
        return said
    }

    /** The one that was chosen, or the one the TV says is a games console, or HDMI 1. */
    internal fun input(all: List<LgTv.Input>, chosen: String?): LgTv.Input? =
        all.firstOrNull { it.id == chosen }
            ?: all.firstOrNull { it.label.contains("xbox", true) }
            ?: all.firstOrNull { it.id == "HDMI_1" }

    // ---------- The Xbox's own messages ----------

    /** "Who's there?" */
    internal val ASK = byteArrayOf(0xDD.toByte(), 0, 0, 10, 0, 0, 0, 0, 0, 0, 0, 3, 0, 0, 0, 2)

    /** "Wake up, [id]." */
    internal fun wakeMessage(id: String): ByteArray {
        val name = id.toByteArray(Charsets.US_ASCII)
        val body = byteArrayOf((name.size shr 8).toByte(), name.size.toByte()) + name + 0.toByte()
        return byteArrayOf(0xDD.toByte(), 2, (body.size shr 8).toByte(), body.size.toByte(), 0, 0) + body
    }

    /** The ID in an Xbox's answer: the name on the certificate it sends. */
    private fun idIn(answer: ByteArray): String? {
        if (answer.size < 2 || answer[0] != 0xDD.toByte() || answer[1] != 1.toByte()) return null
        val at = (0 until answer.size - 1).firstOrNull { answer[it] == 0x30.toByte() && answer[it + 1] == 0x82.toByte() } ?: return null
        return try {
            val cert = java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(java.io.ByteArrayInputStream(answer, at, answer.size - at)) as java.security.cert.X509Certificate
            idFrom(cert.subjectX500Principal.name)
        } catch (_: Exception) { null }
    }

    internal fun idFrom(subject: String) = Regex("CN=([0-9A-Fa-f]{16})(?![0-9A-Fa-f])").find(subject)?.groupValues?.get(1)
}
