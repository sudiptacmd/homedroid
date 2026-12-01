package dev.homedroid

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Socket

class HttpBindTest {
    private fun get(address: String, port: Int): String = Socket(address, port).use { c ->
        c.soTimeout = 3000
        c.getOutputStream().write("GET / HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".toByteArray())
        c.getInputStream().bufferedReader().readLine().orEmpty()
    }

    @Test fun answersOnTheLoopbackAddressItWasBoundTo() {
        val http = Http(0, bindAddress = InetAddress.getLoopbackAddress()) { Response.ok() }
        http.start()
        try {
            assertTrue(get("127.0.0.1", http.localPort).startsWith("HTTP/1.1 200"))
        } finally {
            http.stop()
        }
    }

    @Test fun isNotReachableOnOtherAddressesOfThisMachine() {
        val other = NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        assumeNotNull(other) // a machine without a network address has nothing to test
        val http = Http(0, bindAddress = InetAddress.getLoopbackAddress()) { Response.ok() }
        http.start()
        try {
            try {
                get(other!!.hostAddress, http.localPort)
                fail("the loopback-only server answered on ${other.hostAddress}")
            } catch (_: java.io.IOException) {
                // refused, as it should be
            }
        } finally {
            http.stop()
        }
    }

    @Test fun listensOnEveryAddressByDefault() {
        val http = Http(0) { Response.ok() }
        http.start()
        try {
            assertTrue(get("127.0.0.1", http.localPort).startsWith("HTTP/1.1 200"))
        } finally {
            http.stop()
        }
    }
}
