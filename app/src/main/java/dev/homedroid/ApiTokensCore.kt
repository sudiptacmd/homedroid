package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * API tokens for scripts and other programs, instead of the dashboard password: each has a
 * name, a scope and optionally an expiry, and can be revoked on its own. Only a SHA-256 hash of
 * each token is kept; the token itself is shown once, when it is made.
 *
 * Scopes: "read" may only read (GET/HEAD), and never opens a terminal (a shell is not reading);
 * "admin" may do what a logged-in browser may, except manage tokens.
 */
object ApiTokensCore {
    const val PREFIX = "hdt_"
    const val MAX_TOKENS = 20
    val SCOPES = setOf("read", "admin")
    /** Sent with answers to requests that used the dashboard password as a Bearer token. */
    val PASSWORD_DEPRECATION = mapOf(
        "Deprecation" to "true",
        "Warning" to "299 homedroid \"The dashboard password as a Bearer token is deprecated; use an API token\"",
    )
    private const val DAY_MS = 24 * 3600_000L
    /** How often a token's "last used" time is saved, so busy scripts don't write on every call. */
    const val LAST_USED_EVERY_MS = 60_000L

    data class Token(
        val id: String,
        val name: String,
        val scope: String,
        val hash: String,
        val created: Long,
        /** 0: never expires. */
        val expires: Long,
        val lastUsed: Long = 0,
    ) {
        fun expired(now: Long) = expires in 1..now

        /** For the dashboard: everything but the hash. */
        fun toPublic(now: Long): JSONObject = JSONObject().put("id", id).put("name", name).put("scope", scope)
            .put("created", created).put("expires", expires).put("lastUsed", lastUsed).put("expired", expired(now))

        fun toStored(): JSONObject = JSONObject().put("id", id).put("name", name).put("scope", scope).put("hash", hash)
            .put("created", created).put("expires", expires).put("lastUsed", lastUsed)
    }

    fun parse(stored: String?): List<Token> = try {
        val a = JSONArray(stored?.ifBlank { null } ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val t = Token(o.getString("id"), o.getString("name"), o.getString("scope"), o.getString("hash"),
                o.getLong("created"), o.optLong("expires"), o.optLong("lastUsed"))
            t.takeIf { it.scope in SCOPES && Regex("[0-9a-f]{64}").matches(it.hash) }
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun serialize(tokens: List<Token>): String = JSONArray().apply { tokens.forEach { put(it.toStored()) } }.toString()

    fun hash(secret: String): String =
        MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()).joinToString("") { "%02x".format(it) }

    /** A new token: "hdt_" and 32 random bytes, URL-safe base64 (47 characters). */
    fun newSecret(random: SecureRandom = SecureRandom()): String =
        PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

    private val SHAPE = Regex("${PREFIX}[A-Za-z0-9_-]{43}")

    /** [given] has the shape of a token from [newSecret], whether or not one exists. */
    fun looksLikeToken(given: String) = SHAPE.matches(given)

    /** The requested lifetime in whole days, or -1 (refused by [create]): never guess "never expires". */
    fun days(value: Any?): Int = (value as? Number)?.toDouble()?.takeIf { it % 1 == 0.0 && it in 0.0..3650.0 }?.toInt() ?: -1

    class Created(val tokens: List<Token>, val token: Token, val secret: String)

    /** Makes a token; [days] 0 never expires. Fails with a message for the user. */
    fun create(
        tokens: List<Token>, name: String, scope: String, days: Int, now: Long,
        random: SecureRandom = SecureRandom(),
    ): Result<Created> {
        val clean = name.trim()
        fun fail(m: String) = Result.failure<Created>(IllegalArgumentException(m))
        if (clean.isEmpty() || clean.length > 40 || clean.any { it.isISOControl() }) return fail("Name the token, in up to 40 characters, like \"backup script\"")
        if (scope !in SCOPES) return fail("Choose what the token may do: read or admin")
        if (days !in 0..3650) return fail("Choose when the token expires: in 1 to 3650 days, or never")
        val live = tokens.filterNot { it.expired(now) }
        if (live.size >= MAX_TOKENS) return fail("You have $MAX_TOKENS tokens; revoke one you no longer use first")
        val secret = newSecret(random)
        val id = ByteArray(6).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val token = Token(id, clean, scope, hash(secret), now, if (days == 0) 0 else now + days * DAY_MS)
        return Result.success(Created(live + token, token, secret))
    }

    /** The live token [given] is, or null. Compares hashes in constant time. */
    fun authenticate(tokens: List<Token>, given: String, now: Long): Token? {
        if (!given.startsWith(PREFIX) || given.length > 128) return null
        val h = hash(given).toByteArray()
        return tokens.firstOrNull { MessageDigest.isEqual(it.hash.toByteArray(), h) }?.takeIf { !it.expired(now) }
    }

    /**
     * Whether [token] may make this request. A read token gets exactly what a viewer login gets
     * ([ViewerAccessCore.allowed]), and its answers are redacted the same way; never a terminal.
     * Managing tokens is for a logged-in browser only, so a leaked token can't make more.
     */
    fun allows(token: Token, method: String, path: String, query: Map<String, String> = emptyMap()): Boolean {
        if (path == "/api/tokens" || path.startsWith("/api/tokens/")) return false
        if (token.scope == "admin") return true
        return method == "GET" && ViewerAccessCore.allowed(method, path, query)
    }

    /** [tokens] with [id]'s "last used" set to [now], or null when that need not be saved yet. */
    fun touch(tokens: List<Token>, id: String, now: Long): List<Token>? {
        val t = tokens.firstOrNull { it.id == id } ?: return null
        if (now - t.lastUsed < LAST_USED_EVERY_MS) return null
        return tokens.map { if (it.id == id) it.copy(lastUsed = now) else it }
    }

    fun revoke(tokens: List<Token>, id: String): List<Token>? =
        tokens.takeIf { l -> l.any { it.id == id } }?.filterNot { it.id == id }
}
