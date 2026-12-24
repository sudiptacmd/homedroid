package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GateCoreTest {
    private val mailOpen = listOf("/.well-known/", "/jmap", "/autodiscover/", "/mail/config-v1.1.xml")
    private val html = "text/html,application/xhtml+xml"

    @Test fun decisions() {
        fun d(method: String, path: String, session: Boolean, accept: String? = html, open: List<String> = emptyList()) =
            GateCore.decide(method, path, accept, session, open)
        assertEquals(GateCore.Action.PROXY, d("GET", "/", session = true))
        assertEquals(GateCore.Action.PROXY, d("DELETE", "/rest/x", session = true))
        assertEquals("a browser is sent to log in", GateCore.Action.REDIRECT_TO_LOGIN, d("GET", "/", session = false))
        assertEquals("the app's own requests get 401", GateCore.Action.UNAUTHORIZED, d("GET", "/rest/events", session = false, accept = "application/json"))
        assertEquals(GateCore.Action.UNAUTHORIZED, d("POST", "/", session = false))
        assertEquals(GateCore.Action.LOGIN_PAGE, d("GET", GateCore.LOGIN, session = false))
        assertEquals(GateCore.Action.LOGIN_POST, d("POST", GateCore.LOGIN, session = false))
        assertEquals("the gate's own paths never reach the app", GateCore.Action.UNAUTHORIZED, d("GET", "/__homedroid/other", session = true))
    }

    @Test fun openPathsPassWithoutASessionAndNothingElseDoes() {
        fun open(p: String) = GateCore.decide("GET", p, "application/json", false, mailOpen) == GateCore.Action.PROXY
        for (p in listOf("/.well-known/jmap", "/.well-known/autoconfig/mail/config-v1.1.xml", "/jmap", "/jmap/session",
            "/autodiscover/autodiscover.xml", "/mail/config-v1.1.xml")) assertTrue(p, open(p))
        for (p in listOf("/", "/admin", "/api/principal", "/jmapx", "/jmap-admin", "/.well-knownx",
            // Ways back out of an open prefix to the admin API.
            "/mail/config-v1.1.xml/../../api", "/jmap/../api/principal", "/jmap/./../api", "/.well-known/..", "/jmap\\..\\api",
            "/jmap/%2e%2e/api", "/jmap/%2E%2E%2Fapi")) assertFalse(p, open(p))
        assertEquals("with a session it goes to the app as is", GateCore.Action.PROXY, GateCore.decide("GET", "/jmap/../api", null, true, mailOpen))
    }

    @Test fun anAppWithItsOwnLoginPassesEverythingButItsSetup() {
        val closed = listOf("/api/onboarding", "/onboarding.html")
        fun d(method: String, path: String, accept: String? = html, appAuth: Boolean = true) =
            GateCore.decide(method, path, accept, false, emptyList(), appAuth, false, closed)
        val pass = GateCore.Action.PROXY
        for (p in listOf("/", "/lovelace/0", "/local/floorplan.png", "/hacsfiles/card.js", "/api/camera_proxy/camera.door"))
            assertEquals(p, pass, d("GET", p, accept = "*/*"))
        assertEquals(pass, d("POST", "/api/services/light/turn_on", accept = "application/json"))
        // The app's account setup is open to anyone until it is done: never without a session.
        for (p in listOf("/api/onboarding", "/api/onboarding/users", "/api/onboarding/core_config"))
            assertEquals(p, GateCore.Action.UNAUTHORIZED, d("POST", p, accept = "application/json"))
        assertEquals("a browser is sent to log in", GateCore.Action.REDIRECT_TO_LOGIN, d("GET", "/onboarding.html"))
        assertEquals("only the prefix itself is closed", pass, d("GET", "/api/onboardingx", accept = "application/json"))
        // No ways round: the gate's own paths, and paths the app would read differently.
        assertEquals(GateCore.Action.UNAUTHORIZED, d("GET", "/__homedroid/x"))
        for (p in listOf("/x/../api/onboarding/users", "/api/./onboarding", "/a/%2e%2e/api/onboarding", "/a\\..\\api",
            "//api/onboarding/users", "/api//onboarding/users", "/api/onboarding#x"))
            assertFalse(p, d("POST", p, accept = "application/json") == pass)
        // Other apps keep the full gate.
        assertEquals(GateCore.Action.REDIRECT_TO_LOGIN, d("GET", "/", appAuth = false))
        assertEquals(GateCore.Action.UNAUTHORIZED, d("GET", "/rest/system", accept = "application/json", appAuth = false))
    }

    @Test fun anAppsOwnCredentialsAreForTheAppToCheck() {
        val names = listOf("x-api-key", "authorization")
        assertTrue(GateCore.hasCredentials(mapOf("x-api-key" to "k"), names))
        assertTrue(GateCore.hasCredentials(mapOf("authorization" to "Basic YTpi"), names))
        for (h in listOf(emptyMap(), mapOf("x-api-key" to " "), mapOf("authorization" to "Bearer "), mapOf("authorization" to "Basic"),
            mapOf("cookie" to "x=1"))) assertFalse(h.toString(), GateCore.hasCredentials(h, names))
        assertFalse(GateCore.hasCredentials(mapOf("authorization" to "Basic YTpi"), emptyList()))
        assertEquals(GateCore.Action.PROXY, GateCore.decide("POST", "/rest/db/scan", null, false, emptyList(), credentials = true))
        assertEquals("never the gate's own paths", GateCore.Action.UNAUTHORIZED,
            GateCore.decide("GET", "/__homedroid/x", null, false, emptyList(), credentials = true))
    }

    @Test fun afterLoginOnlyPathsOnThisGate() {
        assertEquals("/rest/system?x=1", GateCore.safeNext("/rest/system?x=1"))
        for (bad in listOf(null, "", "https://evil.example/", "//evil.example/", "/\\evil.example", "/__homedroid/login", "javascript:alert(1)", "/a\r\nb"))
            assertEquals(bad.toString(), "/", GateCore.safeNext(bad))
        assertEquals("/__homedroid/login?next=%2Fa%3Fb%3D1", GateCore.loginUrl("/a?b=1"))
    }

    @Test fun theDashboardCookieStaysWithHomedroid() {
        assertEquals("CSRF-Token-ABC=1; theme=dark", GateCore.stripCookie("homedroid_session=abc; CSRF-Token-ABC=1; theme=dark", "homedroid_session"))
        assertNull(GateCore.stripCookie("homedroid_session=abc", "homedroid_session"))
        assertNull(GateCore.stripCookie(null, "homedroid_session"))
        val head = GateCore.requestHead("POST", "/rest/config?a=%20b", mapOf(
            "host" to "phone:8384", "cookie" to "homedroid_session=abc; agh_session=x", "connection" to "keep-alive",
            "content-length" to "2", "x-csrf-token-abc" to "t", "transfer-encoding" to "chunked"), "127.0.0.1:18384", "homedroid_session", "192.168.1.50")
        assertTrue(head, head.startsWith("POST /rest/config?a=%20b HTTP/1.1\r\nHost: 127.0.0.1:18384\r\n"))
        assertTrue(head.contains("cookie: agh_session=x\r\n"))
        assertFalse(head.contains("homedroid_session"))
        assertTrue(head.contains("x-csrf-token-abc: t\r\n"))
        assertTrue(head.contains("content-length: 2\r\n"))
        assertTrue("one request per connection", head.contains("connection: close\r\n"))
        assertFalse(head.contains("keep-alive"))
        assertFalse(head.contains("transfer-encoding"))
        assertTrue(head.endsWith("\r\n\r\n"))
        val ws = GateCore.requestHead("GET", "/ws", mapOf("upgrade" to "websocket", "connection" to "keep-alive, Upgrade", "sec-websocket-key" to "k"), "h", "c", "127.0.0.1", upgrade = true)
        assertTrue(ws.contains("connection: Upgrade\r\nupgrade: websocket\r\n"))
        assertTrue(ws.contains("sec-websocket-key: k\r\n"))
    }

    @Test fun theGateAddsWhoConnectedToXForwardedFor() {
        fun xff(headers: Map<String, String>, remote: String) = GateCore.requestHead("GET", "/", headers, "h", "c", remote)
            .lines().filter { it.startsWith("x-forwarded-for:") }
        assertEquals("a visitor on the network", listOf("x-forwarded-for: 192.168.1.50"), xff(emptyMap(), "192.168.1.50"))
        assertEquals("behind a NAS's reverse proxy: the visitor, then the NAS",
            listOf("x-forwarded-for: 203.0.113.7, 192.168.1.20"), xff(mapOf("x-forwarded-for" to "203.0.113.7"), "192.168.1.20"))
        assertEquals("a visitor's own claim is kept to the left of its real address",
            listOf("x-forwarded-for: 10.0.0.1, 192.168.1.50"), xff(mapOf("x-forwarded-for" to " 10.0.0.1 "), "192.168.1.50"))
        assertEquals("an IPv6 zone is left out", listOf("x-forwarded-for: fe80::1"), xff(emptyMap(), "fe80::1%wlan0"))
        val kept = GateCore.requestHead("GET", "/", mapOf("cookie" to "${LoopbackTrustCore.PANEL_COOKIE}=s; a=1"), "h", "c", "::1", version = "HTTP/1.0")
        assertTrue("the panel cookie stays with Homedroid", kept.contains("cookie: a=1\r\n") && !kept.contains(LoopbackTrustCore.PANEL_COOKIE))
        assertTrue(kept.startsWith("GET / HTTP/1.0\r\n"))
        assertEquals("never two headers", listOf("x-forwarded-for: 192.168.1.50"), xff(mapOf("x-forwarded-for" to ""), "192.168.1.50"))
    }

    @Test fun loginPageEscapesAndHasNoScripts() {
        val page = GateCore.loginPage("Sync<b>", "/x\"><script>", "bad <i>")
        assertFalse(page.contains("<script"))
        assertFalse(page.contains("<b>") || page.contains("<i>"))
        assertTrue(page.contains("action=\"/__homedroid/login\""))
        assertEquals(mapOf("password" to "a b&c", "next" to "/x?y=1"), GateCore.parseForm("password=a+b%26c&next=%2Fx%3Fy%3D1"))
    }

    @Test fun catalogGatesMatchHowTheAppsAreStarted() {
        val file = listOf(File("src/main/assets/apps.json"), File("app/src/main/assets/apps.json")).first(File::isFile)
        val apps = Apps.parse(file.readText())
        val gated = apps.filter { it.gate != null }.associateBy { it.id }
        assertEquals(setOf("syncthing", "adguard", "homeassistant"), gated.keys)
        val internal = gated.values.map { it.gate!!.internalPort }
        assertEquals("internal ports are unique and not another app's", internal.size, internal.toSet().size)
        assertTrue(internal.none { p -> apps.any { it.port == p } })
        val st = gated.getValue("syncthing")
        assertTrue(st.run.joinToString(" ").contains("--gui-address=127.0.0.1:${st.gate!!.internalPort}"))
        assertTrue(st.install.contains("<address>127.0.0.1:${st.gate!!.internalPort}</address>"))
        val ag = gated.getValue("adguard")
        assertTrue(ag.install.contains("address: 127.0.0.1:${ag.gate!!.internalPort}"))
        assertTrue("older installs move on start", ag.run.joinToString(" ").contains("address: 127.0.0.1:${ag.gate!!.internalPort}#"))
        // Home Assistant 2026.12+ reads its http: YAML once, then its .storage/http: older installs move on start.
        val ha = gated.getValue("homeassistant")
        val haRun = ha.run.joinToString(" ")
        assertTrue(haRun.contains("\"server_host\": [\"127.0.0.1\"], \"server_port\": ${ha.gate!!.internalPort}"))
        assertTrue(haRun.contains("server_host: 127.0.0.1\\n  server_port: ${ha.gate!!.internalPort}"))
        // The gate adds X-Forwarded-For, which Home Assistant answers with 400 unless it trusts the gate.
        assertTrue(haRun.contains("use_x_forwarded_for: true\\n  trusted_proxies:\\n    - 127.0.0.1"))
        assertTrue("its stored settings too, keeping the user's own proxies", haRun.contains("c[\"trusted_proxies\"] = proxies + [\"127.0.0.1\"]"))
        assertFalse("the companion app's paths, not setup", ha.gate!!.open.any { it == "/" || it == "/api/" || "onboarding" in it })
        // Home Assistant checks every request itself, except its first-account setup.
        assertTrue(ha.gate!!.appAuth)
        assertEquals(listOf("/api/onboarding", "/onboarding.html", "/onboarding"), ha.gate!!.closed)
        assertTrue("only Syncthing needs the loopback Host", gated.values.filter { it.gate!!.rewriteHost }.map { it.id } == listOf("syncthing"))
        assertEquals("only Home Assistant", setOf("homeassistant"), gated.values.filter { it.gate!!.appAuth }.map { it.id }.toSet())
        // Start commands mention the old address (to move from it, or back to it with AdGuard's encryption on):
        // tests/app-gate.test.cjs runs them.
        for (a in gated.values) assertFalse("${a.id} doesn't listen on every address", Regex("0\\.0\\.0\\.0:${a.port}\\b").containsMatchIn(a.install))
    }

    @Test fun theLoginPageFollowsTheBrowserLanguage() {
        assertEquals("ru", GateCore.copy("ru-RU,ru;q=0.9,en;q=0.8").lang)
        assertEquals("pt-BR", GateCore.copy("pt-PT").lang)
        assertEquals("first language the page has", "en", GateCore.copy("de-DE,en;q=0.5,ru;q=0.4").lang)
        assertEquals("en", GateCore.copy(null).lang)
        val ar = GateCore.copy("ar")
        val page = GateCore.loginPage("Syncthing", "/", "Too many password attempts. Try again in 42 seconds.", ar)
        assertTrue(page.contains("lang=\"ar\" dir=\"rtl\""))
        assertTrue("the wait is kept", page.contains(ar.locked.replace("%1", "42")))
        assertEquals("Неверный пароль", GateCore.error(GateCore.copy("ru"), "Incorrect password"))
        assertEquals("an unknown message stays as it is", "Odd", GateCore.error(GateCore.copy("ru"), "Odd"))
    }
}
