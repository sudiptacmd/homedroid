package dev.homedroid

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

/** On Android an uncaught throwable on any thread ends the whole app: no single connection may cause one. */
class HttpCrashTest {
    private val uncaught = AtomicReference<Throwable?>()
    private var before: Thread.UncaughtExceptionHandler? = null

    @Before fun watch() {
        before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught.set(e) }
    }

    @After fun restore() = Thread.setDefaultUncaughtExceptionHandler(before)

    private fun freePort() = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

    private fun get(port: Int, path: String): String = Socket(InetAddress.getLoopbackAddress(), port).use { s ->
        s.soTimeout = 4000
        s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: phone\r\n\r\n".toByteArray())
        s.getInputStream().bufferedReader().readLine().orEmpty()
    }

    @Test fun anErrorWhileServingDropsOnlyThatConnection() {
        val port = freePort()
        val http = Http(port, bindAddress = InetAddress.getLoopbackAddress()) { r ->
            // What Android's TLS socket throws when a handshake fails, or a TODO() left in a handler.
            if (r.path == "/boom") throw Error("javax.net.ssl.SSLException: Unable to parse TLS packet header")
            Response.json(org.json.JSONObject())
        }
        http.start()
        try {
            runCatching { get(port, "/boom") }
            Thread.sleep(200)
            assertNull("reached the uncaught handler", uncaught.get())
            assertEquals("HTTP/1.1 200 OK", get(port, "/"))
        } finally { http.stop() }
    }

    @Test fun aStackOverflowWhileServingDropsOnlyThatConnection() {
        val port = freePort()
        val http = Http(port, bindAddress = InetAddress.getLoopbackAddress()) { r ->
            if (r.path == "/deep") throw StackOverflowError()
            Response.json(org.json.JSONObject())
        }
        http.start()
        try {
            runCatching { get(port, "/deep") }
            Thread.sleep(200)
            assertNull("reached the uncaught handler", uncaught.get())
            assertEquals("HTTP/1.1 200 OK", get(port, "/"))
        } finally { http.stop() }
    }

    @Test fun jsonNestedTooDeeplyIsMalformedInput() {
        fun recurse(n: Int): Int = if (n < 0) 0 else 1 + recurse(n + 1)
        try {
            SafeJson.parse("[") { recurse(0); org.json.JSONObject() }
            org.junit.Assert.fail("accepted")
        } catch (e: org.json.JSONException) { assertEquals("Nested too deeply", e.message) }
        assertEquals(1, SafeJson.parse("{\"a\":1}").getInt("a"))
    }

    /** The app gates' ports, which answer plain HTTP and TLS. */
    @Test fun aTlsHandshakeHasATotalTimeLimit() = trickledHandshakeIsClosed { ssl ->
        Http(0, bindAddress = InetAddress.getLoopbackAddress(), sniffTls = ssl, handshakeMs = 1_500) { Response.json(org.json.JSONObject()) }
    }

    /** The dashboard's HTTPS port, which only answers TLS. */
    @Test fun aTlsHandshakeOnTheHttpsPortHasATotalTimeLimit() = trickledHandshakeIsClosed { ssl ->
        Http(0, bindAddress = InetAddress.getLoopbackAddress(), tls = ssl, configureTls = TlsCore::configureBrowserServer, handshakeMs = 1_500) { Response.json(org.json.JSONObject()) }
    }

    private fun trickledHandshakeIsClosed(server: (javax.net.ssl.SSLContext) -> Http) {
        val now = System.currentTimeMillis()
        val ca = TlsCore.newAuthority("Handshake test", now)
        val k = TlsCore.newKeyPair()
        val cert = TlsCore.parse(TlsCore.issueServer(k.public, ca.intermediate, ca.key, listOf("127.0.0.1"), now))
        val http = server(TlsCore.sslContext(TlsCore.ServerKeys(arrayOf(cert, ca.intermediate), k.private)))
        http.start()
        try {
            Socket(InetAddress.getLoopbackAddress(), http.localPort).use { s ->
                s.soTimeout = 10_000
                val out = s.getOutputStream()
                val started = System.nanoTime()
                // A handshake record header, then one byte every 300 ms: each read is quick, the whole never ends.
                out.write(byteArrayOf(0x16, 3, 1, 0x02, 0x00)); out.flush()
                var closed = false
                while (!closed && System.nanoTime() - started < 8_000_000_000L) {
                    Thread.sleep(300)
                    closed = try { out.write(1); out.flush(); false } catch (_: java.io.IOException) { true }
                    if (!closed) closed = try { s.soTimeout = 1; s.getInputStream().read() == -1 } catch (_: java.net.SocketTimeoutException) { false } catch (_: java.io.IOException) { true }
                }
                val seconds = (System.nanoTime() - started) / 1e9
                assertTrue("closed within the handshake limit (took ${"%.1f".format(seconds)} s)", closed && seconds < 5)
            }
        } finally { http.stop() }
    }
}
