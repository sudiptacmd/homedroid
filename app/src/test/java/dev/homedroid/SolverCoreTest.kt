package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SolverCoreTest {
    private fun job(body: String) = SolverCore.parse(body).also { assertNull(it.error, it.error) }.job!!

    @Test fun parsesAGetLikeProwlarrSendsIt() {
        val j = job("""{"cmd":"request.get","url":"https://example.org/search?q=a","maxTimeout":60000,"proxy":{"url":null,"username":null,"password":null}}""")
        assertEquals("GET", j.method)
        assertEquals("https://example.org/search?q=a", j.url)
        assertNull(j.postData)
        assertEquals(60_000L, j.timeoutMs)
    }

    @Test fun parsesAUrlEncodedPost() {
        val j = job("""{"cmd":"request.post","url":"https://example.org/login","postData":"a=1&b=2","headers":{"Content-Type":"application/x-www-form-urlencoded"}}""")
        assertEquals("POST", j.method)
        assertEquals("a=1&b=2", j.postData)
        assertEquals(SolverCore.DEFAULT_TIMEOUT_MS, j.timeoutMs)
    }

    @Test fun clampsTheTimeout() {
        assertEquals(SolverCore.MAX_TIMEOUT_MS, job("""{"cmd":"request.get","url":"https://example.org","maxTimeout":9999999}""").timeoutMs)
        assertEquals(SolverCore.MIN_TIMEOUT_MS, job("""{"cmd":"request.get","url":"https://example.org","maxTimeout":1}""").timeoutMs)
    }

    @Test fun rejectsMalformedAndUnsupportedRequests() {
        for (body in listOf("", "[]", "not json", "{}", """{"cmd":"sessions.create"}""", """{"cmd":"request.get"}""",
            """{"cmd":"request.post","url":"https://example.org"}""", """{"cmd":"request.get","url":"ftp://example.org/x"}""",
            """{"cmd":"request.get","url":"https://user:pw@example.org/"}""", """{"cmd":"request.post","url":"https://example.org","postData":"${"x".repeat(70_000)}"}""")) {
            assertNotNull(body.take(60), SolverCore.parse(body).error)
        }
    }

    @Test fun onlyPublicWebAddressesAreAllowed() {
        for (u in listOf("https://example.org/", "http://1.1.1.1/", "https://sub.domain.example.co.uk:8443/x?y=1", "http://[2606:4700::1111]/")) {
            assertNull(u, SolverCore.checkUrl(u))
        }
        for (u in listOf("http://localhost/", "http://127.0.0.1:8800/api", "http://192.168.1.14/", "http://10.0.0.5/", "http://172.16.0.1/", "http://172.31.255.1/",
            "http://169.254.169.254/latest/meta-data", "http://100.64.0.1/", "http://0.0.0.0/", "http://[::1]/", "http://[fd00::1]/", "http://[fe80::1]/",
            "http://[::ffff:192.168.1.1]/", "http://printer.local/", "http://app.localhost/", "file:///etc/passwd", "javascript:alert(1)", "")) {
            assertNotNull(u, SolverCore.checkUrl(u))
        }
        assertNull("172.32 is public", SolverCore.checkUrl("http://172.32.0.1/"))
    }

    @Test fun otherSpellingsOfLocalAddressesAreRefused() {
        for (u in listOf(
            "http://[::ffff:7f00:1]/", "http://[::ffff:c0a8:101]/", "http://[::ffff:127.0.0.1]/", "http://[0:0:0:0:0:0:0:1]/",
            "http://[0000:0000:0000:0000:0000:0000:0000:0001]/", "http://[::127.0.0.1]/", "http://[::]/", "http://[fe80::1]/",
            "http://[fd00::1]/", "http://[fec0::1]/", "http://[ff02::1]/", "http://[64:ff9b::7f00:1]/", "http://[2002:7f00:1::]/",
            "http://localhost./", "http://LOCALHOST/", "http://printer.localhost/", "http://127.1/", "http://2130706433/",
            "http://0x7f.0.0.1/", "http://0177.0.0.1/", "http://192.168.1.1./",
        )) assertNotNull(u, SolverCore.checkUrl(u))
        for (u in listOf("http://[2606:4700::1111]/", "https://[2001:4860:4860::8888]/", "http://1.1.1.1/", "https://example.com./"))
            assertNull(u, SolverCore.checkUrl(u))
    }

    @Test fun resolvedAddressesAreCheckedToo() {
        fun ip(s: String) = java.net.InetAddress.getByName(s)
        for (a in listOf("127.0.0.1", "10.1.2.3", "192.168.0.9", "169.254.1.1", "100.64.0.1", "::1", "fe80::1", "fd12::1", "0.0.0.0"))
            assertTrue(a, SolverCore.isPrivateAddress(ip(a)))
        for (a in listOf("1.1.1.1", "8.8.8.8", "172.32.0.1", "2606:4700::1111"))
            assertFalse(a, SolverCore.isPrivateAddress(ip(a)))
    }

    @Test fun tellsAChallengeFromASolvedPage() {
        assertEquals(SolverCore.Page.CHALLENGE, SolverCore.classify("Just a moment...", "Checking if the site connection is secure", false))
        assertEquals(SolverCore.Page.CHALLENGE, SolverCore.classify("example.org", "", true))
        assertEquals(SolverCore.Page.CHALLENGE, SolverCore.classify("example.org", "Verify you are human by completing the action below.", false))
        assertEquals(SolverCore.Page.BLOCKED, SolverCore.classify("Attention Required! | Cloudflare", "Sorry, you have been blocked", true))
        assertEquals(SolverCore.Page.CLEAR, SolverCore.classify("Search results - Example", "1 result found", false))
        assertEquals(SolverCore.Page.CLEAR, SolverCore.classify(null, null, false))
    }

    @Test fun cleansTheUserAgent() {
        val wv = "Mozilla/5.0 (Linux; Android 11; RMX1901 Build/RKQ1.200928.002; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/120.0.6099.43 Mobile Safari/537.36"
        val clean = SolverCore.cleanUserAgent(wv)
        assertFalse(clean.contains("wv"))
        assertFalse(clean.contains("Version/4.0"))
        assertTrue(clean.contains("Chrome/120.0.6099.43"))
        assertEquals("Mozilla/5.0 (X11; Linux x86_64)", SolverCore.cleanUserAgent("Mozilla/5.0 (X11; Linux x86_64)"))
    }

    @Test fun readsCookies() {
        val c = SolverCore.parseCookies("cf_clearance=abc.def-1; __cf_bm=xyz=; theme=dark; ; novalue; =bad", "example.org")
        assertEquals(listOf("cf_clearance", "__cf_bm", "theme"), c.map { it.name })
        assertEquals("abc.def-1", c[0].value)
        assertEquals("xyz=", c[1].value)
        assertEquals("example.org", c[0].domain)
        assertTrue(SolverCore.parseCookies(null, "x").isEmpty())
        assertTrue(SolverCore.parseCookies("", "x").isEmpty())
    }

    @Test fun mergesCookiesByName() {
        val a = SolverCore.parseCookies("a=1; b=2", "h")
        val b = SolverCore.parseCookies("b=3; c=4", "h")
        assertEquals(listOf("a=1", "b=3", "c=4"), SolverCore.mergeCookies(a, b).map { "${it.name}=${it.value}" })
    }

    @Test fun answersTheWayProwlarrReadsIt() {
        val cookies = SolverCore.parseCookies("cf_clearance=tok", "example.org")
        val o = JSONObject(SolverCore.ok("https://example.org/", "<html>${"x".repeat(300_000)}</html>", cookies, "UA/1.0", 10, 20))
        assertEquals("ok", o.getString("status"))
        val s = o.getJSONObject("solution")
        assertEquals("UA/1.0", s.getString("userAgent"))
        assertEquals("cf_clearance", s.getJSONArray("cookies").getJSONObject(0).getString("name"))
        assertEquals("tok", s.getJSONArray("cookies").getJSONObject(0).getString("value"))
        assertEquals(SolverCore.MAX_HTML, s.getString("response").length)
        assertEquals(200, s.getInt("status"))
        assertEquals(10L, o.getLong("startTimestamp"))
    }

    @Test fun aPageWithoutACheckIsAGoodAnswerEvenWithNoCookies() {
        val o = JSONObject(SolverCore.ok("https://example.org/ping", "pong", emptyList(), "UA/1.0", 1, 2))
        assertEquals("ok", o.getString("status"))
        assertEquals(0, o.getJSONObject("solution").getJSONArray("cookies").length())
        assertEquals("UA/1.0", o.getJSONObject("solution").getString("userAgent"))
    }

    @Test fun answersErrorsAndHealth() {
        val e = JSONObject(SolverCore.error("Timeout", 1, 2))
        assertEquals("error", e.getString("status"))
        assertEquals("Timeout", e.getString("message"))
        assertFalse(e.has("solution"))
        assertEquals("ok", JSONObject(SolverCore.health()).getString("status"))
    }
}
