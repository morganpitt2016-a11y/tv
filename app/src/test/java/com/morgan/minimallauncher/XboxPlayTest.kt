package com.morgan.minimallauncher

import android.view.KeyEvent
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XboxPlayTest {
    @Test fun `only its own TV changes input`() {
        assertFalse(XboxPlay.overWifi(null, true)); assertTrue(XboxPlay.overWifi("wifi", true))
        assertTrue(XboxPlay.overWifi(null, false)); assertTrue(XboxPlay.overWifi("wifi", false))
    }

    @Test fun `a PIN is 4 to 8 plain numbers`() {
        assertTrue(XboxPlay.goodPin("1234")); assertTrue(XboxPlay.goodPin("12345678"))
        for (bad in listOf("", "123", "123456789", "12a4", "١٢٣٤")) assertFalse(bad, XboxPlay.goodPin(bad))
    }

    @Test fun `a rest is never longer than five minutes, whatever the clock did`() {
        assertEquals(0, XboxPlay.restLeft(0, 1_000)); assertEquals(0, XboxPlay.restLeft(1_000, 2_000))
        assertEquals(60_000, XboxPlay.restLeft(160_000, 100_000)); assertEquals(300_000, XboxPlay.restLeft(Long.MAX_VALUE / 2, 100_000))
    }

    @Test fun `the usual server is tried first`() {
        val j = JSONObject("""{"offeringSettings":{"regions":[{"baseUri":"https://a.example"},{"baseUri":"https://b.example/","isDefault":true},{"baseUri":"http://c.example"}]}}""")
        assertEquals(listOf("https://b.example", "https://a.example"), XboxPlay.regions(j)); assertTrue(XboxPlay.regions(JSONObject()).isEmpty())
    }

    @Test fun `the Xbox on this network is chosen over another`() {
        val j = JSONObject("""{"results":[{"serverId":"F1"},{"serverId":"F2"}]}""")
        assertEquals("F2", XboxPlay.pick(j, "f2")); assertEquals("F1", XboxPlay.pick(j, null)); assertEquals("F1", XboxPlay.pick(j, "F9"))
        assertNull(XboxPlay.pick(JSONObject("""{"results":[]}"""), null)); assertNull(XboxPlay.pick(JSONObject(), "F1"))
    }

    @Test fun `nothing private reaches the log`() {
        val s = XboxPlay.clean("failed for someone@example.com id 00FF11EE22DD33CC token eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.abc code WNSError")
        for (secret in listOf("example.com", "00FF11", "eyJ")) assertFalse(secret, s.contains(secret))
        assertTrue(s.contains("WNSError"))
    }

    @Test fun `an Xbox that is shut down is explained`() {
        assertTrue(XboxPlay.failed("WNSError WaitingForServerToRegister").contains("Sleep")); assertTrue(XboxPlay.failed("other").contains("try again"))
    }

    @Test fun `buttons, sticks and triggers`() {
        assertEquals(XboxPad.A, XboxPad.bit(KeyEvent.KEYCODE_DPAD_CENTER, false)); assertEquals(XboxPad.VIEW, XboxPad.bit(KeyEvent.KEYCODE_BACK, true))
        assertEquals(0, XboxPad.bit(KeyEvent.KEYCODE_BACK, false)); assertEquals(0, XboxPad.bit(KeyEvent.KEYCODE_VOLUME_UP, false))
        assertEquals(0, XboxPad.stick(0.05f)); assertEquals(0, XboxPad.stick(Float.NaN)); assertEquals(32767, XboxPad.stick(1f)); assertEquals(-32767, XboxPad.stick(-1.2f))
        assertEquals(65535, XboxPad.trigger(1f)); assertEquals(0, XboxPad.trigger(-1f))
        assertEquals(XboxPad.LEFT or XboxPad.DOWN, XboxPad.hat(-1f, 1f)); assertEquals(0, XboxPad.hat(0f, 0f))
    }

    @Test fun thePictureIsReadBackAsWritten() {
        assertEquals(XboxPlay.Picture(), XboxPlay.picture(null as String?))
        assertEquals(XboxPlay.Picture("linux", 8000, 1280, 720, false, true), XboxPlay.picture("linux 8000 1280x720 0 1"))
        assertEquals(XboxPlay.Picture("ios", 7000), XboxPlay.picture(XboxPlay.Picture("ios", 7000).toString()))
        assertEquals(XboxPlay.Picture("tizen"), XboxPlay.picture("tizen lots 9x"))
    }
}
