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
    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()
    private val config by lazy { tmp.newFile("config.xml").apply { writeText(syncthing("realkey")) } }
    private fun syncthing(key: String) = "<configuration><device/><gui enabled=\"true\"><apikey>$key</apikey></gui></configuration>"
    private fun keyAuth(port: Int) = GateAuth(GateAuthCore.SYNCTHING, { config }, port)

    private lateinit var app: ServerSocket
    private lateinit var gate: AppGate
    private val seen = CopyOnWriteArrayList<String>() // request heads (and bodies) the app got
    private var blocked = false
    // The gate's port also answers TLS with these, as on the phone; every test below also shows
    // that plain HTTP still works on it.
    private val authority = TlsCore.newAuthority("Gate test", System.currentTimeMillis())
    private val serverKey = TlsCore.newKeyPair()
    private val serverCert = TlsCore.parse(TlsCore.issueServer(serverKey.public, authority.intermediate, authority.key,
        listOf("127.0.0.1", "localhost"), System.currentTimeMillis()))

    @Before fun setUp() {
        app = ServerSocket(0, 50, InetAddress.getByName(GateAuthCore.APP_HOST))
        Thread {
            while (!app.isClosed) {
                val s = try { app.accept() } catch (_: Exception) { break }
                Thread { serveApp(s) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
        gate = AppGate("Syncthing", 0, app.localPort, keyAuth(app.localPort), cookieNames = listOf("homedroid_session"),
            session = { it.cookie("homedroid_session") == "good" },
            login = { _, pw -> if (pw == "right") Result.success("homedroid_session=good; Path=/; HttpOnly; SameSite=Strict") else Result.failure(Exception("Incorrect password")) },
            allowed = { !blocked },
            bindAddress = InetAddress.getLoopbackAddress(),
            tls = TlsCore.sslContext(TlsCore.ServerKeys(arrayOf(serverCert, authority.intermediate), serverKey.private)))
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

    @Test fun onlyTheAppsRealKeyPassesWithoutASession() {
        assertEquals(200, get("/rest/system", "X-API-Key: realkey\r\n").status)
        assertEquals(200, get("/rest/system", "AUTHORIZATION: bEaReR realkey\r\n").status)
        assertEquals(200, get("/rest/system", "x-Api-KEY: realkey\r\n").status)
        assertEquals(3, seen.size)
    }

    @Test fun madeUpCredentialsNeverReachTheApp() {
        for (h in listOf("X-API-Key: x\r\n", "X-API-Key: \r\n", "Authorization: Basic YWRtaW46eA==\r\n", "Authorization: Bearer junk\r\n",
            "Authorization: a b\r\n")) assertTrue(h, get("/rest/system", h).status in listOf(401, 429))
        assertEquals("the key in the URL is not a credential", 401, get("/rest/system?apikey=realkey&X-API-Key=realkey").status)
        assertEquals("duplicates are refused", 400, get("/rest/system", "X-API-Key: x\r\nx-api-key: realkey\r\n").status)
        assertEquals(401, send("GET /ws HTTP/1.1\r\nHost: phone\r\nX-API-Key: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n").status)
        assertTrue(seen.toString(), seen.isEmpty())
    }

    @Test fun repeatedWrongKeysAreLockedOutWithoutTouchingSessions() {
        repeat(AuthSecurity.PEER_LIMIT) { get("/rest/system", "X-API-Key: guess$it\r\n") }
        assertEquals(429, get("/rest/system", "X-API-Key: realkey\r\n").status)
        assertEquals(200, get("/rest/system", "Cookie: homedroid_session=good\r\n").status)
    }

    @Test fun aChangedKeyIsReadAgainAndAnUnreadableFileFailsClosed() {
        assertEquals(200, get("/", "X-API-Key: realkey\r\n").status)
        config.writeText(syncthing("anotherkey"))
        config.setLastModified(config.lastModified() + 5000)
        assertEquals(401, get("/", "X-API-Key: realkey\r\n").status)
        assertEquals(200, get("/", "X-API-Key: anotherkey\r\n").status)
        config.delete()
        assertEquals(401, get("/", "X-API-Key: anotherkey\r\n").status)
    }

    @Test fun anAppWithoutAKeyLetsNoCredentialThrough() {
        config.writeText("<configuration><gui/></configuration>")
        for (h in listOf("X-API-Key: x\r\n", "Authorization: Bearer x\r\n")) assertEquals(401, get("/", h).status)
        assertTrue(seen.isEmpty())
    }

    @Test fun aSessionFromAnotherPortsPageDoesNotCount() {
        val cookie = "Cookie: homedroid_session=good\r\n"
        assertEquals(401, send("POST /rest/x HTTP/1.1\r\nHost: phone:8384\r\nOrigin: http://phone:9000\r\n${cookie}Content-Length: 0\r\n\r\n").status)
        assertEquals(200, send("POST /rest/x HTTP/1.1\r\nHost: phone:8384\r\nOrigin: http://phone:8384\r\n${cookie}Content-Length: 0\r\n\r\n").status)
    }

    @Test fun aSessionCountsAcrossThePhonesPortsAndBehindHttps() {
        val cookie = "Cookie: homedroid_session=good\r\n"
        assertEquals(200, send("GET / HTTP/1.1\r\nHost: phone:8384\r\nSec-Fetch-Site: same-site\r\nSec-Fetch-Mode: navigate\r\n$cookie\r\n").status)
        assertEquals(200, send("POST /rest/x HTTP/1.1\r\nHost: sync.example.com\r\nOrigin: https://sync.example.com\r\n${cookie}Content-Length: 0\r\n\r\n").status)
    }

    @Test fun aForgedCloudflareAddressDoesNotEvadeTheLockout() {
        repeat(AuthSecurity.PEER_LIMIT) { get("/", "X-API-Key: guess\r\nCF-Connecting-IP: 10.0.0.$it\r\n") }
        assertEquals(429, get("/", "X-API-Key: guess\r\nCF-Connecting-IP: 10.0.9.9\r\n").status)
    }

    @Test fun spoofedAddressesNeverReachTheApp() {
        get("/", "Cookie: homedroid_session=good\r\nX-Forwarded-For: 1.2.3.4\r\nX-Real-IP: 1.2.3.4\r\nTrue-Client-IP: 1.2.3.4\r\n" +
            "CF-Connecting-IP: 1.2.3.4\r\nForwarded: for=1.2.3.4\r\n")
        assertFalse(seen.single(), seen.single().contains("1.2.3.4"))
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
        val server = ServerSocket(0, 10, InetAddress.getByName(GateAuthCore.APP_HOST))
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
            gate = AppGate("X", 0, server.localPort, keyAuth(server.localPort), cookieNames = listOf("c"), session = { false },
                login = { _, _ -> Result.failure(Exception("no")) }, bindAddress = InetAddress.getLoopbackAddress())
            gate.start()
            val r = send("GET /static/x HTTP/1.1\r\nHost: phone\r\nX-API-Key: realkey\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n" +
                "POST /admin HTTP/1.1\r\nHost: phone\r\nContent-Length: 0\r\n\r\n")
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
            gate = AppGate("X", 0, server.localPort, keyAuth(server.localPort), cookieNames = listOf("c"), session = { false },
                login = { _, _ -> Result.failure(Exception("no")) }, bindAddress = InetAddress.getLoopbackAddress())
            gate.start()
            Socket(InetAddress.getLoopbackAddress(), gate.localPort).use { s ->
                s.getOutputStream().write(("GET /open HTTP/1.1\r\nHost: phone\r\nX-API-Key: realkey\r\n\r\nGET /admin HTTP/1.1\r\nHost: phone\r\n\r\n").toByteArray())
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
        gate = AppGate("X", 0, app.localPort, cookieNames = listOf("c"), session = { signedIn },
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
        gate = AppGate("X", 0, app.localPort, cookieNames = listOf("c"), session = { false },
            login = { _, _ -> Result.failure(Exception("no")) }, enforce = { on }, bindAddress = InetAddress.getLoopbackAddress())
        gate.start()
        assertEquals(200, get("/rest/system", "Accept: application/json\r\n").status)
        assertTrue("the app's Host is kept", seen.last().contains("Host: phone\r\n"))
        on = true
        assertEquals(401, get("/rest/system", "Accept: application/json\r\n").status)
    }

    @Test fun turningTheLoginBackOnEndsAnonymousConnections() {
        var on = false
        gate.stop()
        gate = AppGate("X", 0, app.localPort, cookieNames = listOf("c"), session = { false },
            login = { _, _ -> Result.failure(Exception("no")) }, enforce = { on }, bindAddress = InetAddress.getLoopbackAddress())
        gate.start()
        Socket(InetAddress.getLoopbackAddress(), gate.localPort).use { s ->
            s.soTimeout = 5000
            s.getOutputStream().write("GET /ws HTTP/1.1\r\nHost: phone\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n".toByteArray())
            assertTrue(GateCore.readHead(s.getInputStream())!!.startsWith("HTTP/1.1 101"))
            on = true
            assertEquals(-1, try { s.getInputStream().read() } catch (_: java.net.SocketException) { -1 })
        }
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

    /** The same port over HTTPS, trusting only the root, with the host name checked as a browser does. */
    private fun sendTls(raw: String): Reply {
        val trust = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("root", authority.root) }
        val ctx = javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(null, javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }.trustManagers, null)
        }
        return (ctx.socketFactory.createSocket(InetAddress.getLoopbackAddress(), gate.localPort) as javax.net.ssl.SSLSocket).use { s ->
            s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            s.soTimeout = 5000
            s.outputStream.write(raw.toByteArray()); s.outputStream.flush()
            val text = s.inputStream.readBytes().toString(Charsets.UTF_8)
            Reply(text.substringAfter(' ').take(3).toInt(), text.substringBefore("\r\n\r\n"), text.substringAfter("\r\n\r\n"))
        }
    }

    @Test fun thePortAlsoAnswersHttpsWithTheDashboardCertificate() {
        val login = sendTls("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/html\r\n\r\n")
        assertEquals(302, login.status)
        assertTrue(login.headers.contains("Location: /__homedroid/login?next=%2F"))
        val r = sendTls("GET /rest/system HTTP/1.1\r\nHost: 127.0.0.1\r\nCookie: homedroid_session=good\r\n\r\n")
        assertEquals(200, r.status)
        assertTrue(r.body, r.body.startsWith("app saw: GET /rest/system HTTP/1.1"))
        assertFalse("the session stays with Homedroid over HTTPS too", seen.last().contains("homedroid_session"))
        assertEquals("plain HTTP still works on the same port", 302, get("/", "Accept: text/html\r\n").status)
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

    /** A gate that also speaks TLS, as on a phone with HTTPS; [httpsOnly] as the dashboard's setting. */
    private fun tlsGate(httpsOnly: Boolean, logins: java.util.concurrent.atomic.AtomicInteger): AppGate {
        val now = System.currentTimeMillis()
        val ca = TlsCore.newAuthority("Gate test", now)
        val k = TlsCore.newKeyPair()
        val cert = TlsCore.parse(TlsCore.issueServer(k.public, ca.intermediate, ca.key, listOf("127.0.0.1"), now))
        return AppGate("Syncthing", 0, app.localPort, keyAuth(app.localPort), cookieNames = listOf("hd_session"),
            session = { it.cookie("hd_session") == "good" },
            login = { _, pw -> logins.incrementAndGet(); if (pw == "right") Result.success("hd_session=good; Path=/") else Result.failure(Exception("Incorrect password")) },
            bindAddress = InetAddress.getLoopbackAddress(),
            tls = TlsCore.sslContext(TlsCore.ServerKeys(arrayOf(cert, ca.intermediate), k.private)),
            // The tests connect from loopback, which HTTPS only leaves alone on the phone: count it as the network here.
            httpsOnly = { httpsOnly }, httpsExempt = { false })
    }

    private fun sendTlsAnyCert(raw: String): Reply {
        val any = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
        }
        val ctx = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf(any), null) }
        return (ctx.socketFactory.createSocket(InetAddress.getLoopbackAddress(), gate.localPort) as javax.net.ssl.SSLSocket).use { s ->
            s.soTimeout = 5000
            s.outputStream.write(raw.toByteArray()); s.outputStream.flush()
            val text = s.inputStream.readBytes().toString(Charsets.UTF_8)
            Reply(text.substringAfter(' ').take(3).toInt(), text.substringBefore("\r\n\r\n"), text.substringAfter("\r\n\r\n"))
        }
    }

    @Test fun httpsOnlySendsBrowsersToHttpsAndRefusesThePasswordOverPlainHttp() {
        gate.stop()
        val logins = java.util.concurrent.atomic.AtomicInteger()
        gate = tlsGate(httpsOnly = true, logins).also { it.start() }
        val port = gate.localPort
        val page = send("GET /__homedroid/login?next=%2F HTTP/1.1\r\nHost: 192.168.1.42:$port\r\n\r\n")
        assertEquals(302, page.status)
        assertTrue(page.headers, page.headers.contains("Location: https://192.168.1.42:$port/__homedroid/login?next=%2F"))
        val app = send("GET /rest/system HTTP/1.1\r\nHost: 192.168.1.42:$port\r\nAccept: text/html\r\n\r\n")
        assertEquals(302, app.status)
        assertTrue(app.headers, app.headers.contains("Location: https://192.168.1.42:$port/rest/system"))
        val form = "password=right&next=%2F"
        val post = send("POST /__homedroid/login HTTP/1.1\r\nHost: 192.168.1.42:$port\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: ${form.length}\r\n\r\n$form")
        assertEquals("the password is refused over plain HTTP", 403, post.status)
        assertFalse("and no session is made", post.headers.contains("Set-Cookie", ignoreCase = true))
        assertEquals("the password was never checked", 0, logins.get())
        // The app's own credentials still work over HTTP, for scripts.
        assertEquals(200, send("GET /rest/system HTTP/1.1\r\nHost: phone\r\nX-API-Key: realkey\r\n\r\n").status)
        // Over HTTPS the same login works.
        val tls = sendTlsAnyCert("POST /__homedroid/login HTTP/1.1\r\nHost: 192.168.1.42:$port\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: ${form.length}\r\n\r\n$form")
        assertEquals(303, tls.status)
        assertEquals(1, logins.get())
    }

    @Test fun withoutHttpsOnlyPlainHttpLoginStillWorks() {
        gate.stop()
        val logins = java.util.concurrent.atomic.AtomicInteger()
        gate = tlsGate(httpsOnly = false, logins).also { it.start() }
        val form = "password=right&next=%2F"
        val post = send("POST /__homedroid/login HTTP/1.1\r\nHost: phone\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: ${form.length}\r\n\r\n$form")
        assertEquals(303, post.status)
        assertEquals(200, get("/__homedroid/login").status)
    }
}
