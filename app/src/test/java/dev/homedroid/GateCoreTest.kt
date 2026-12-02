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
            "content-length" to "2", "x-csrf-token-abc" to "t", "transfer-encoding" to "chunked"), 18384, "homedroid_session")
        assertTrue(head, head.startsWith("POST /rest/config?a=%20b HTTP/1.1\r\nHost: 127.0.0.1:18384\r\n"))
        assertTrue(head.contains("cookie: agh_session=x\r\n"))
        assertFalse(head.contains("homedroid_session"))
        assertTrue(head.contains("x-csrf-token-abc: t\r\n"))
        assertTrue(head.contains("content-length: 2\r\n"))
        assertTrue("one request per connection", head.contains("connection: close\r\n"))
        assertFalse(head.contains("keep-alive"))
        assertFalse(head.contains("transfer-encoding"))
        assertTrue(head.endsWith("\r\n\r\n"))
        val ws = GateCore.requestHead("GET", "/ws", mapOf("upgrade" to "websocket", "connection" to "keep-alive, Upgrade", "sec-websocket-key" to "k"), 1, "c")
        assertTrue(ws.contains("connection: Upgrade\r\nupgrade: websocket\r\n"))
        assertTrue(ws.contains("sec-websocket-key: k\r\n"))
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
        assertEquals(setOf("syncthing", "adguard", "stalwart"), gated.keys)
        val internal = gated.values.map { it.gate!!.internalPort }
        assertEquals("internal ports are unique and not another app's", internal.size, internal.toSet().size)
        assertTrue(internal.none { p -> apps.any { it.port == p } })
        val st = gated.getValue("syncthing")
        assertTrue(st.run.joinToString(" ").contains("--gui-address=127.0.0.1:${st.gate!!.internalPort}"))
        assertTrue(st.install.contains("<address>127.0.0.1:${st.gate!!.internalPort}</address>"))
        val ag = gated.getValue("adguard")
        assertTrue(ag.install.contains("address: 127.0.0.1:${ag.gate!!.internalPort}"))
        assertTrue("older installs move on start", ag.run.joinToString(" ").contains("address: 127.0.0.1:${ag.gate!!.internalPort}#"))
        val sw = gated.getValue("stalwart")
        assertEquals(MailCore.Ports.HTTP, sw.port)
        assertEquals(MailCore.Ports.HTTP_INTERNAL, sw.gate!!.internalPort)
        for (a in gated.values) assertFalse("${a.id} doesn't listen on every address", Regex("0\\.0\\.0\\.0:${a.port}\\b").containsMatchIn(a.install + a.run))
    }
}
