package dev.homedroid

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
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

    @Test fun setupAudiobookshelfLoginCompletesHandoffAndTriggersPromote() {
        val configDir = tmp.newFolder("abs-handoff")
        val isInit = AtomicBoolean(false)
        val initBodies = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/status") { ex ->
            val body = """{"app":"audiobookshelf","serverVersion":"2.38.0","isInit":${isInit.get()}}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/init") { ex ->
            val reqBody = ex.requestBody.bufferedReader().use { it.readText() }
            initBodies.add(reqBody)
            isInit.set(true)
            val body = "OK".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        val promoter = Thread {
            val promote = File(configDir, AppAuthCore.PROMOTE_FILE)
            val deadline = System.currentTimeMillis() + 5000
            while (!promote.exists() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            if (promote.exists()) {
                File(configDir, AppAuthCore.STATE_FILE).writeText("configured\n")
            }
        }.apply { isDaemon = true; start() }

        try {
            val fallbackCalled = AtomicBoolean(false)
            val app = absApp(port = server.address.port)
            val res = AppAuth.setupAudiobookshelfLogin(
                configDir = configDir,
                app = app,
                username = "  admin  ",
                password = "correct-horse",
                confirmPassword = "correct-horse",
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
            assertEquals(1, initBodies.size)
            assertTrue(initBodies[0].contains("\"username\":\"admin\""))
            assertTrue(File(configDir, AppAuthCore.PROMOTE_FILE).exists())
        } finally {
            promoter.join(500)
            server.stop(0)
        }
    }

    @Test fun setupAudiobookshelfLoginRejectsInitializedRaceAndErrors() {
        val configDir = tmp.newFolder("abs-errors")
        val app = absApp(port = 1) // unreachable port

        // Unsupported app -> 400
        val plainApp = AppDef("plain", "Plain", "d", 8001, "1 MB", "true", "true", emptyList(), emptyList(), emptyMap(), null, null, null, null, null, emptyMap(), emptyList(), emptyList())
        assertEquals(400, AppAuth.setupAudiobookshelfLogin(configDir, plainApp, "admin", "password123", "password123").status)

        // Invalid credentials -> 400
        assertEquals(400, AppAuth.setupAudiobookshelfLogin(configDir, app, "", "password123", "password123").status)

        // Unreachable loopback -> 503
        assertEquals(503, AppAuth.setupAudiobookshelfLogin(configDir, app, "admin", "password123", "password123").status)

        // Already initialized -> 409 without POST /init
        val initCalls = AtomicInteger(0)
        val statusInit = AtomicBoolean(true)
        val failInitWith500 = AtomicBoolean(false)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/status") { ex ->
            val body = """{"app":"audiobookshelf","isInit":${statusInit.get()}}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/init") { ex ->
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
        server.start()
        try {
            val liveApp = absApp(port = server.address.port)

            // 1. Already initialized -> 409, no POST /init
            val already = AppAuth.setupAudiobookshelfLogin(configDir, liveApp, "admin", "password123", "password123")
            assertEquals(409, already.status)
            assertEquals(0, initCalls.get())

            // 2. Concurrent /init race (500 from /init then /status reports isInit=true) -> 409
            statusInit.set(false)
            failInitWith500.set(true)
            val raced = AppAuth.setupAudiobookshelfLogin(configDir, liveApp, "admin", "password123", "password123")
            assertEquals(409, raced.status)
            assertEquals(1, initCalls.get())

            // 3. Successful /init where bootstrap does not flip state in time triggers fallback -> 200, configured=false, ready=false
            statusInit.set(false)
            failInitWith500.set(false)
            val fallbackCalled = AtomicBoolean(false)
            val timeoutRes = AppAuth.setupAudiobookshelfLogin(
                configDir = configDir,
                app = liveApp,
                username = "admin",
                password = "password123",
                confirmPassword = "password123",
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
            server.stop(0)
        }
    }
}
