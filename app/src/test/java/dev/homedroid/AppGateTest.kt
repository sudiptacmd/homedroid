package dev.homedroid

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** A gate in front of a fake app, over real sockets on loopback. */
class AppGateTest {
    private lateinit var app: ServerSocket
    private lateinit var gate: AppGate
    private val seen = CopyOnWriteArrayList<String>() // request heads (and bodies) the app got
    private var blocked = false

    @Before fun setUp() {
        app = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        Thread {
            while (!app.isClosed) {
                val s = try { app.accept() } catch (_: Exception) { break }
                Thread { serveApp(s) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
        gate = AppGate("Syncthing", 0, app.localPort, listOf("/.well-known/"), cookieName = "homedroid_session",
            session = { it.cookie("homedroid_session") == "good" },
            login = { _, pw -> if (pw == "right") Result.success("homedroid_session=good; Path=/; HttpOnly; SameSite=Strict") else Result.failure(Exception("Incorrect password")) },
            allowed = { !blocked },
            bindAddress = InetAddress.getLoopbackAddress())
        gate.start()
    }

    @After fun tearDown() { gate.stop(); app.close() }

    /** The fake app: answers with what it received, or echoes a WebSocket after the handshake. */
    private fun serveApp(s: Socket) = s.use {
        val input = s.getInputStream()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) { val c = input.read(); if (c < 0) return; head.append(c.toChar()) }
        val len = Regex("(?im)^content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
        val body = String(input.readNBytes(len))
        seen += head.toString() + body
        val out = s.getOutputStream()
        if (head.contains("upgrade: websocket")) {
            out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n".toByteArray()); out.flush()
            val b = ByteArray(5); input.readNBytes(b, 0, 5); out.write("echo:".toByteArray() + b); out.flush()
            return
        }
        val reply = "app saw: ${head.lineSequence().first()} body=$body"
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nSet-Cookie: CSRF-Token-X=1\r\nContent-Length: ${reply.length}\r\nConnection: close\r\n\r\n$reply".toByteArray())
        out.flush()
    }

    private class Reply(val status: Int, val headers: String, val body: String)

    private fun send(raw: String): Reply = Socket(InetAddress.getLoopbackAddress(), gate.localPort).use { s ->
        s.soTimeout = 5000
        s.getOutputStream().write(raw.toByteArray()); s.getOutputStream().flush()
        val text = s.getInputStream().readBytes().toString(Charsets.UTF_8)
        Reply(text.substringAfter(' ').take(3).toInt(), text.substringBefore("\r\n\r\n"), text.substringAfter("\r\n\r\n"))
    }

    private fun get(target: String, headers: String = "") = send("GET $target HTTP/1.1\r\nHost: phone\r\n$headers\r\n")

    @Test fun anAppWithItsOwnLoginGetsPagesAndTokenCallsWithoutTheDashboardPassword() {
        gate.stop()
        gate = AppGate("Home Assistant", 0, app.localPort, listOf("/auth/"), appAuth = true, closed = listOf("/api/onboarding"),
            cookieName = "homedroid_session", session = { false },
            login = { _, _ -> Result.failure(Exception("no")) }, bindAddress = InetAddress.getLoopbackAddress())
        gate.start()
        val page = get("/lovelace/0?external_auth=1", "Accept: text/html,application/xhtml+xml\r\n")
        assertEquals(200, page.status)
        assertTrue(page.body, page.body.contains("app saw: GET /lovelace/0?external_auth=1"))
        val call = get("/api/states", "Accept: application/json\r\nAuthorization: Bearer abc.def\r\n")
        assertEquals(200, call.status)
        assertTrue("the token reaches the app, which checks it", seen.last().contains("authorization: Bearer abc.def", ignoreCase = true))
        assertEquals("what needs no token in the app needs none here", 200, get("/local/plan.png").status)
        val before = seen.size
        val setup = "{}"
        assertEquals("the first-account setup needs the dashboard", 401, send("POST /api/onboarding/users HTTP/1.1\r\nHost: phone\r\n" +
            "Authorization: Bearer x\r\nContent-Length: ${setup.length}\r\n\r\n$setup").status)
        assertEquals("nothing else reached the app", before, seen.size)
    }

    @Test fun withoutASessionABrowserIsSentToLogIn() {
        val r = get("/rest/system?x=1", "Accept: text/html\r\n")
        assertEquals(302, r.status)
        assertTrue(r.headers, r.headers.contains("Location: /__homedroid/login?next=%2Frest%2Fsystem%3Fx%3D1"))
        assertEquals(401, get("/rest/events", "Accept: application/json\r\n").status)
        assertTrue("nothing reached the app", seen.isEmpty())
        val page = get("/__homedroid/login?next=%2Frest").body
        assertTrue(page.contains("Syncthing") && page.contains("name=\"password\""))
    }

    @Test fun loggingInSetsTheSessionAndGoesBack() {
        val form = "password=right&next=%2Frest%2Fsystem"
        val ok = send("POST /__homedroid/login HTTP/1.1\r\nHost: phone\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: ${form.length}\r\n\r\n$form")
        assertEquals(303, ok.status)
        assertTrue(ok.headers.contains("Location: /rest/system"))
        assertTrue(ok.headers.contains("Set-Cookie: homedroid_session=good"))
        val bad = "password=wrong&next=https%3A%2F%2Fevil.example"
        val no = send("POST /__homedroid/login HTTP/1.1\r\nHost: phone\r\nContent-Length: ${bad.length}\r\n\r\n$bad")
        assertEquals(401, no.status)
        assertTrue(no.body.contains("Incorrect password"))
        assertFalse(no.body.contains("evil.example"))
        val cross = send("POST /__homedroid/login HTTP/1.1\r\nHost: phone\r\nSec-Fetch-Site: cross-site\r\nContent-Length: ${form.length}\r\n\r\n$form")
        assertEquals("another site's form can't log anyone in", 403, cross.status)
    }

    @Test fun withASessionEverythingIsPassedOnAsSent() {
        val r = get("/rest/db/file?folder=a%2Fb&file=x%20y", "Cookie: homedroid_session=good; CSRF-Token-X=1\r\nX-CSRF-Token-X: t\r\n")
        assertEquals(200, r.status)
        assertTrue(r.body, r.body.startsWith("app saw: GET /rest/db/file?folder=a%2Fb&file=x%20y HTTP/1.1"))
        assertTrue("the app's own cookies come back", r.headers.contains("Set-Cookie: CSRF-Token-X=1"))
        val head = seen.single()
        assertTrue(head, head.contains("Host: phone\r\n"))
        assertTrue(head.contains("cookie: CSRF-Token-X=1\r\n"))
        assertFalse("the dashboard session stays with Homedroid", head.contains("homedroid_session"))
        assertTrue(head.contains("x-csrf-token-x: t\r\n"))
    }

    @Test fun bodiesAndOtherMethodsArePassedOn() {
        val body = """{"a":1}"""
        val r = send("PATCH /rest/config/gui HTTP/1.1\r\nHost: phone\r\nCookie: homedroid_session=good\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\n\r\n$body")
        assertEquals(200, r.status)
        assertTrue(r.body, r.body.contains("PATCH /rest/config/gui") && r.body.endsWith("body=$body"))
    }

    @Test fun openPathsNeedNoSession() {
        assertEquals(200, get("/.well-known/jmap", "Accept: application/json\r\n").status)
        assertEquals(302, get("/admin", "Accept: text/html\r\n").status)
        // Out of the open prefix, raw or encoded once or twice: not without a session.
        for (t in listOf("/.well-known/../admin", "/.well-known/%2e%2e/admin", "/.well-known/%252e%252e/admin", "/.well-known/..%2fadmin"))
            assertEquals(t, 401, get(t, "Accept: application/json\r\n").status)
        assertEquals(1, seen.size)
    }

    @Test fun webSocketsAreConnectedBothWays() {
        Socket(InetAddress.getLoopbackAddress(), gate.localPort).use { s ->
            s.soTimeout = 5000
            s.getOutputStream().write(("GET /ws HTTP/1.1\r\nHost: phone\r\nCookie: homedroid_session=good\r\nUpgrade: websocket\r\n" +
                "Connection: Upgrade\r\nSec-WebSocket-Key: abc\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray())
            val r = BufferedReader(InputStreamReader(s.getInputStream()))
            assertEquals("HTTP/1.1 101 Switching Protocols", r.readLine())
            while (r.readLine().isNotEmpty()) Unit
            s.getOutputStream().write("hello".toByteArray()); s.getOutputStream().flush()
            val got = CharArray(10); var n = 0
            while (n < 10) { val k = r.read(got, n, 10 - n); if (k < 0) break; n += k }
            assertEquals("echo:hello", String(got, 0, n))
        }
    }

    /** An app that keeps the connection and answers whatever else arrives on it, as for HTTP/1.1. */
    private fun keepAliveApp(got: CopyOnWriteArrayList<String>): ServerSocket {
        val server = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
        Thread {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Exception) { break }
                Thread {
                    s.use {
                        while (true) {
                            val head = GateCore.readHead(s.getInputStream()) ?: break
                            got += head
                            s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray())
                        }
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
        return server
    }

    @Test fun aRefusedUpgradeCannotCarryASecondRequestPastTheGate() {
        val got = CopyOnWriteArrayList<String>()
        keepAliveApp(got).use { server ->
            gate.stop()
            gate = AppGate("Home Assistant", 0, server.localPort, emptyList(), appAuth = true, closed = listOf("/api/onboarding"),
                cookieName = "homedroid_session", session = { false }, login = { _, _ -> Result.failure(Exception("no")) },
                bindAddress = InetAddress.getLoopbackAddress())
            gate.start()
            val r = send("GET /static/x HTTP/1.1\r\nHost: phone\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n" +
                "POST /api/onboarding/users HTTP/1.1\r\nHost: phone\r\nContent-Length: 0\r\n\r\n")
            assertEquals(200, r.status)
            assertEquals("ok", r.body)
            assertTrue(r.headers, r.headers.contains("Connection: close"))
            Thread.sleep(200)
            assertEquals(got.toString(), 1, got.size)
        }
    }

    @Test fun aSecondRequestOnAPlainConnectionNeverReachesTheApp() {
        val got = CopyOnWriteArrayList<String>()
        keepAliveApp(got).use { server ->
            gate.stop()
            gate = AppGate("X", 0, server.localPort, listOf("/open"), cookieName = "c", session = { false },
                login = { _, _ -> Result.failure(Exception("no")) }, bindAddress = InetAddress.getLoopbackAddress())
            gate.start()
            Socket(InetAddress.getLoopbackAddress(), gate.localPort).use { s ->
                s.getOutputStream().write(("GET /open HTTP/1.1\r\nHost: phone\r\n\r\nGET /admin HTTP/1.1\r\nHost: phone\r\n\r\n").toByteArray())
                Thread.sleep(300)
            }
            assertEquals(got.toString(), 1, got.size)
        }
    }

    @Test fun anotherPortOfThisPhoneCannotPostTheLoginForm() {
        val form = "password=right&next=%2F"
        fun post(origin: String) = send("POST /__homedroid/login HTTP/1.1\r\nHost: phone:8384\r\nOrigin: $origin\r\nContent-Length: ${form.length}\r\n\r\n$form").status
        assertEquals(403, post("http://phone:9000"))
        assertEquals(403, post("null"))
        assertEquals(303, post("http://phone:8384"))
    }

    @Test fun loggingOutEndsAnOpenWebSocket() {
        var signedIn = true
        gate.stop()
        gate = AppGate("X", 0, app.localPort, emptyList(), cookieName = "c", session = { signedIn },
            login = { _, _ -> Result.failure(Exception("no")) }, bindAddress = InetAddress.getLoopbackAddress())
        gate.start()
        Socket(InetAddress.getLoopbackAddress(), gate.localPort).use { s ->
            s.soTimeout = 5000
            s.getOutputStream().write(("GET /ws HTTP/1.1\r\nHost: phone\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n").toByteArray())
            val input = s.getInputStream()
            assertTrue(GateCore.readHead(input)!!.startsWith("HTTP/1.1 101"))
            signedIn = false
            val end = try { input.read() } catch (_: java.net.SocketException) { -1 }
            assertEquals(-1, end)
        }
    }

    @Test fun turnedOffPassesEverythingOnAsBefore() {
        var on = false
        gate.stop()
        gate = AppGate("X", 0, app.localPort, emptyList(), cookieName = "c", session = { false },
            login = { _, _ -> Result.failure(Exception("no")) }, enforce = { on }, bindAddress = InetAddress.getLoopbackAddress())
        gate.start()
        assertEquals(200, get("/rest/system", "Accept: application/json\r\n").status)
        assertTrue("the app's Host is kept", seen.last().contains("Host: phone\r\n"))
        on = true
        assertEquals(401, get("/rest/system", "Accept: application/json\r\n").status)
    }

    @Test fun manyOpenWebSocketsDoNotBlockNewRequests() {
        val open = (1..40).map {
            Socket(InetAddress.getLoopbackAddress(), gate.localPort).also { s ->
                s.soTimeout = 5000
                s.getOutputStream().write(("GET /ws HTTP/1.1\r\nHost: phone\r\nCookie: homedroid_session=good\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n").toByteArray())
                assertTrue(GateCore.readHead(s.getInputStream())!!.startsWith("HTTP/1.1 101"))
            }
        }
        try { assertEquals(302, get("/", "Accept: text/html\r\n").status) } finally { open.forEach { it.close() } }
    }

    @Test fun aStoppedAppAndTheFirewall() {
        app.close()
        Thread.sleep(100)
        val r = get("/", "Cookie: homedroid_session=good\r\n")
        assertEquals(502, r.status)
        assertTrue(r.body.contains("Syncthing isn't running"))
        blocked = true
        assertEquals(403, get("/__homedroid/login").status)
        assertEquals("the firewall guards logging in, not what the app served before", 502,
            get("/", "Cookie: homedroid_session=good\r\n").status)
    }
}
