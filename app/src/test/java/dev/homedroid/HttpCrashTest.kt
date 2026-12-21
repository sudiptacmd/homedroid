package dev.homedroid

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
