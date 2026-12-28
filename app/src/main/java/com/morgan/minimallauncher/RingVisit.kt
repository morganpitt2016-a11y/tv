package com.morgan.minimallauncher

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * One sign-in to Ring, done on your phone. The phone opens Ring's own page in its browser, you sign in there, and Ring then
 * sends the browser on to an address holding a code that works once, and only together with the secret made here (that's
 * what stops anyone else using it). That address is all the TV is given: never your email or password. Ring refuses
 * sign-ins from inside other apps, a page shown on the TV included ("406"), so it has to be a real browser.
 */
internal class RingVisit(private val device: String, random: (Int) -> ByteArray = { n -> ByteArray(n).also { SecureRandom().nextBytes(it) } }) {
    private val secret = text(random(32))
    private val state = text(random(16))

    /** What the phone's page (docs/ring) needs to open Ring's page for this visit. Nothing in it is secret. */
    val phone = "&c=${text(MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()))}&s=$state&h=${URLEncoder.encode(device, "UTF-8")}"

    /** The address Ring sends you to once you're in. */
    fun isBack(url: String) = url == BACK || url.startsWith("$BACK?")

    /** The code in that address, or null if there isn't one or it belongs to some other visit. */
    fun code(url: String): String? {
        if (!isBack(url)) return null
        val said = try { URI(url).rawQuery } catch (e: Exception) { null }.orEmpty().split('&').filter { '=' in it }
            .associate { it.substringBefore('=') to try { URLDecoder.decode(it.substringAfter('='), "UTF-8") } catch (e: IllegalArgumentException) { "" } }
        return said["code"]?.takeIf { it.isNotBlank() && said["state"] == state }
    }

    /** What to send Ring to swap the code for this TV's pass. */
    fun swap(code: String) = form("client_id" to APP, "grant_type" to "authorization_code", "code" to code, "code_verifier" to secret, "redirect_uri" to BACK)

    companion object {
        const val SITE = "https://oauth.ring.com"
        const val APP = "ring_official_android"
        private const val BACK = "https://ring.com/signin/callback"
        private fun text(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        private fun form(vararg p: Pair<String, String>) = p.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
    }
}
