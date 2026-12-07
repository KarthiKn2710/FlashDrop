package com.flashdrop.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InviteTest {
    private val key = "ab".repeat(32)
    private val token = "0f".repeat(16)

    @Test
    fun roundTripKeepsEveryField() {
        val invite = Invite(listOf("192.168.1.20", "fe80::1%wlan0"), 41234, key, token, "Pixel & Co")
        assertEquals(invite, Invite.parse(invite.encode()))
    }

    @Test
    fun deviceTriesEveryAddressAndPinsTheKey() {
        val device = Invite(listOf("10.0.0.2", "10.0.0.3"), 5000, key, token, "Tab").toDevice()
        assertEquals("10.0.0.2", device.host)
        assertEquals(listOf("10.0.0.2", "10.0.0.3"), device.hosts)
        assertEquals(key, device.fingerprint)
        assertEquals(token, device.pairingToken)
    }

    @Test
    fun rejectsAnythingElse() {
        assertNull(Invite.parse("https://example.com"))
        assertNull(Invite.parse("flashdrop://connect?h=1.2.3.4&p=99999&k=$key&t=$token"))
        assertNull(Invite.parse("flashdrop://connect?h=1.2.3.4&p=80&k=short&t=$token"))
        assertNull(Invite.parse("flashdrop://connect?h=&p=80&k=$key&t=$token"))
        assertNull(Invite.parse("flashdrop://connect?h=1.2.3.4&p=80&k=$key"))
    }
}
