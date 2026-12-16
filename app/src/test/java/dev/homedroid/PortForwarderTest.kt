package dev.homedroid

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

class PortForwarderTest {
    private val lo = InetAddress.getByName("127.0.0.1")
    private val closers = mutableListOf<AutoCloseable>()
    @After fun tearDown() { closers.forEach { runCatching { it.close() } } }
    private fun <T : AutoCloseable> own(c: T) = c.also { closers += it }

    private fun rule(protocol: String, dest: Int) = PortForwardCore.Rule("t", "t", 0, "127.0.0.1", dest, protocol, "localhost", true)

    private fun forwarder(protocol: String, dest: Int, allowed: (InetAddress) -> Boolean = { true }, dests: (String) -> List<InetAddress> = { listOf(lo) }, idle: Long = 60_000, udpIdle: Long = 60_000) =
        own(PortForwarder(rule(protocol, dest), lo, dests, allowed, idleMs = idle, udpIdleMs = udpIdle)).also { it.start() }

    private fun until(ms: Long = 5000, f: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (f()) return true; Thread.sleep(20) }
        return f()
    }

    private fun echoServer(): ServerSocket {
        val s = own(ServerSocket(0, 50, lo))
        Thread({
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: Exception) { return@Thread }
                Thread { try { c.getInputStream().copyTo(c.getOutputStream()) } catch (_: Exception) { } finally { runCatching { c.close() } } }.apply { isDaemon = true }.start()
            }
        }, "echo").apply { isDaemon = true }.start()
        return s
    }

    @Test fun tcpRelaysBothWaysAndCountsConnections() {
        val echo = echoServer()
        val f = forwarder("tcp", echo.localPort)
        val c = own(Socket(lo, f.localTcpPort))
        c.getOutputStream().write("hello".toByteArray())
        val buf = ByteArray(5)
        c.soTimeout = 5000
        var n = 0
        while (n < 5) n += c.getInputStream().read(buf, n, 5 - n)
        assertEquals("hello", String(buf))
        assertTrue(until { f.connections.get() == 1 })
        assertTrue(until { f.bytesUp.get() == 5L && f.bytesDown.get() == 5L })
        c.close()
        assertTrue(until { f.connections.get() == 0 })
    }

    @Test fun tcpClosesWhenDestinationRefuses() {
        val dead = ServerSocket(0, 1, lo).also { it.close() }
        val f = forwarder("tcp", dead.localPort)
        val c = own(Socket(lo, f.localTcpPort)); c.soTimeout = 5000
        assertEquals(-1, runCatching { c.getInputStream().read() }.getOrDefault(-1))
        assertTrue(until { f.connections.get() == 0 })
    }

    @Test fun tcpRefusesClientsTheFirewallBlocks() {
        val echo = echoServer()
        val f = forwarder("tcp", echo.localPort, allowed = { false })
        val c = own(Socket(lo, f.localTcpPort)); c.soTimeout = 5000
        assertEquals(-1, runCatching { c.getInputStream().read() }.getOrDefault(-1))
        assertEquals(0, f.connections.get())
    }

    @Test fun tcpRefusesWhenNoAllowedDestination() {
        val f = forwarder("tcp", 1, dests = { emptyList() })
        val c = own(Socket(lo, f.localTcpPort)); c.soTimeout = 5000
        assertEquals(-1, runCatching { c.getInputStream().read() }.getOrDefault(-1))
    }

    @Test fun tcpIdleConnectionsAreClosed() {
        val echo = echoServer()
        val f = forwarder("tcp", echo.localPort, idle = 200)
        val c = own(Socket(lo, f.localTcpPort)); c.soTimeout = 15000
        assertEquals(-1, runCatching { c.getInputStream().read() }.getOrDefault(-1))
        assertTrue(until { f.connections.get() == 0 })
    }

    @Test fun tcpMaxConnectionsPerRule() {
        val echo = echoServer()
        val f = forwarder("tcp", echo.localPort)
        val socks = (0 until PortForwarder.MAX_PER_RULE).map { own(Socket(lo, f.localTcpPort)) }
        assertTrue(until { f.connections.get() == PortForwarder.MAX_PER_RULE })
        val extra = own(Socket(lo, f.localTcpPort)); extra.soTimeout = 5000
        assertEquals(-1, runCatching { extra.getInputStream().read() }.getOrDefault(-1))
        assertEquals(PortForwarder.MAX_PER_RULE, f.connections.get())
        socks.forEach { it.close() }
    }

    @Test fun startFailsWhenPortIsInUse() {
        val busy = own(ServerSocket(0, 1, lo))
        val r = PortForwardCore.Rule("t", "t", busy.localPort, "127.0.0.1", 1, "tcp", "localhost", true)
        val f = PortForwarder(r, lo, { emptyList() }, { true })
        assertThrows(java.net.BindException::class.java) { f.start() }
        busy.close()
        PortForwarder(r, lo, { emptyList() }, { true }).also { it.start(); it.close() }
    }

    @Test fun udpRelaysPerClientAndExpires() {
        val server = own(DatagramSocket(0, lo))
        Thread({
            val b = ByteArray(2000); val p = DatagramPacket(b, b.size)
            try { while (true) { p.length = b.size; server.receive(p); server.send(DatagramPacket(b, p.length, p.socketAddress)) } } catch (_: Exception) { }
        }).apply { isDaemon = true }.start()
        val f = forwarder("udp", server.localPort, udpIdle = 300)
        val c1 = own(DatagramSocket(0, lo)); c1.soTimeout = 5000
        val c2 = own(DatagramSocket(0, lo)); c2.soTimeout = 5000
        for ((c, msg) in listOf(c1 to "one", c2 to "two")) {
            c.send(DatagramPacket(msg.toByteArray(), msg.length, lo, f.localUdpPort))
            val p = DatagramPacket(ByteArray(100), 100); c.receive(p)
            assertEquals(msg, String(p.data, 0, p.length))
        }
        assertEquals(2, f.connections.get())
        assertTrue(until(8000) { f.connections.get() == 0 })
        c1.send(DatagramPacket("again".toByteArray(), 5, lo, f.localUdpPort))
        val p = DatagramPacket(ByteArray(100), 100); c1.receive(p)
        assertEquals("again", String(p.data, 0, p.length))
    }

    @Test fun udpIdleSessionsExpireWhileBlockedClientsKeepSending() {
        val server = own(DatagramSocket(0, lo))
        Thread({
            val b = ByteArray(2000); val p = DatagramPacket(b, b.size)
            try { while (true) { p.length = b.size; server.receive(p); server.send(DatagramPacket(b, p.length, p.socketAddress)) } } catch (_: Exception) { }
        }).apply { isDaemon = true }.start()
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        val f = forwarder("udp", server.localPort, allowed = { open.get() }, udpIdle = 300)
        val good = own(DatagramSocket(0, lo)); good.soTimeout = 5000
        good.send(DatagramPacket("hi".toByteArray(), 2, lo, f.localUdpPort)); good.receive(DatagramPacket(ByteArray(10), 10))
        assertEquals(1, f.connections.get())
        open.set(false)
        // A new, refused sender transmits every 20 ms; the idle session must still be swept.
        val noisy = own(DatagramSocket(0, lo))
        val flood = Thread { while (!Thread.currentThread().isInterrupted) { try { noisy.send(DatagramPacket("x".toByteArray(), 1, lo, f.localUdpPort)); Thread.sleep(20) } catch (_: Exception) { return@Thread } } }
        flood.isDaemon = true; flood.start()
        try { assertTrue(until(6000) { f.connections.get() == 0 }) } finally { flood.interrupt() }
    }

    @Test fun udpDropsBlockedClients() {
        val server = own(DatagramSocket(0, lo))
        val f = forwarder("udp", server.localPort, allowed = { false })
        val c = own(DatagramSocket(0, lo))
        c.send(DatagramPacket("x".toByteArray(), 1, lo, f.localUdpPort))
        server.soTimeout = 400
        assertThrows(java.net.SocketTimeoutException::class.java) { server.receive(DatagramPacket(ByteArray(10), 10)) }
        assertEquals(0, f.connections.get())
    }

    @Test fun bothProtocolsOpenBothListeners() {
        val echo = echoServer()
        val f = forwarder("both", echo.localPort)
        assertTrue(f.localTcpPort > 0 && f.localUdpPort > 0)
    }
}
