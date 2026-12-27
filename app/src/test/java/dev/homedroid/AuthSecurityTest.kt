package dev.homedroid

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.Executors

class AuthSecurityTest {
    @Test fun lockoutIsSharedPersistentAndDoesNotExtendOnRetries() {
        var now = 1000L
        var saved = "{}"
        var auth = AuthSecurity(clock = { now }, persist = { saved = it })
        repeat(4) { assertEquals(0L, auth.password("peer") { false }.retrySeconds) }
        assertEquals(900L, auth.password("peer") { false }.retrySeconds)
        auth = AuthSecurity(saved, clock = { now })
        now += 1000
        assertEquals(899L, auth.password("peer") { fail("Blocked requests must not verify passwords"); true }.retrySeconds)
        now += AuthSecurity.COOLDOWN
        assertTrue(auth.password("peer") { true }.accepted)
    }

    @Test fun tunnelVisitorsAreBucketedSeparatelyUntilTheAccountCap() {
        val auth = AuthSecurity()
        repeat(5) { auth.password("cf:203.0.113.9") { false } }
        assertTrue(auth.password("cf:203.0.113.9") { true }.retrySeconds > 0)
        assertTrue("another visitor is not locked out", auth.password("cf:203.0.113.10") { true }.accepted)
        assertTrue("the panel is not locked out", auth.password("panel") { true }.accepted)
    }

    @Test fun rotatingAddressesCannotBypassAccountBudget() {
        val auth = AuthSecurity()
        repeat(49) { assertEquals(0L, auth.password("peer$it") { false }.retrySeconds) }
        assertEquals(900L, auth.password("peer49") { false }.retrySeconds)
        assertTrue(auth.password("new-peer") { true }.retrySeconds > 0)
    }

    @Test fun parallelFailuresStopAfterFiveVerifications() {
        val auth = AuthSecurity()
        val executor = Executors.newFixedThreadPool(12)
        var checked = 0
        try {
            val tasks = (1..24).map { executor.submit<AuthSecurity.Result> { auth.password("peer") { checked++; false } } }
            tasks.forEach { it.get() }
            assertEquals(5, checked)
        } finally { executor.shutdownNow() }
    }

    @Test fun validSessionSurvivesLockoutButExpiresAndCanBeRevoked() {
        var now = 1000L
        var saved = "{}"
        val auth = AuthSecurity(clock = { now }, persist = { saved = it })
        val token = auth.newSession()
        assertFalse(saved.contains(token))
        repeat(5) { auth.password("peer") { false } }
        assertTrue(auth.session(token))
        assertTrue(AuthSecurity(saved, clock = { now }).session(token))
        now += AuthSecurity.SESSION_MS
        assertFalse(auth.session(token))
        val other = auth.newSession()
        auth.revokeSessions()
        assertFalse(auth.session(other))
    }

    @Test fun logoutAndSessionCountAreBounded() {
        var now = 1000L
        val auth = AuthSecurity(clock = { now++ })
        val first = auth.newSession()
        repeat(20) { auth.newSession() }
        assertFalse(auth.session(first))
        val last = auth.newSession()
        auth.logout(last)
        assertFalse(auth.session(last))
        assertFalse(auth.session("bad-cookie"))
    }

    @Test fun viewerSessionsAreARoleOfTheirOwnAndNeverPassAsAdmin() {
        var now = 1000L
        var saved = "{}"
        var auth = AuthSecurity(clock = { now }, persist = { saved = it })
        val viewer = auth.newViewerSession()
        val admin = auth.newSession()
        assertTrue(auth.viewerSession(viewer))
        assertFalse("a viewer token is not an admin session", auth.session(viewer))
        assertTrue(auth.session(admin))
        assertFalse("an admin token is not a viewer session", auth.viewerSession(admin))
        assertFalse(auth.viewerSession(null))
        assertFalse(auth.viewerSession("not-a-token"))
        auth = AuthSecurity(saved, clock = { now })
        assertTrue("viewer sessions persist", auth.viewerSession(viewer))
        now += AuthSecurity.SESSION_MS + 1
        assertFalse("and expire", auth.viewerSession(viewer))
    }

    @Test fun revokingViewersKeepsAdminSessionsAndAdminRevokeKeepsViewers() {
        val auth = AuthSecurity()
        val viewer = auth.newViewerSession()
        val admin = auth.newSession()
        auth.revokeSessions()
        assertFalse(auth.session(admin))
        assertTrue("changing the admin password leaves viewers signed in", auth.viewerSession(viewer))
        val admin2 = auth.newSession()
        auth.revokeViewerSessions()
        assertFalse(auth.viewerSession(viewer))
        assertTrue(auth.session(admin2))
    }

    @Test fun logoutEndsEitherRoleAndViewersCannotEvictAdmins() {
        val auth = AuthSecurity()
        val admin = auth.newSession()
        val viewer = auth.newViewerSession()
        auth.logout(viewer)
        assertFalse(auth.viewerSession(viewer))
        assertTrue(auth.session(admin))
        repeat(40) { auth.newViewerSession() }
        assertTrue("viewer logins have their own cap", auth.session(admin))
        auth.logout(admin)
        assertFalse(auth.session(admin))
    }

    @Test fun viewerAndAdminPasswordsShareOneAttemptBudget() {
        val auth = AuthSecurity()
        repeat(5) { auth.password("peer") { false } }
        assertTrue("a correct viewer password is blocked too", auth.password("peer") { fail("must not verify"); true }.retrySeconds > 0)
    }

    @Test fun browserWritesNeedHeaderAndWebsocketsNeedOrigin() {
        val headers = mapOf("host" to "phone:8800", "origin" to "http://phone:8800", "x-homedroid-request" to "1")
        assertTrue(AuthSecurity.browserAllowed("POST", headers))
        assertFalse(AuthSecurity.browserAllowed("POST", headers - "x-homedroid-request"))
        assertFalse(AuthSecurity.browserAllowed("GET", headers + ("origin" to "http://phone:8080")))
        assertFalse(AuthSecurity.browserAllowed("GET", headers + ("origin" to "null")))
        assertFalse(AuthSecurity.browserAllowed("GET", headers + ("sec-fetch-site" to "cross-site")))
        assertFalse(AuthSecurity.browserAllowed("GET", headers - "origin", websocket = true))
        assertTrue(AuthSecurity.browserAllowed("GET", headers, websocket = true))
        assertTrue(AuthSecurity.browserAllowed("POST", mapOf("authorization" to "Bearer secret")))
        assertNull(AuthSecurity.bearer(mapOf("authorization" to "Basic secret")))
        assertFalse(AuthSecurity.secureCookie(headers))
        assertTrue(AuthSecurity.secureCookie(headers + ("origin" to "https://phone:8800")))
    }

    @Test fun ambiguousHttpFramingIsRejected() {
        val bad = listOf("Content-Length: -1", "Content-Length: nope", "Content-Length: 1\r\nContent-Length: 1",
            "Transfer-Encoding: chunked", "Content-Length: 1\r\nTransfer-Encoding: chunked", "Host: other", "Bad Header: value")
        bad.forEach { extra ->
            try {
                parse("GET / HTTP/1.1\r\nHost: phone\r\n$extra\r\n\r\n")
                fail("Accepted ambiguous headers: $extra")
            } catch (_: IOException) {}
        }
        assertEquals(2L, parse("POST /api/login HTTP/1.1\r\nHost: phone\r\nContent-Length: 2\r\n\r\n{}")!!.length)
        try { parse("GET / HTTP/1.1\r\nHost: phone\r\n" + (1..65).joinToString("\r\n") { "X-$it: a" } + "\r\n\r\n"); fail() }
        catch (_: IOException) {}
    }
    private fun parse(raw: String) = Http(0) { Response.ok() }.read(ByteArrayInputStream(raw.toByteArray()), "peer")

    @Test fun httpsAndPlainHttpSessionsUseTheirOwnCookieNames() {
        // A browser holding a Secure cookie refuses a plain-HTTP Set-Cookie with the same name,
        // so the two transports must never share one (cookies are per host, not per port).
        val https = AuthSecurity.sessionCookie("t1", secure = true)
        val http = AuthSecurity.sessionCookie("t2", secure = false)
        assertTrue(https, https.startsWith("__Host-hd_session=t1;") && https.endsWith("; Secure") && "Path=/;" in https && "Domain" !in https)
        assertTrue(http, http.startsWith("hd_session=t2;") && "Secure" !in http)
        assertNotEquals(https.substringBefore('='), http.substringBefore('='))
        assertFalse("the old name, possibly still Secure in browsers, is not reused", "homedroid_session" in https + http)
        assertTrue(AuthSecurity.sessionCookie("", secure = true, maxAgeSeconds = 0).contains("Max-Age=0;"))
        val jar = mapOf("__Host-hd_session" to "a", "hd_session" to "b", "homedroid_session" to "old")
        assertEquals(listOf("a", "b"), AuthSecurity.sessionTokens(jar::get))
        assertEquals(listOf("b"), AuthSecurity.sessionTokens(mapOf("hd_session" to "b")::get))
        assertEquals(setOf("__Host-hd_session", "hd_session", "homedroid_session"), AuthSecurity.SESSION_COOKIES.toSet())
    }
}
