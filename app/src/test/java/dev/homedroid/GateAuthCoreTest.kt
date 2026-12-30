package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

class GateAuthCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun dashboardOnlyGateNeverAcceptsAnAppCredential() {
        assertTrue(GateAuthCore.DASHBOARD in GateAuthCore.KINDS)
        val auth = GateAuth(GateAuthCore.DASHBOARD, { null }, 15800)
        assertNull(auth.check(login("anything"), "client"))
        assertNull(auth.check(emptyMap(), "client"))
        assertEquals(GateCore.Action.REDIRECT_TO_LOGIN,
            GateCore.decide("GET", "/", "text/html", hasSession = false))
        assertEquals(GateCore.Action.PROXY,
            GateCore.decide("GET", "/", "text/html", hasSession = true))
    }

    @Test fun theSyncthingKeyIsTheOneInItsGuiSettings() {
        fun key(x: String) = GateAuthCore.syncthingApiKey(x)
        assertEquals("a&b", key("""<configuration><defaults><gui><apikey>no</apikey></gui></defaults><gui tls="false">
            <user>admin</user><apikey>a&amp;b</apikey></gui></configuration>"""))
        for (bad in listOf("", "not xml", "<configuration/>", "<configuration><gui/></configuration>",
            "<configuration><gui><apikey></apikey></gui></configuration>",
            "<configuration><gui><apikey>a</apikey></gui><gui><apikey>b</apikey></gui></configuration>",
            "<configuration><gui><apikey>a</apikey><apikey>b</apikey></gui></configuration>",
            "<other><gui><apikey>a</apikey></gui></other>",
            "<!DOCTYPE x [<!ENTITY e \"a\">]><configuration><gui><apikey>&e;</apikey></gui></configuration>",
            "<configuration><gui><apikey>a</apikey></gui>")) assertNull(bad, key(bad))
    }

    @Test fun keysAndLoginsAreReadFromTheirHeaders() {
        assertEquals(listOf("k", "t"), GateAuthCore.presentedKeys(mapOf("x-api-key" to "k", "authorization" to "BEARER t")))
        for (h in listOf(emptyMap(), mapOf("x-api-key" to ""), mapOf("authorization" to "Bearer "), mapOf("authorization" to "Basic YTpi"),
            mapOf("cookie" to "x=1"))) assertTrue(h.toString(), GateAuthCore.presentedKeys(h).isEmpty())
        assertEquals("Basic YTpi", GateAuthCore.basic(mapOf("authorization" to "Basic YTpi")))
        for (bad in listOf("a b", "Basic", "Basic !!!", "Basic YWI=", "Bearer YTpi")) assertNull(bad, GateAuthCore.basic(mapOf("authorization" to bad)))
    }

    @Test fun eachClientGetsItsOwnLoopbackAddress() {
        val salt = ByteArray(16) { 7 }
        val a = GateAuthCore.sourceAddress(salt, "192.168.1.5")
        assertTrue(a.isLoopbackAddress)
        assertNotEquals("never 127.0.x.x", 0.toByte(), a.address[1])
        assertEquals(a, GateAuthCore.sourceAddress(salt, "192.168.1.5"))
        assertNotEquals(a, GateAuthCore.sourceAddress(salt, "192.168.1.6"))
    }

    private fun login(password: String) = mapOf("authorization" to "Basic " + Base64.getEncoder().encodeToString("admin:$password".toByteArray()))

    /** Stands in for AdGuard Home's /control/status: [users] false is no user, or its setup wizard. */
    private class FakeAdGuard(var users: Boolean = true) : AutoCloseable {
        val server = ServerSocket(0, 50, InetAddress.getByName(GateAuthCore.APP_HOST))
        /** Who asked with a login, by source address. */
        val logins = CopyOnWriteArrayList<InetAddress>()
        init {
            Thread {
                while (!server.isClosed) {
                    val s = try { server.accept() } catch (_: Exception) { break }
                    s.use {
                        val head = GateCore.readHead(s.getInputStream()) ?: return@use
                        val auth = Regex("Authorization: Basic (\\S+)").find(head)?.groupValues?.get(1)
                        if (auth != null) logins += s.inetAddress
                        val ok = !users || auth != null && String(Base64.getDecoder().decode(auth)) == "admin:right"
                        s.getOutputStream().write("HTTP/1.1 ${if (ok) "200 OK" else "401 Unauthorized"}\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    }
                }
            }.apply { isDaemon = true }.start()
        }
        override fun close() = server.close()
    }

    private fun adguard(app: FakeAdGuard) = GateAuth(GateAuthCore.ADGUARD, { tmp.root.resolve("AdGuardHome.yaml") }, app.server.localPort)

    @Test fun anAdGuardLoginPassesOnlyWhenAdGuardChecksIt() {
        FakeAdGuard().use { app ->
            val auth = adguard(app)
            assertTrue(auth.check(login("right"), "a")!!.accepted)
            assertFalse(auth.check(login("wrong"), "a")!!.accepted)
            assertNull("no login presented", auth.check(mapOf("x-api-key" to "k"), "a"))
        }
    }

    @Test fun anAdGuardSettingsSaveDoesNotEndTheRequestThatMadeIt() {
        FakeAdGuard().use { app ->
            val config = tmp.newFile("AdGuardHome.yaml").apply { writeText("a") }
            val auth = adguard(app)
            val accepted = auth.check(login("right"), "a")!!
            config.writeText("changed by that request")
            assertEquals(accepted.stamp, auth.stamp())
        }
    }

    @Test fun anAdGuardWithNoPasswordOrInSetupAcceptsNoLogin() {
        FakeAdGuard(users = false).use { app ->
            assertFalse(adguard(app).check(login("right"), "a")!!.accepted)
            assertTrue("the login was never even tried", app.logins.isEmpty())
        }
    }

    @Test fun anAdGuardThatIsDownAcceptsNothing() {
        val app = FakeAdGuard()
        val auth = adguard(app)
        app.close()
        assertFalse(auth.check(login("right"), "a")!!.accepted)
    }

    @Test fun oneClientsWrongPasswordsStopThereAndAdGuardSeesEachClientApart() {
        FakeAdGuard().use { app ->
            val auth = adguard(app)
            repeat(AuthSecurity.PEER_LIMIT + 3) { auth.check(login("wrong$it"), "a") }
            assertEquals("a locked-out client's guesses don't reach AdGuard", AuthSecurity.PEER_LIMIT, app.logins.size)
            assertTrue(auth.check(login("right"), "a")!!.retrySeconds > 0)
            assertTrue(auth.check(login("right"), "b")!!.accepted)
            assertEquals(2, app.logins.toSet().size)
            assertFalse(InetAddress.getByName("127.0.0.1") in app.logins)
        }
    }

    @Test fun aClientAlreadyVerifiedKeepsWorkingWhenOthersUseUpTheBudget() {
        FakeAdGuard().use { app ->
            val auth = adguard(app)
            assertTrue(auth.check(login("right"), "good")!!.accepted)
            for (i in 0 until AuthSecurity.ACCOUNT_LIMIT) auth.check(login("wrong"), "bad${i / 4}")
            assertFalse(auth.check(login("right"), "new")!!.accepted)
            assertTrue(auth.check(login("right"), "good")!!.accepted)
        }
    }
}
