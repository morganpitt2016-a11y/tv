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

    @Test fun findsTheIdOnItsCertificate() {
        assertEquals("F400000000ABCDEF", Xbox.idFrom("CN=F400000000ABCDEF"))
        assertEquals("F400000000ABCDEF", Xbox.idFrom("O=Microsoft,CN=F400000000ABCDEF,C=US"))
        assertNull(Xbox.idFrom("CN=Somebody else"))
    }
}
