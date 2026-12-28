package com.morgan.minimallauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XboxTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test fun messagesAreExactlyWhatAnXboxExpects() {
        assertEquals("dd00000a000000000000000300000002", hex(Xbox.ASK))
        assertEquals("dd0200130000" + "0010" + "46443030303030303030303030303030" + "00", hex(Xbox.wakeMessage("FD00000000000000")))
    }

    @Test fun picksTheSocketTheXboxIsIn() {
        fun s(n: Int, label: String) = LgTv.Input("HDMI_$n", label, n, true)
        val tv = listOf(s(1, "HDMI 1"), s(2, "Xbox One xbox.png"), s(3, "Chromecast"))
        assertEquals("HDMI_2", Xbox.input(tv, null)?.id)
        assertEquals("HDMI_3", Xbox.input(tv, "HDMI_3")?.id)
        assertEquals("HDMI_1", Xbox.input(listOf(s(3, "Chromecast"), s(1, "HDMI 1")), null)?.id)
        assertNull(Xbox.input(emptyList(), null))
    }

    @Test fun onlyAnLgTvCounts() {
        assertEquals(true, LgTv.isLg("HTTP/1.1 200 OK\r\nST: urn:lge-com:service:webos-second-screen:1\r\n\r\n"))
        assertEquals(false, LgTv.isLg("HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"))
    }

    @Test fun findsTheIdOnItsCertificate() {
        assertEquals("F400000000ABCDEF", Xbox.idFrom("CN=F400000000ABCDEF"))
        assertEquals("F400000000ABCDEF", Xbox.idFrom("O=Microsoft,CN=F400000000ABCDEF,C=US"))
        assertNull(Xbox.idFrom("CN=Somebody else"))
    }
}
