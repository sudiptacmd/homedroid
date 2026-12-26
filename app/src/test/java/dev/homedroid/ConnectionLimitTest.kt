package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Socket

class ConnectionLimitTest {
    private val a = InetAddress.getByName("192.168.1.10")
    private val b = InetAddress.getByName("192.168.1.11")

    @Test fun eachAddressHasItsOwnLimitAndLeavingTwiceCountsOnce() {
        val limit = ConnectionLimit(2)
        val first = limit.enter(a)!!
        val second = limit.enter(a)!!
        assertNull(limit.enter(a))
        assertNotNull("another address isn't affected", limit.enter(b))
        first.leave(); first.leave()
        assertNotNull(limit.enter(a))
        assertNull("leaving twice frees one place, not two", limit.enter(a))
        second.leave()
        assertNotNull(limit.enter(a))
    }

    @Test fun nothingIsKeptForAddressesThatLeft() {
        val limit = ConnectionLimit(2)
        limit.enter(a)!!.leave()
        assertEquals(0, limit.size)
    }

    @Test fun loopbackAndNoLimitAreNeverRefused() {
        val limit = ConnectionLimit(1)
        for (address in listOf("127.0.0.1", "127.0.0.2", "::1")) repeat(5) { assertNotNull(limit.enter(InetAddress.getByName(address))) }
        val off = ConnectionLimit(0)
        repeat(100) { assertNotNull(off.enter(a)) }
        assertEquals(0, limit.size + off.size)
    }

    @Test fun oneAddressMayHoldAtMostAQuarterOfTheThreads() {
        assertThrows(IllegalArgumentException::class.java) { Http(0, threads = 8, perAddress = 3) { Response.ok() } }
        Http(0, threads = 8, perAddress = 2) { Response.ok() }
    }

    /** Over the machine's own network address, since loopback is exempt. */
    @Test(timeout = 30_000) fun slowConnectionsFromOneAddressLeaveThreadsForOthers() {
        val lan = NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }.firstOrNull { it is java.net.Inet4Address }
        assumeTrue("needs a network address", lan != null)
        val http = Http(0, threads = 8, perAddress = 2) { Response.ok() }
        http.start()
        val slow = ArrayList<Socket>()
        try {
            repeat(40) { slow += Socket(lan, http.localPort).apply { getOutputStream().write("GET / HTTP/1.1\r\nX".toByteArray()) } }
            // A request from another address (loopback here) is answered at once.
            Socket(InetAddress.getLoopbackAddress(), http.localPort).use { s ->
                s.soTimeout = 3_000
                s.getOutputStream().write("GET / HTTP/1.1\r\nHost: phone\r\n\r\n".toByteArray())
                assertTrue(s.getInputStream().bufferedReader().readLine().startsWith("HTTP/1.1 200"))
            }
        } finally {
            slow.forEach { it.close() }
            http.stop()
        }
    }
}
