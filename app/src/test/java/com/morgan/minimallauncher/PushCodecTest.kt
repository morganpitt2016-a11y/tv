package com.morgan.minimallauncher

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class PushCodecTest {
    private fun b(s: String) = java.util.Base64.getUrlDecoder().decode(s)
    // Locked by a different program (Node's own crypto), with throwaway keys made for this test.
    private val keys = PushCodec.Keys(b("Ew0HPf1k_2sa0jGdVI-rfy3D6vTRllHgz502Oh0HzNU"), b("BCMArFAcAOC9XFd9vI-ClwrXkXHScYVSyvTLW2F961LFJ10LAlA2xlrNAt4vYMzwvQiVP2bgc8KTgpcHUm4J8Vs"), b("-w1ZZ7nEawy93-SRng2Vag"))
    private val salt = b("CMURcBsanopHWFXbS7yRSQ")
    private val sender = b("BP4tmzHz-diKW98TjLwJYlBRanrRpjj23x1A8PWBxUUBqA99iH8YzilkBeTb9nzyhYkte1YxdHrcs8Fc0E-sAPg")
    private val locked = b("YsRoRkYyIq30AnB2TO17RzWT4EbgaWTdw4KDmWEYdH0aTHk2z8ZNUOJBAYnJqRI")

    @Test fun opensAMessageLockedElsewhere() =
        assertEquals("{\"data\":{\"hello\":\"doorbell\"}}", String(PushCodec.open(locked, keys, sender, salt)))

    @Test fun refusesOneThatWasChanged() {
        val bad = locked.copyOf().also { it[5] = (it[5] + 1).toByte() }
        try { PushCodec.open(bad, keys, sender, salt); fail("opened a changed message") } catch (e: java.security.GeneralSecurityException) {}
    }

    @Test fun newKeysAreTheRightShape() { val k = PushCodec.newKeys(); assertEquals(32, k.priv.size); assertEquals(65, k.pub.size); assertEquals(4, k.pub[0].toInt()); assertEquals(16, k.auth.size) }

    // A phone's note, locked by the browser's own crypto the way docs/ring does it, with throwaway keys made for this test.
    private val tv = PushCodec.Keys(b("jtPkCUMqFoQmopH9WwhfdGw2GllY7UVpb0mssHC9maI"), b("BBG_LFIPeyNzZRFW-u_xOQ8vVguAcBPJG8EDKnkvfhaLgzPiXSaHDXKH0reZ7qJ0Skthid02tarq3Y6M9sRf74E"), ByteArray(16))
    private val phone = b("BOGCOiOCCS6U_ThUpC1HP_f7cTRAP44flC52wGFmFKO3xzHaEZ1DoRdL2xnIG5L1PDprd-W0eg7Ns9RIcRYyPkA")
    private val note = b("fxBMUeHjuUE4_UR96FzuPYinmar12UB2Z6uM2FqRyaM-1FziSxXguvHtDGSztw")
    private fun noteKey() = PushCodec.sharedKey(tv, phone, b("f58AtYvOG5MU8dlxZ9MchA"), "tv phone note 1")

    @Test fun opensAPhonesNote() = assertEquals("{\"email\":\"nobody\"}", String(PushCodec.unseal(noteKey(), note, "phone1")))

    /** The same words, lock and nonce make the same bytes, so the phone can open what the TV sends too. */
    @Test fun locksExactlyAsThePhoneDoes() =
        assertArrayEquals(note, PushCodec.seal(noteKey(), "{\"email\":\"nobody\"}".toByteArray(), "phone1", b("fxBMUeHjuUE4_UR9")))

    @Test fun refusesANoteFromAnotherPlace() {
        try { PushCodec.unseal(noteKey(), note, "phone2"); fail("opened a repeated note") } catch (e: java.security.GeneralSecurityException) {}
    }

    @Test fun writesAndReadsBack() {
        val m = PushCodec.Out().int(1, 300).text(2, "hi").fixed64(7, -2L).bool(12, true).sub(8) { text(1, "new_vc"); text(2, "1") }.bytes()
        val f = PushCodec.read(m)
        assertEquals(300L, f.first { it.number == 1 }.value); assertEquals("hi", f.first { it.number == 2 }.text)
        assertEquals(-2L, f.first { it.number == 7 }.value); assertEquals(1L, f.first { it.number == 12 }.value)
        assertEquals("new_vc", PushCodec.read(f.first { it.number == 8 }.bytes).first { it.number == 1 }.text)
        assertArrayEquals(byteArrayOf(8, 0xAC.toByte(), 2), PushCodec.Out().int(1, 300).bytes())      // the format's own published example
        assertArrayEquals(byteArrayOf(3, 8, 0xAC.toByte(), 2), PushCodec.Out().int(1, 300).withLength())
    }

    @Test fun findsTheKeyInAHeader() { assertEquals("AB-c", PushCodec.param("dh=AB-c; p256ecdsa=XY", "dh")); assertNull(PushCodec.param("salt=1", "dh")) }
}
