package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RingVisitTest {
    private val visit = RingVisit("a-device") { n -> ByteArray(n) { it.toByte() } }
    private val state = Regex("&s=([^&]+)").find(visit.phone)!!.groupValues[1]

    @Test fun theSecretMatchesWhatThePhoneWasGiven() {
        val secret = Regex("code_verifier=([^&]+)").find(visit.swap("x"))!!.groupValues[1]
        val shown = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()))
        assertTrue(visit.phone.startsWith("&c=$shown&s="))
        assertTrue(visit.phone.endsWith("&h=a-device"))
        assertFalse(visit.phone.contains(secret))
        assertEquals(43, secret.length)
    }

    @Test fun onlyTakesTheCodeFromThisVisit() {
        assertEquals("a+b/c", visit.code("https://ring.com/signin/callback?code=a%2Bb%2Fc&state=$state"))
        assertNull(visit.code("https://ring.com/signin/callback?code=abc&state=somebody-else"))
        assertNull(visit.code("https://ring.com/signin/callback?error=denied&state=$state"))
        assertNull(visit.code("https://ring.com/signin/callback"))
        assertNull(visit.code("https://ring.com.example.org/signin/callback?code=abc&state=$state"))
        assertFalse(visit.isBack("https://ring.com/signin/callbacks?code=abc"))
    }

    @Test fun everyVisitIsDifferent() = assertFalse(RingVisit("a").phone == RingVisit("a").phone)
}
