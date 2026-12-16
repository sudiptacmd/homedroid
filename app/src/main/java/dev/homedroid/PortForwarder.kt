package dev.homedroid

import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * One running forwarding rule: a TCP listener (a socket pair per connection) and/or a UDP relay (one upstream
 * socket per client address). Plain Java sockets, no Android. Status is read from counters, never from I/O.
 *
 * [destinations] turns the rule's host into the addresses it may connect to (resolved now, filtered to allowed
 * ranges); [clientAllowed] is the firewall check on the peer's address. [bindAddress] null means every interface.
 * [total] counts connections across all rules so the whole forwarder stays within [MAX_TOTAL].
 */
class PortForwarder(
    val rule: PortForwardCore.Rule,
    private val bindAddress: InetAddress?,
    private val destinations: (String) -> List<InetAddress>,
    private val clientAllowed: (InetAddress) -> Boolean,
    private val total: AtomicInteger = AtomicInteger(),
    private val idleMs: Long = IDLE_MS,
    private val udpIdleMs: Long = UDP_IDLE_MS,
) : Closeable {
    val connections = AtomicInteger()
    val bytesUp = AtomicLong()
    val bytesDown = AtomicLong()

    private val live = ConcurrentHashMap.newKeySet<Closeable>()
    private val pool = Executors.newCachedThreadPool(ThreadFactory { r -> Thread(r, "portfwd-${rule.listenPort}").apply { isDaemon = true } })
    private var tcp: ServerSocket? = null
    private var udp: DatagramSocket? = null
    @Volatile private var closed = false

    val localTcpPort get() = tcp?.localPort ?: -1
    val localUdpPort get() = udp?.localPort ?: -1

    /** Opens the listeners; throws (and closes anything opened) if one can't, for example when the port is in use. */
    @Synchronized
    fun start() {
        try {
            if (rule.tcp) {
                val s = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(bindAddress, rule.listenPort)) }
                tcp = s
                pool.execute { acceptLoop(s) }
            }
            if (rule.udp) {
                val d = DatagramSocket(null).apply { bind(InetSocketAddress(bindAddress, rule.listenPort)); soTimeout = SWEEP_MS }
                udp = d
                pool.execute { udpLoop(d) }
            }
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        runCatching { tcp?.close() }
        runCatching { udp?.close() }
        live.forEach { runCatching { it.close() } }
        live.clear()
        pool.shutdownNow()
    }

    // --- TCP ----------------------------------------------------------------------------------------------------

    private fun acceptLoop(server: ServerSocket) {
        while (!server.isClosed) {
            val client = try { server.accept() } catch (_: IOException) {
                // Out of file descriptors under a flood is transient; only a closed listener ends the loop.
                if (server.isClosed || closed) return
                try { Thread.sleep(200) } catch (_: InterruptedException) { return }
                continue
            }
            if (!clientAllowed(client.inetAddress) || connections.get() >= MAX_PER_RULE || total.get() >= MAX_TOTAL) {
                runCatching { client.close() }
                continue
            }
            connections.incrementAndGet(); total.incrementAndGet()
            live += client
            try {
                pool.execute {
                    try { handle(client) } catch (_: Exception) { }
                    finally { runCatching { client.close() }; live -= client; connections.decrementAndGet(); total.decrementAndGet() }
                }
            } catch (_: Exception) {
                runCatching { client.close() }; live -= client; connections.decrementAndGet(); total.decrementAndGet()
            }
        }
    }

    private fun connect(): Socket {
        val all = destinations(rule.host)
        if (all.isEmpty()) throw UnknownHostException(rule.host)
        var last: IOException? = null
        // IPv4 first: many home networks have no working IPv6.
        for (a in all.sortedBy { it.address.size }.take(3)) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(a, rule.port), CONNECT_TIMEOUT_MS)
                s.tcpNoDelay = true
                return s
            } catch (e: IOException) { runCatching { s.close() }; last = e }
        }
        throw last ?: IOException("could not connect")
    }

    private fun handle(client: Socket) {
        val target = connect()
        live += target
        try {
            client.tcpNoDelay = true
            client.soTimeout = POLL_MS; target.soTimeout = POLL_MS
            val last = AtomicLong(System.nanoTime())
            val back = pool.submit { pump(target, client, bytesDown, last) }
            pump(client, target, bytesUp, last)
            try { back.get() } catch (_: Exception) { }
        } finally { runCatching { target.close() }; live -= target }
    }

    /**
     * Copies [from] to [to] until EOF, an error or [idleMs] without bytes in either direction ([last] is shared). At
     * EOF the other side's output is shut down so the peer sees the end while the reverse direction may carry on.
     */
    private fun pump(from: Socket, to: Socket, counter: AtomicLong, last: AtomicLong) {
        val buf = ByteArray(16 * 1024)
        try {
            val input = from.getInputStream(); val output = to.getOutputStream()
            while (!closed) {
                val n = try { input.read(buf) } catch (_: SocketTimeoutException) {
                    if ((System.nanoTime() - last.get()) / 1_000_000 > idleMs) { runCatching { from.close() }; runCatching { to.close() }; return }
                    continue
                }
                if (n < 0) break
                output.write(buf, 0, n); output.flush()
                counter.addAndGet(n.toLong())
                last.set(System.nanoTime())
            }
            runCatching { to.shutdownOutput() }
        } catch (_: IOException) {
            runCatching { from.close() }; runCatching { to.close() }
        }
    }

    // --- UDP ----------------------------------------------------------------------------------------------------

    private class Session(val upstream: DatagramSocket, @Volatile var seen: Long)

    private fun udpLoop(listen: DatagramSocket) {
        val sessions = ConcurrentHashMap<InetSocketAddress, Session>()
        val buf = ByteArray(65535)
        val pkt = DatagramPacket(buf, buf.size)
        var swept = System.nanoTime()
        try {
            while (!listen.isClosed) {
                // Before anything can `continue`: a sender that is blocked or over the limit must not stop idle sessions expiring.
                if ((System.nanoTime() - swept) / 1_000_000 >= SWEEP_MS) {
                    swept = System.nanoTime()
                    for ((k, s) in sessions) {
                        if ((swept - s.seen) / 1_000_000 > udpIdleMs && sessions.remove(k, s)) {
                            runCatching { s.upstream.close() }; live -= s.upstream
                            connections.decrementAndGet(); total.decrementAndGet()
                        }
                    }
                }
                pkt.length = buf.size
                try {
                    listen.receive(pkt)
                    val from = InetSocketAddress(pkt.address, pkt.port)
                    var s = sessions[from]
                    if (s == null) {
                        if (!clientAllowed(pkt.address) || sessions.size >= MAX_UDP_SESSIONS || total.get() >= MAX_TOTAL) continue
                        val dest = try { destinations(rule.host).minByOrNull { it.address.size } } catch (_: IOException) { null } ?: continue
                        val up = DatagramSocket().apply { connect(InetSocketAddress(dest, rule.port)) }
                        s = Session(up, System.nanoTime())
                        sessions[from] = s; live += up
                        connections.incrementAndGet(); total.incrementAndGet()
                        val session = s
                        pool.execute { udpReplies(listen, from, session, sessions) }
                    }
                    s.seen = System.nanoTime()
                    s.upstream.send(DatagramPacket(buf, pkt.length))
                    bytesUp.addAndGet(pkt.length.toLong())
                } catch (_: SocketTimeoutException) {
                } catch (e: IOException) { if (listen.isClosed) return }
            }
        } finally { sessions.values.forEach { runCatching { it.upstream.close() } } }
    }

    /** Sends what the destination answers back to [client] until the session expires or closes. */
    private fun udpReplies(listen: DatagramSocket, client: InetSocketAddress, s: Session, sessions: ConcurrentHashMap<InetSocketAddress, Session>) {
        val buf = ByteArray(65535)
        val pkt = DatagramPacket(buf, buf.size)
        try {
            while (!s.upstream.isClosed && !listen.isClosed) {
                pkt.length = buf.size
                s.upstream.receive(pkt)
                s.seen = System.nanoTime()
                listen.send(DatagramPacket(buf, pkt.length, client))
                bytesDown.addAndGet(pkt.length.toLong())
            }
        } catch (_: IOException) {
        } finally {
            runCatching { s.upstream.close() }; live -= s.upstream
            if (sessions.remove(client, s)) { connections.decrementAndGet(); total.decrementAndGet() }
        }
    }

    companion object {
        const val MAX_PER_RULE = 64
        const val MAX_TOTAL = 256
        const val MAX_UDP_SESSIONS = 128
        const val IDLE_MS = 5 * 60_000L
        const val UDP_IDLE_MS = 60_000L
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val POLL_MS = 5_000
        private const val SWEEP_MS = 2_000
    }
}
