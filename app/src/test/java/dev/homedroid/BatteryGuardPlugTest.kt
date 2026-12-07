package dev.homedroid

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections

/** [BatteryGuardPlug] against a stand-in plug on a local socket. No real plug is involved. */
class BatteryGuardPlugTest {
    /** Answers every request with [status] (and [location] for a redirect) and remembers the request lines. */
    private class Plug(private val status: Int, private val location: String? = null, private val silent: Boolean = false) {
        val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val url get() = "http://127.0.0.1:${server.localPort}"
        private val thread = Thread {
            try {
                while (true) server.accept().use { s ->
                    val head = StringBuilder()
                    val input = s.getInputStream()
                    while (!head.endsWith("\r\n\r\n")) { val c = input.read(); if (c < 0) break; head.append(c.toChar()) }
                    requests += head.lineSequence().first()
                    if (silent) { Thread.sleep(1_500); return@use }
                    s.getOutputStream().apply {
                        write(("HTTP/1.1 $status X\r\n" + (location?.let { "Location: $it\r\n" } ?: "") + "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                        flush()
                    }
                }
            } catch (_: Exception) {
                // closed
            }
        }.apply { isDaemon = true; start() }
        fun close() { server.close(); thread.join(3_000) }
    }

    private val plugs = mutableListOf<Plug>()
    private fun plug(status: Int, location: String? = null, silent: Boolean = false) = Plug(status, location, silent).also { plugs += it }
    @After fun closeAll() = plugs.forEach { it.close() }

    @Test fun aPlugThatAnswers2xxSwitched() {
        val p = plug(200)
        val got = BatteryGuardPlug.request("${p.url}/relay/0?turn=on", "GET")
        assertTrue(got.ok); assertEquals("answered", got.code); assertEquals(200, got.status)
        assertEquals("GET /relay/0?turn=on HTTP/1.1", p.requests.single())
        val post = BatteryGuardPlug.request("${p.url}/api/webhook/secret-token", "POST")
        assertTrue(post.ok)
        assertEquals("POST /api/webhook/secret-token HTTP/1.1", p.requests.last())
    }

    @Test fun anErrorStatusIsNotASwitch() {
        val got = BatteryGuardPlug.request("${plug(500).url}/on", "GET")
        assertFalse(got.ok); assertEquals("refused", got.code); assertEquals(500, got.status)
        assertEquals("refused", BatteryGuardPlug.request("${plug(401).url}/on", "GET").code)
    }

    @Test fun aRedirectIsReportedAndNeverFollowed() {
        val elsewhere = plug(200)
        for (status in listOf(301, 302, 307, 308)) {
            val p = plug(status, "${elsewhere.url}/stolen")
            val got = BatteryGuardPlug.request("${p.url}/api/webhook/secret-token", "POST")
            assertFalse(got.ok); assertEquals("redirect", got.code); assertEquals(status, got.status)
            assertEquals(1, p.requests.size)
        }
        assertTrue("the redirect target must not be contacted", elsewhere.requests.isEmpty())
    }

    @Test fun aPlugThatIsGoneOrSilentIsNamedByKindOnly() {
        val gone = plug(200).also { it.close() }
        val refused = BatteryGuardPlug.request("${gone.url}/api/webhook/secret-token?key=hunter2", "GET", 1_000, 1_000)
        assertFalse(refused.ok); assertEquals("unreachable", refused.code); assertEquals(0, refused.status)
        val slow = BatteryGuardPlug.request("${plug(200, silent = true).url}/api/webhook/secret-token", "GET", 1_000, 300)
        assertEquals("timeout", slow.code)
        assertEquals("unreachable", BatteryGuardPlug.request("http://plug.invalid/secret-token", "GET", 1_000, 1_000).code)
        for (o in listOf(refused, slow)) { assertFalse(o.text.contains("secret-token")); assertFalse(o.text.contains("hunter2")); assertFalse(o.text.contains("127.0.0.1")) }
    }
}
