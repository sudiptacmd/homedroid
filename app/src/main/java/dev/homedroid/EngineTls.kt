package dev.homedroid

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status

/**
 * TLS, as the server, over an accepted [raw] socket whose first bytes ([consumed]) were already
 * read to tell TLS from plain HTTP (see Http.serve). Built on SSLEngine, the public API under every
 * TLS socket: Android's Conscrypt has no public way to hand an already-read socket to an
 * SSLSocket (SSLSocketFactory.createSocket(Socket, InputStream, boolean) is hidden there).
 * Looks like a Socket to the HTTP server; reading and writing may happen on different threads
 * (a proxied WebSocket), which SSLEngine allows.
 */
class EngineTlsSocket(private val raw: Socket, consumed: ByteArray, ctx: SSLContext) : Socket() {
    private val engine = ctx.createSSLEngine().apply {
        useClientMode = false
        enabledProtocols = arrayOf("TLSv1.3", "TLSv1.2").filter { it in supportedProtocols }.toTypedArray()
    }
    private val netIn: InputStream = SequenceInputStream(ByteArrayInputStream(consumed), raw.getInputStream())
    private val netOut: OutputStream = raw.getOutputStream()
    private val readLock = Any()
    private val writeLock = Any()

    // Both kept in "read" mode (position..limit is the unread data).
    private var inNet: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize).also { it.flip() }
    private var inApp: ByteBuffer = ByteBuffer.allocate(engine.session.applicationBufferSize).also { it.flip() }
    private var outNet: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize)
    @Volatile private var inboundDone = false
    @Volatile private var closed = false

    /** The TLS handshake; throws (an IOException) if the client gives up or isn't speaking TLS. */
    fun handshake() {
        engine.beginHandshake()
        pump()
    }

    /** Runs whatever the engine needs (the handshake, or TLS 1.3 messages after it) until it needs nothing. */
    private fun pump() {
        while (true) {
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_TASK -> while (true) { (engine.delegatedTask ?: break).run() }
                HandshakeStatus.NEED_WRAP -> send(EMPTY)
                HandshakeStatus.NEED_UNWRAP ->
                    synchronized(readLock) { if (!unwrapOnce()) throw EOFException("connection closed during the TLS handshake") }
                else -> return
            }
        }
    }

    /** One unwrap, reading from the network when it needs more; false at the end of the stream. */
    private fun unwrapOnce(): Boolean {
        while (true) {
            inApp.compact() // to write mode
            val r = try { engine.unwrap(inNet, inApp) } finally { inApp.flip() }
            when (r.status) {
                Status.OK -> return true
                Status.CLOSED -> { inboundDone = true; return false }
                Status.BUFFER_OVERFLOW -> inApp = grown(inApp, engine.session.applicationBufferSize)
                Status.BUFFER_UNDERFLOW -> {
                    if (inNet.remaining() == inNet.capacity()) inNet = grown(inNet, engine.session.packetBufferSize)
                    inNet.compact()
                    val n = netIn.read(inNet.array(), inNet.arrayOffset() + inNet.position(), inNet.remaining())
                    if (n > 0) inNet.position(inNet.position() + n)
                    inNet.flip()
                    if (n < 0) { inboundDone = true; return false }
                }
                null -> return false
            }
        }
    }

    /** A bigger buffer with [b]'s unread data, in read mode. */
    private fun grown(b: ByteBuffer, extra: Int): ByteBuffer =
        ByteBuffer.allocate(b.remaining() + extra).also { it.put(b); it.flip() }

    private fun send(src: ByteBuffer) = synchronized(writeLock) {
        while (true) {
            outNet.clear()
            val r = engine.wrap(src, outNet)
            if (r.status == Status.BUFFER_OVERFLOW) { outNet = ByteBuffer.allocate(outNet.capacity() * 2); continue }
            outNet.flip()
            if (outNet.hasRemaining()) netOut.write(outNet.array(), 0, outNet.limit())
            if (r.status == Status.CLOSED || !src.hasRemaining()) break
        }
        netOut.flush()
    }

    private val input = object : InputStream() {
        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(readLock) {
            if (len == 0) return 0
            while (!inApp.hasRemaining()) {
                if (inboundDone) return -1
                val more = unwrapOnce()
                // TLS 1.3 sends messages after the handshake (tickets, key updates) that need an answer.
                val hs = engine.handshakeStatus
                if (hs != HandshakeStatus.NOT_HANDSHAKING && hs != HandshakeStatus.FINISHED) pump()
                if (!more && !inApp.hasRemaining()) return -1
            }
            val n = minOf(len, inApp.remaining())
            inApp.get(b, off, n)
            n
        }

        override fun available(): Int = synchronized(readLock) { inApp.remaining() }
        override fun close() = this@EngineTlsSocket.close()
    }

    private val output = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed) throw java.io.IOException("socket closed")
            if (len > 0) send(ByteBuffer.wrap(b, off, len))
        }
        override fun flush() = netOut.flush()
        override fun close() = this@EngineTlsSocket.close()
    }

    override fun getInputStream(): InputStream = input
    override fun getOutputStream(): OutputStream = output
    override fun getInetAddress(): InetAddress? = raw.inetAddress
    override fun getPort() = raw.port
    override fun getLocalPort() = raw.localPort
    override fun setSoTimeout(timeout: Int) { raw.soTimeout = timeout }
    override fun getSoTimeout() = raw.soTimeout
    override fun isConnected() = raw.isConnected
    override fun isClosed() = closed || raw.isClosed
    override fun shutdownOutput() = raw.shutdownOutput()

    /** Says goodbye in TLS (close_notify) when it can, then closes the connection. */
    override fun close() {
        if (closed) return
        closed = true
        runCatching { engine.closeOutbound(); send(EMPTY) }
        runCatching { raw.close() }
    }

    private companion object { val EMPTY: ByteBuffer = ByteBuffer.allocate(0) }
}
