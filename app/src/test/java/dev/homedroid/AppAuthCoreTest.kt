package dev.homedroid

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AppAuthCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun absApp(port: Int = 13378) = AppDef(
        id = "audiobookshelf",
        name = "Audiobookshelf",
        description = "desc",
        port = port,
        size = "430 MB",
        install = "true",
        uninstall = "true",
        data = emptyList(),
        run = emptyList(),
        env = emptyMap(),
        storagePath = "/media",
        storageLabel = "Audiobook library",
        storageShared = null,
        noticePattern = null,
        noticeText = null,
        images = emptyMap(),
        services = emptyList(),
        arches = emptyList(),
        authSetup = AuthSetupSpec(kind = "audiobookshelf", dataDir = "config"),
    )

    private fun httpServerTransport(port: Int) = AppAuth.HttpTransport { method, path, jsonBody ->
        val conn = (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            setRequestProperty("Connection", "close")
            if (jsonBody != null) {
                val bytes = jsonBody.toByteArray(Charsets.UTF_8)
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
            }
        }
        try {
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            AppAuthCore.RawHttpReply(code, text)
        } finally {
            conn.disconnect()
        }
    }

    @Test fun statusFailsClosedWithoutDbOrRootUser() {
        val missingNoMarker = AppAuthCore.status(dbExists = false, stateMarker = null)
        assertEquals(AppAuthCore.LoginSetupStatus(pending = true, localOnly = true), missingNoMarker)

        val missingStaleConfigured = AppAuthCore.status(dbExists = false, stateMarker = "configured")
        assertEquals(AppAuthCore.LoginSetupStatus(pending = true, localOnly = true), missingStaleConfigured)

        val dbPending = AppAuthCore.status(dbExists = true, stateMarker = " pending \n")
        assertEquals(AppAuthCore.LoginSetupStatus(pending = true, localOnly = true), dbPending)

        assertNull(AppAuthCore.status(dbExists = true, stateMarker = "configured\n"))
        assertNull(AppAuthCore.status(dbExists = true, stateMarker = null) { true })
        assertEquals(
            AppAuthCore.LoginSetupStatus(pending = true, localOnly = true),
            AppAuthCore.status(dbExists = true, stateMarker = null) { false },
        )
        assertEquals(
            AppAuthCore.LoginSetupStatus(pending = true, localOnly = true),
            AppAuthCore.status(dbExists = true, stateMarker = "unexpected") { null },
        )
    }

    @Test fun validatesCredentialsAndFormatsPayloads() {
        assertNull(AppAuthCore.validateCredentials("  admin  ", "correct-horse", "correct-horse"))
        assertNull(AppAuthCore.validateCredentials("root", "12345678", null))
        assertNotNull(AppAuthCore.validateCredentials("   ", "12345678", null))
        assertNotNull(AppAuthCore.validateCredentials("a".repeat(65), "12345678", null))
        assertNotNull(AppAuthCore.validateCredentials("admin\n", "12345678", null))
        assertNotNull(AppAuthCore.validateCredentials("adm\nin", "12345678", null))
        assertNotNull(AppAuthCore.validateCredentials("admin", "short", "short"))
        assertNotNull(AppAuthCore.validateCredentials("admin", "x".repeat(129), null))
        assertNotNull(AppAuthCore.validateCredentials("admin", "1234567\u0000", null))
        assertEquals("Passwords do not match", AppAuthCore.validateCredentials("admin", "12345678", "87654321"))

        val payload = AppAuthCore.buildAudiobookshelfInitPayload("  admin  ", "pa\$\$word123")
        val newRoot = payload.getJSONObject("newRoot")
        assertEquals("admin", newRoot.getString("username"))
        assertEquals("pa\$\$word123", newRoot.getString("password"))
    }

    @Test fun formatsAndParsesSocketHttpMessages() {
        val getReq = String(AppAuthCore.formatSocketHttpRequest("GET", "/status"), Charsets.ISO_8859_1)
        assertTrue(getReq.startsWith("GET /status HTTP/1.1\r\n"))
        assertTrue("Host: localhost\r\n" in getReq)
        assertTrue("Connection: close\r\n" in getReq)
        assertTrue(getReq.endsWith("\r\n\r\n"))

        val json = """{"note":"olá"}"""
        val jsonBytes = json.toByteArray(Charsets.UTF_8)
        val postReq = String(AppAuthCore.formatSocketHttpRequest("POST", "/init", json), Charsets.UTF_8)
        assertTrue(postReq.startsWith("POST /init HTTP/1.1\r\n"))
        assertTrue("Content-Length: ${jsonBytes.size}\r\n" in postReq)
        assertTrue(postReq.endsWith("\r\n\r\n$json"))

        // Content-Length response
        val clReply = AppAuthCore.parseSocketHttpReply(
            ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${jsonBytes.size}\r\n\r\n" + json)
                .toByteArray(Charsets.UTF_8),
        )!!
        assertEquals(200, clReply.code)
        assertEquals(json, clReply.body)

        // Chunked response
        val chunked = AppAuthCore.parseSocketHttpReply(
            ("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" +
                "7\r\n{\"isIn\"\r\n" +
                "9\r\nit:false}\r\n" +
                "0\r\n\r\n").toByteArray(Charsets.UTF_8),
        )!!
        assertEquals(200, chunked.code)
        assertEquals("{\"isIn\"it:false}", chunked.body)

        // HTTP/1.0 EOF-delimited 500 error
        val errReply = AppAuthCore.parseSocketHttpReply(
            "HTTP/1.0 500 Internal Server Error\r\nConnection: close\r\n\r\nAlready initialized".toByteArray(Charsets.UTF_8),
        )!!
        assertEquals(500, errReply.code)
        assertEquals("Already initialized", errReply.body)

        // Truncated, malformed, or overflowing replies fail closed (null)
        assertNull(AppAuthCore.parseSocketHttpReply("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nabc".toByteArray()))
        assertNull(AppAuthCore.parseSocketHttpReply("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nabc".toByteArray()))
        assertNull(AppAuthCore.parseSocketHttpReply("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n7fffffff\r\nabc".toByteArray()))
        assertNull(AppAuthCore.parseSocketHttpReply("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nffffffff\r\nabc".toByteArray()))
        assertNull(AppAuthCore.parseSocketHttpReply("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n-1\r\nabc".toByteArray()))
        assertNull(AppAuthCore.parseSocketHttpReply("not-http".toByteArray()))
        assertNull(AppAuthCore.parseSocketHttpReply("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n".toByteArray()))
    }

    @Test fun parsesStatusAndSanitizesErrors() {
        val uninit = AppAuthCore.parseAudiobookshelfStatus("""{"app":"audiobookshelf","serverVersion":"2.38.0","isInit":false}""")!!
        assertFalse(uninit.isInit)
        assertEquals("2.38.0", uninit.serverVersion)

        val init = AppAuthCore.parseAudiobookshelfStatus("""{"isInit":true,"serverVersion":null}""")!!
        assertTrue(init.isInit)
        assertNull(init.serverVersion)

        assertNull(AppAuthCore.parseAudiobookshelfStatus("""{"app":"other","isInit":false}"""))
        assertNull(AppAuthCore.parseAudiobookshelfStatus("""{"isInit":"false"}"""))
        assertNull(AppAuthCore.parseAudiobookshelfStatus("not json"))

        assertNull(AppAuthCore.sanitizeError("<!DOCTYPE html><html><body>502</body></html>"))
        assertNull(AppAuthCore.sanitizeError("  \n\t  "))
        assertEquals("line1 line2", AppAuthCore.sanitizeError("line1\n\tline2\u0007"))
        assertEquals(200, AppAuthCore.sanitizeError("a".repeat(250))!!.length)
    }

    @Test fun testableSeamsInspectLocalConfigDirWithoutNetwork() {
        val dir = tmp.newFolder("abs-config")
        val app = absApp()
        val unconfiguredApp = AppDef("other", "Other", "d", 8080, "1 MB", "true", "true", emptyList(), emptyList(), emptyMap(), null, null, null, null, null, emptyMap(), emptyList(), emptyList())
        assertTrue(AppAuth.isLoginConfigured(dir, unconfiguredApp) { false })
        assertNull(AppAuth.statusFor(dir, unconfiguredApp) { false })

        // Missing DB fails closed even with configured marker.
        File(dir, AppAuthCore.STATE_FILE).writeText("configured\n")
        assertFalse(AppAuth.isLoginConfigured(dir, app) { true })
        assertEquals(AppAuthCore.LoginSetupStatus(pending = true, localOnly = true), AppAuth.statusFor(dir, app) { true })

        // With "configured" marker and an existing DB file, statusFor returns null without needing SQLite fallback.
        val dbFile = File(dir, AppAuthCore.AUDIOBOOKSHELF_DB)
        dbFile.writeText("stub")
        assertTrue(AppAuth.isLoginConfigured(dir, app) { false })
        assertNull(AppAuth.statusFor(dir, app) { false })

        // Pending marker overrides even if file exists.
        File(dir, AppAuthCore.STATE_FILE).writeText("pending\n")
        assertFalse(AppAuth.isLoginConfigured(dir, app) { true })

        // Missing marker falls back to dbHasRootUser callback.
        File(dir, AppAuthCore.STATE_FILE).delete()
        assertFalse(AppAuth.isLoginConfigured(dir, app) { false })
        assertFalse(AppAuth.isLoginConfigured(dir, app) { null })
        assertTrue(AppAuth.isLoginConfigured(dir, app) { true })
    }

    @Test fun setupAudiobookshelfLoginUsesSetupTransportBeforePromoteAndLanTransportAfter() {
        val configDir = tmp.newFolder("abs-handoff")
        val setupOpen = AtomicBoolean(true)
        val lanOpen = AtomicBoolean(false)
        val isInit = AtomicBoolean(false)
        val initBodies = CopyOnWriteArrayList<String>()
        val setupCalls = CopyOnWriteArrayList<String>()
        val lanCalls = CopyOnWriteArrayList<String>()

        val setupServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        setupServer.createContext("/status") { ex ->
            setupCalls.add("GET /status")
            val body = """{"app":"audiobookshelf","serverVersion":"2.38.0","isInit":${isInit.get()}}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        setupServer.createContext("/init") { ex ->
            setupCalls.add("POST /init")
            val reqBody = ex.requestBody.bufferedReader().use { it.readText() }
            initBodies.add(reqBody)
            isInit.set(true)
            val body = "OK".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        setupServer.start()

        val lanServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        lanServer.createContext("/status") { ex ->
            lanCalls.add("GET /status")
            val body = """{"app":"audiobookshelf","serverVersion":"2.38.0","isInit":${isInit.get()}}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        lanServer.start()

        val setupDelegate = httpServerTransport(setupServer.address.port)
        val lanDelegate = httpServerTransport(lanServer.address.port)
        val setupTransport = AppAuth.HttpTransport { method, path, jsonBody ->
            if (!setupOpen.get()) throw IOException("Setup socket closed")
            setupDelegate.request(method, path, jsonBody)
        }
        val lanTransport = AppAuth.HttpTransport { method, path, jsonBody ->
            if (!lanOpen.get()) throw IOException("TCP port closed during setup")
            lanDelegate.request(method, path, jsonBody)
        }

        val promoter = Thread {
            val promote = File(configDir, AppAuthCore.PROMOTE_FILE)
            val deadline = System.currentTimeMillis() + 5000
            while (!promote.exists() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            if (promote.exists()) {
                assertTrue("LAN transport must not be called before promotion", lanCalls.isEmpty())
                setupOpen.set(false)
                File(configDir, AppAuthCore.STATE_FILE).writeText("configured\n")
                lanOpen.set(true)
            }
        }.apply { isDaemon = true; start() }

        try {
            val fallbackCalled = AtomicBoolean(false)
            val app = absApp(port = lanServer.address.port)
            val res = AppAuth.setupAudiobookshelfLogin(
                configDir = configDir,
                app = app,
                username = "  admin  ",
                password = "correct-horse",
                confirmPassword = "correct-horse",
                setupTransport = setupTransport,
                lanReadyTransport = lanTransport,
                promoteTimeoutMs = 3000,
                pollIntervalMs = 25,
                onRestartFallback = { fallbackCalled.set(true) },
            )
            assertEquals(200, res.status)
            assertTrue(res.body.getBoolean("ok"))
            assertTrue(res.body.getBoolean("configured"))
            assertTrue(res.body.getBoolean("exposedToLan"))
            assertTrue(res.body.getBoolean("ready"))
            assertFalse(fallbackCalled.get())
            assertEquals(listOf("GET /status", "POST /init"), setupCalls)
            assertTrue(lanCalls.isNotEmpty())
            assertEquals(1, initBodies.size)
            assertTrue(initBodies[0].contains("\"username\":\"admin\""))
            assertTrue(File(configDir, AppAuthCore.PROMOTE_FILE).exists())

            // Duplicate submission after socket cleanup and promotion returns 409 (already configured).
            val dup = AppAuth.setupAudiobookshelfLogin(
                configDir = configDir,
                app = app,
                username = "other",
                password = "correct-horse",
                confirmPassword = "correct-horse",
                setupTransport = setupTransport,
                lanReadyTransport = lanTransport,
            )
            assertEquals(409, dup.status)
        } finally {
            promoter.join(500)
            setupServer.stop(0)
            lanServer.stop(0)
        }
    }

    @Test fun setupAudiobookshelfLoginRejectsInitializedRaceAndErrors() {
        val configDir = tmp.newFolder("abs-errors")
        val app = absApp(port = 13378)
        val closedTransport = AppAuth.HttpTransport { _, _, _ -> throw IOException("unreachable") }

        // Unsupported app -> 400
        val plainApp = AppDef("plain", "Plain", "d", 8001, "1 MB", "true", "true", emptyList(), emptyList(), emptyMap(), null, null, null, null, null, emptyMap(), emptyList(), emptyList())
        val unsupported = AppAuth.setupAudiobookshelfLogin(configDir, plainApp, "admin", "password123", "password123", closedTransport, closedTransport)
        assertEquals(400, unsupported.status)
        assertEquals(AppAuthCore.ERR_UNSUPPORTED, unsupported.errorKey)

        // Invalid credentials -> 400
        val invalid = AppAuth.setupAudiobookshelfLogin(configDir, app, "", "password123", "password123", closedTransport, closedTransport)
        assertEquals(400, invalid.status)
        assertEquals(AppAuthCore.ERR_VALIDATION, invalid.errorKey)

        // Unreachable setup socket and unconfigured LAN -> 503
        val unreachable = AppAuth.setupAudiobookshelfLogin(configDir, app, "admin", "password123", "password123", closedTransport, closedTransport)
        assertEquals(503, unreachable.status)
        assertEquals(AppAuthCore.ERR_UNREACHABLE, unreachable.errorKey)

        // State=configured + DB file present returns 409 even if LAN probe is momentarily unreachable
        File(configDir, AppAuthCore.STATE_FILE).writeText("configured\n")
        File(configDir, AppAuthCore.AUDIOBOOKSHELF_DB).writeText("stub")
        val staleConfigured = AppAuth.setupAudiobookshelfLogin(configDir, app, "admin", "password123", "password123", closedTransport, closedTransport)
        assertEquals(409, staleConfigured.status)
        assertEquals(AppAuthCore.ERR_ALREADY_CONFIGURED, staleConfigured.errorKey)
        File(configDir, AppAuthCore.STATE_FILE).delete()
        File(configDir, AppAuthCore.AUDIOBOOKSHELF_DB).delete()

        // Already initialized -> 409 without POST /init
        val initCalls = AtomicInteger(0)
        val statusInit = AtomicBoolean(true)
        val failInitWith500 = AtomicBoolean(false)
        val setupServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        setupServer.createContext("/status") { ex ->
            val body = """{"app":"audiobookshelf","isInit":${statusInit.get()}}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        setupServer.createContext("/init") { ex ->
            initCalls.incrementAndGet()
            if (failInitWith500.get()) {
                statusInit.set(true)
                val body = "Already initialized".toByteArray()
                ex.sendResponseHeaders(500, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } else {
                val body = "OK".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        setupServer.start()
        try {
            val setupTransport = httpServerTransport(setupServer.address.port)

            // 1. Already initialized -> 409, no POST /init
            val already = AppAuth.setupAudiobookshelfLogin(configDir, app, "admin", "password123", "password123", setupTransport, closedTransport)
            assertEquals(409, already.status)
            assertEquals(0, initCalls.get())

            // 2. Concurrent /init race (500 from /init then /status reports isInit=true) -> 409
            statusInit.set(false)
            failInitWith500.set(true)
            val raced = AppAuth.setupAudiobookshelfLogin(configDir, app, "admin", "password123", "password123", setupTransport, closedTransport)
            assertEquals(409, raced.status)
            assertEquals(1, initCalls.get())

            // 3. Successful /init where bootstrap does not flip state in time triggers fallback -> 200, configured=false, ready=false
            statusInit.set(false)
            failInitWith500.set(false)
            val fallbackCalled = AtomicBoolean(false)
            val timeoutRes = AppAuth.setupAudiobookshelfLogin(
                configDir = configDir,
                app = app,
                username = "admin",
                password = "password123",
                confirmPassword = "password123",
                setupTransport = setupTransport,
                lanReadyTransport = closedTransport,
                promoteTimeoutMs = 40,
                pollIntervalMs = 15,
                onRestartFallback = { fallbackCalled.set(true) },
            )
            assertEquals(200, timeoutRes.status)
            assertTrue(timeoutRes.body.getBoolean("ok"))
            assertTrue(fallbackCalled.get())
            assertFalse(timeoutRes.body.getBoolean("configured"))
            assertFalse(timeoutRes.body.getBoolean("exposedToLan"))
            assertFalse(timeoutRes.body.getBoolean("ready"))
        } finally {
            setupServer.stop(0)
        }
    }
}
