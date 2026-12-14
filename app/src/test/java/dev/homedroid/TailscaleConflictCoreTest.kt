package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TailscaleConflictCoreTest {
    private fun tail(ip: String) = java.net.InetAddress.getByName(ip).address

    @Test
    fun ipv4RangeIs100_64_0_0_10() {
        assertFalse(TailscaleConflictCore.isTailnetAddress(tail("100.63.255.255")))
        assertTrue(TailscaleConflictCore.isTailnetAddress(tail("100.64.0.0")))
        assertTrue(TailscaleConflictCore.isTailnetAddress(tail("100.101.102.103")))
        assertTrue(TailscaleConflictCore.isTailnetAddress(tail("100.127.255.255")))
        assertFalse(TailscaleConflictCore.isTailnetAddress(tail("100.128.0.1")))
        assertFalse(TailscaleConflictCore.isTailnetAddress(tail("192.168.1.20")))
    }

    @Test
    fun ipv6RangeIsTheTailnetUla48() {
        assertTrue(TailscaleConflictCore.isTailnetAddress(tail("fd7a:115c:a1e0::6a01:6667")))
        assertTrue(TailscaleConflictCore.isTailnetAddress(tail("fd7a:115c:a1e0:ab12:4843:cd96:6265:1234")))
        assertFalse(TailscaleConflictCore.isTailnetAddress(tail("fd7a:115c:a1e1::1")))
        assertFalse(TailscaleConflictCore.isTailnetAddress(tail("fe80::1")))
        assertFalse(TailscaleConflictCore.isTailnetAddress(ByteArray(3)))
    }

    @Test
    fun noWarningWithoutAForeignTailnetAddress() {
        assertNull(TailscaleConflictCore.detect(emptyList(), emptyList()))
        assertNull(TailscaleConflictCore.detect(listOf("192.168.1.20", "10.0.0.5", "fe80::1%wlan0", "not-an-ip"), emptyList()))
    }

    @Test
    fun foreignAddressWarnsWhileHomedroidIsLoggedOut() {
        val c = TailscaleConflictCore.detect(listOf("192.168.1.20", "100.90.80.70"), emptyList())
        assertEquals(TailscaleConflictCore.Conflict("100.90.80.70", false), c)
        assertEquals("conflictLoggedOut", c!!.messageKey)
    }

    @Test
    fun homedroidsOwnAddressesAreExcluded() {
        val own = listOf("100.101.102.103", "fd7a:115c:a1e0::6a01:6667")
        // Same address written differently still matches.
        assertNull(TailscaleConflictCore.detect(listOf("100.101.102.103", "fd7a:115c:a1e0:0:0:0:6a01:6667"), own))
        val c = TailscaleConflictCore.detect(listOf("100.101.102.103", "100.88.1.2"), own)
        assertNotNull(c)
        assertEquals("100.88.1.2", c!!.address)
        assertEquals("conflictLoggedIn", c.messageKey)
    }

    @Test
    fun prefersIpv4ForDisplayAndStripsScope() {
        val c = TailscaleConflictCore.detect(listOf("fd7a:115c:a1e0::1%tun0", "100.64.0.9"), emptyList())
        assertEquals("100.64.0.9", c!!.address)
        assertEquals("fd7a:115c:a1e0::1", TailscaleConflictCore.detect(listOf("fd7a:115c:a1e0::1%tun0"), emptyList())!!.address)
    }
}
