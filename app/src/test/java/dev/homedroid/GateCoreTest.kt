package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GateCoreTest {
    private val html = "text/html,application/xhtml+xml"

    @Test fun decisions() {
        fun d(method: String, path: String, session: Boolean, accept: String? = html) =
            GateCore.decide(method, path, accept, session)
        assertEquals(GateCore.Action.PROXY, d("GET", "/", session = true))
        assertEquals(GateCore.Action.PROXY, d("DELETE", "/rest/x", session = true))
        assertEquals("a browser is sent to log in", GateCore.Action.REDIRECT_TO_LOGIN, d("GET", "/", session = false))
        assertEquals("the app's own requests get 401", GateCore.Action.UNAUTHORIZED, d("GET", "/rest/events", session = false, accept = "application/json"))
        assertEquals(GateCore.Action.UNAUTHORIZED, d("POST", "/", session = false))
        assertEquals(GateCore.Action.LOGIN_PAGE, d("GET", GateCore.LOGIN, session = false))
        assertEquals(GateCore.Action.LOGIN_POST, d("POST", GateCore.LOGIN, session = false))
        assertEquals("the gate's own paths never reach the app", GateCore.Action.UNAUTHORIZED, d("GET", "/__homedroid/other", session = true))
    }

    @Test fun aVerifiedCredentialPassesAndNeverToTheGatesOwnPaths() {
        assertEquals(GateCore.Action.PROXY, GateCore.decide("POST", "/rest/db/scan", null, false, credentials = true))
        assertEquals(GateCore.Action.UNAUTHORIZED, GateCore.decide("GET", "/__homedroid/x", null, false, credentials = true))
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

    @Test fun onlyTheGateSaysWhoConnected() {
        val spoofed = listOf("x-forwarded-for", "x-real-ip", "forwarded", "cf-connecting-ip", "true-client-ip", "x-client-ip",
            "x-forwarded-host", "x-forwarded-proto").associateWith { "127.0.0.1" }
        val head = GateCore.requestHead("GET", "/", spoofed, "h", "c", "192.168.1.50")
        assertEquals(listOf("x-forwarded-for: 192.168.1.50"),
            head.lines().filter { line -> spoofed.keys.any { line.startsWith("$it:") } })
        assertTrue("an IPv6 zone is left out", GateCore.requestHead("GET", "/", emptyMap(), "h", "c", "fe80::1%wlan0").contains("x-forwarded-for: fe80::1\r\n"))
        val kept = GateCore.requestHead("GET", "/", mapOf("cookie" to "${LoopbackTrustCore.PANEL_COOKIE}=s; a=1"), "h", "c", "::1", version = "HTTP/1.0")
        assertTrue("the panel cookie stays with Homedroid", kept.contains("cookie: a=1\r\n") && !kept.contains(LoopbackTrustCore.PANEL_COOKIE))
        assertTrue(kept.startsWith("GET / HTTP/1.0\r\n"))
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
        assertEquals(setOf("syncthing", "adguard", "jdownloader2"), gated.keys)
        val internal = gated.values.map { it.gate!!.internalPort }
        assertEquals("internal ports are unique and not another app's", internal.size, internal.toSet().size)
        assertTrue(internal.none { p -> apps.any { it.port == p } })

        val st = gated.getValue("syncthing")
        assertTrue(st.run.joinToString(" ").contains("--gui-address=127.0.0.2:${st.gate!!.internalPort}"))
        assertTrue(st.install.contains("<address>127.0.0.2:${st.gate!!.internalPort}</address>"))

        val ag = gated.getValue("adguard")
        assertTrue(ag.install.contains("address: 127.0.0.2:${ag.gate!!.internalPort}"))
        assertTrue("older installs move on start", ag.run.joinToString(" ").contains("address: 127.0.0.2:${ag.gate!!.internalPort}#"))

        // JDownloader has no Homedroid login. The internal listener remains loopback-only;
        // Dashboard's gate policy intentionally proxies its public port without authentication.
        val jd = gated.getValue("jdownloader2")
        assertEquals(15800, jd.gate!!.internalPort)
        assertEquals(GateAuthCore.DASHBOARD, jd.gate!!.auth)
        assertNull(jd.gate!!.authFile)
        val jdServer = jd.services.single { it.name == "server" }
        assertEquals("15800", jdServer.env["WEB_LISTENING_PORT"])
        assertEquals("1", jdServer.env["WEB_LOCALHOST_ONLY"])
        val jdProxy = jd.services.single { it.name == "web-proxy" }
        assertTrue("web-proxy command must be configured", jdProxy.run != null)
        val jdProxyCommand = jdProxy.run!!.joinToString(" ")
        assertTrue(jdProxyCommand.contains("TCP4-LISTEN:15800,bind=127.0.0.2"))
        assertTrue(jdProxyCommand.contains("TCP4:127.0.0.1:15800"))

        assertEquals(
            mapOf(
                "syncthing" to GateAuthCore.SYNCTHING,
                "adguard" to GateAuthCore.ADGUARD,
                "jdownloader2" to GateAuthCore.DASHBOARD,
            ),
            gated.mapValues { it.value.gate!!.auth },
        )
        assertEquals("only Syncthing needs the loopback Host", listOf("syncthing"), gated.values.filter { it.gate!!.rewriteHost }.map { it.id })
        // Start commands mention the old address (to move from it, or back to it with AdGuard's encryption on):
        // tests/app-gate.test.cjs runs them.
        for (a in gated.values) assertFalse("${a.id} doesn't listen on every address", Regex("0\\.0\\.0\\.0:${a.port}\\b").containsMatchIn(a.install))
    }

    @Test fun germanSpanishAndChineseBrowsersGetTheirLanguage() {
        assertEquals("de", GateCore.copy("de-AT,en;q=0.5").lang)
        assertEquals("es", GateCore.copy("es-419").lang)
        for (tag in listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant", "zh-Hant-CN", "zh_TW")) assertEquals(tag, "zh-TW", GateCore.copy(tag).lang)
        for (tag in listOf("zh", "zh-CN", "zh-SG", "zh-Hans", "zh-Hans-TW", "zh_CN")) assertEquals(tag, "zh-CN", GateCore.copy(tag).lang)
        assertEquals("a language that only starts like one of ours is not it", "en", GateCore.copy("arn").lang)
    }

    @Test fun theLoginPageIsCompleteInEveryLanguage() {
        assertEquals(listOf("en", "pt-BR", "ar", "ru", "de", "es", "zh-TW", "zh-CN"), GateCore.COPY.map { it.lang })
        val english = GateCore.COPY[0]
        for (c in GateCore.COPY) {
            val words = listOf(c.lead, c.password, c.logIn, c.wrong, c.locked)
            assertTrue(c.lang, words.all { it.isNotBlank() })
            assertTrue(c.lang, c.locked.contains("%1"))
            if (c !== english) listOf(english.lead, english.password, english.logIn, english.wrong, english.locked)
                .zip(words).forEach { (en, own) -> assertTrue("${c.lang} still says $en", en != own) }
            val page = GateCore.loginPage("Syncthing", "/", "Try again in 30 seconds", c)
            assertTrue(c.lang, page.contains("lang=\"${c.lang}\"") && page.contains(c.password) && page.contains(c.logIn))
            assertTrue(c.lang, page.contains(c.locked.replace("%1", "30")))
            assertEquals(c.lang, c.wrong, GateCore.error(c, "Incorrect password"))
        }
    }

    @Test fun theLoginPageFollowsTheBrowserLanguage() {
        assertEquals("ru", GateCore.copy("ru-RU,ru;q=0.9,en;q=0.8").lang)
        assertEquals("pt-BR", GateCore.copy("pt-PT").lang)
        assertEquals("first language the page has", "en", GateCore.copy("fr-FR,en;q=0.5,ru;q=0.4").lang)
        assertEquals("en", GateCore.copy(null).lang)
        val ar = GateCore.copy("ar")
        val page = GateCore.loginPage("Syncthing", "/", "Too many password attempts. Try again in 42 seconds.", ar)
        assertTrue(page.contains("lang=\"ar\" dir=\"rtl\""))
        assertTrue("the wait is kept", page.contains(ar.locked.replace("%1", "42")))
        assertEquals("Неверный пароль", GateCore.error(GateCore.copy("ru"), "Incorrect password"))
        assertEquals("an unknown message stays as it is", "Odd", GateCore.error(GateCore.copy("ru"), "Odd"))
    }
}
