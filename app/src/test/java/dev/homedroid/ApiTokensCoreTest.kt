package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiTokensCoreTest {
    private val now = 1_800_000_000_000L
    private val day = 24 * 3600_000L

    private fun make(tokens: List<ApiTokensCore.Token> = emptyList(), scope: String = "admin", days: Int = 0, name: String = "backup") =
        ApiTokensCore.create(tokens, name, scope, days, now).getOrThrow()

    @Test fun tokensAreKeptOnlyAsHashes() {
        val c = make()
        assertTrue(c.secret.startsWith("hdt_"))
        assertEquals(47, c.secret.length)
        assertEquals(ApiTokensCore.hash(c.secret), c.token.hash)
        val stored = ApiTokensCore.serialize(c.tokens)
        assertFalse("the token itself is never stored", stored.contains(c.secret.removePrefix("hdt_")))
        assertFalse("nor shown again", c.token.toPublic(now).toString().contains(c.token.hash))
        assertEquals(c.tokens, ApiTokensCore.parse(stored))
        assertNotEquals(make().secret, make().secret)
    }

    @Test fun onlyTheExactLiveTokenAuthenticates() {
        val c = make(days = 30)
        assertEquals(c.token.id, ApiTokensCore.authenticate(c.tokens, c.secret, now)?.id)
        assertNull(ApiTokensCore.authenticate(c.tokens, c.secret + "x", now))
        assertNull(ApiTokensCore.authenticate(c.tokens, c.secret.removePrefix("hdt_"), now))
        assertNull("the dashboard password is not a token", ApiTokensCore.authenticate(c.tokens, "hunter2", now))
        assertNull("expired", ApiTokensCore.authenticate(c.tokens, c.secret, now + 30 * day))
        assertNull("a token made elsewhere", ApiTokensCore.authenticate(c.tokens, make().secret, now))
    }

    @Test fun scopes() {
        val read = make(scope = "read").token
        val admin = make(scope = "admin").token
        assertTrue(ApiTokensCore.allows(read, "GET", "/api/status"))
        assertTrue(ApiTokensCore.allows(read, "GET", "/api/overview"))
        assertFalse("a read token gets what a viewer gets, no more", ApiTokensCore.allows(read, "GET", "/api/files/home"))
        assertFalse(ApiTokensCore.allows(read, "POST", "/api/services/jellyfin/restart"))
        assertFalse(ApiTokensCore.allows(read, "DELETE", "/api/files/home"))
        assertFalse("a shell is not reading", ApiTokensCore.allows(read, "GET", "/api/terminal"))
        assertFalse(ApiTokensCore.allows(read, "GET", "/api/nodes/abc/terminal"))
        assertTrue(ApiTokensCore.allows(admin, "POST", "/api/services/jellyfin/restart"))
        assertTrue(ApiTokensCore.allows(admin, "GET", "/api/terminal"))
        for (t in listOf(read, admin)) {
            assertFalse("tokens can't manage tokens", ApiTokensCore.allows(t, "GET", "/api/tokens"))
            assertFalse(ApiTokensCore.allows(t, "POST", "/api/tokens"))
            assertFalse(ApiTokensCore.allows(t, "DELETE", "/api/tokens/abc"))
        }
    }

    @Test fun badRequestsAreRefusedWithAMessage() {
        for ((name, scope, days) in listOf(Triple("", "read", 0), Triple("x".repeat(41), "read", 0), Triple("a\nb", "read", 0),
            Triple("ok", "root", 0), Triple("ok", "read", -1), Triple("ok", "read", 3651))) {
            val r = ApiTokensCore.create(emptyList(), name, scope, days, now)
            assertTrue("$name/$scope/$days", r.isFailure)
            assertTrue(r.exceptionOrNull()!!.message!!.isNotBlank())
        }
        assertEquals("trimmed", "backup", make(name = "  backup ").token.name)
    }

    @Test fun atMostTwentyLiveTokensAndExpiredOnesMakeRoom() {
        var l = emptyList<ApiTokensCore.Token>()
        repeat(ApiTokensCore.MAX_TOKENS) { l = make(l).tokens }
        assertTrue(ApiTokensCore.create(l, "one more", "read", 0, now).isFailure)
        var withExpired = emptyList<ApiTokensCore.Token>()
        repeat(ApiTokensCore.MAX_TOKENS) { withExpired = ApiTokensCore.create(withExpired, "short", "read", 1, now - 2 * day).getOrThrow().tokens }
        val c = make(withExpired)
        assertEquals("expired tokens are dropped when a new one is made", 1, c.tokens.size)
    }

    @Test fun revokeAndLastUsed() {
        val a = make(name = "a")
        val b = make(a.tokens, name = "b")
        val left = ApiTokensCore.revoke(b.tokens, a.token.id)!!
        assertEquals(listOf("b"), left.map { it.name })
        assertNull(ApiTokensCore.authenticate(left, a.secret, now))
        assertNull("unknown id", ApiTokensCore.revoke(left, "nope"))

        val used = ApiTokensCore.touch(left, b.token.id, now)!!
        assertEquals(now, used.single().lastUsed)
        assertNull("not saved again within a minute", ApiTokensCore.touch(used, b.token.id, now + 30_000))
        assertNotNull(ApiTokensCore.touch(used, b.token.id, now + 61_000))
    }

    @Test fun damagedStorageReadsAsNoTokens() {
        assertEquals(emptyList<ApiTokensCore.Token>(), ApiTokensCore.parse("not json"))
        assertEquals(emptyList<ApiTokensCore.Token>(), ApiTokensCore.parse(null))
        assertEquals(emptyList<ApiTokensCore.Token>(), ApiTokensCore.parse("""[{"id":"x","name":"n","scope":"root","hash":"${"a".repeat(64)}","created":1}]"""))
    }

    @Test fun tokenShapedValuesAreToldFromPasswords() {
        assertTrue(ApiTokensCore.looksLikeToken(make().secret))
        for (p in listOf("hunter2", "hdt_", "hdt_short", "hdt_" + "a".repeat(44), "hdm_" + "a".repeat(43)))
            assertFalse(p, ApiTokensCore.looksLikeToken(p))
    }

    @Test fun aLifetimeIsNeverGuessed() {
        assertEquals(0, ApiTokensCore.days(0))
        assertEquals(30, ApiTokensCore.days(30L))
        for (bad in listOf(null, "0", "never", 1.5, -1, 3651, true)) assertEquals("$bad", -1, ApiTokensCore.days(bad))
    }
}
