package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The optional read-only "viewer" dashboard role. Pure rules with no Android imports:
 * which API calls a viewer may make (deny by default), which fields are removed from the
 * answers they get, and how the viewer password is stored and checked.
 *
 * The server enforces this; the dashboard only hides controls for convenience.
 */
object ViewerAccessCore {
    const val ADMIN = "admin"
    const val VIEWER = "viewer"

    /** Query parameters that turn a GET into work (update checks), so a viewer may not send them. */
    private val WORK_QUERY = mapOf("modules" to "check", "update" to "refresh")

    /**
     * Read-only GET endpoints a viewer may call, as the segments after /api/. Everything else,
     * including every non-GET request, terminals, files, cluster forwarding and anything added
     * later, is refused until it is listed here on purpose.
     */
    private val READ_ONLY_GET = setOf(
        listOf("status"), listOf("overview"), listOf("modules"), listOf("job"), listOf("services"),
        listOf("deploys"), listOf("settings"), listOf("update"), listOf("session"),
    )

    /** True when a viewer session may make this request. [path] is the full request path without the query. */
    fun allowed(method: String, path: String, query: Map<String, String>): Boolean {
        if (!path.startsWith("/api/")) return false
        val seg = path.removePrefix("/api/").split('/')
        if (method == "POST" && seg == listOf("logout")) return true
        if (method != "GET" || seg !in READ_ONLY_GET) return false
        WORK_QUERY[seg[0]]?.let { if (query.containsKey(it)) return false }
        return true
    }

    /**
     * Removes what a viewer must not see from a JSON answer to an allowed GET. Fields are cut by
     * endpoint, then a last pass drops any secret-looking key anywhere in the answer. Returns
     * null when [body] is not JSON, so the caller refuses the answer instead of passing it on.
     */
    fun redact(path: String, body: ByteArray): ByteArray? {
        val seg = path.removePrefix("/api/").split('/')
        val text = String(body, Charsets.UTF_8)
        val parsed: Any = try { JSONObject(text) } catch (_: Exception) {
            try { JSONArray(text) } catch (_: Exception) { return null }
        }
        when (seg.firstOrNull()) {
            "overview" -> (parsed as? JSONObject)?.let { o ->
                o.optJSONObject("status")?.put("role", VIEWER)
                o.optJSONObject("modules")?.let(::modules)
                o.optJSONArray("deploys")?.let(::deploys)
            }
            "status" -> (parsed as? JSONObject)?.put("role", VIEWER)
            "modules" -> (parsed as? JSONObject)?.let(::modules)
            "deploys" -> (parsed as? JSONArray)?.let(::deploys)
            "job" -> (parsed as? JSONObject)?.let(::job)
            "settings" -> (parsed as? JSONObject)?.remove("viewerPasswordSet")
        }
        scrub(parsed)
        return parsed.toString().toByteArray(Charsets.UTF_8)
    }

    private fun job(o: JSONObject) { o.put("log", JSONArray()) }

    private fun modules(o: JSONObject) {
        o.optJSONObject("job")?.let(::job)
        for (key in listOf("core", "apps")) {
            val list = o.optJSONArray(key) ?: continue
            for (i in 0 until list.length()) list.optJSONObject(i)?.let { m ->
                // Generated logins and setup details, Tailscale's sign-in link/key state, and pairing/connect codes.
                listOf("notice", "setupNotice", "loginSetup", "tailscale", "t3code", "openmausbot", "engramCloud").forEach(m::remove)
            }
        }
    }

    private fun deploys(list: JSONArray) {
        for (i in 0 until list.length()) list.optJSONObject(i)?.let { d ->
            listOf("env", "repo", "build", "start", "hooks", "hasToken", "hasWebhookSecret", "error", "pipeline", "balanced")
                .forEach(d::remove)
        }
    }

    /** Defense in depth: keys that name a secret never reach a viewer, wherever they are nested. */
    private val SECRET_KEY = Regex("(?i)(pass(word|phrase)?|secret|token|api_?key|auth_?key|private_?key|credential)")
    private val HARMLESS_KEYS = setOf("hasConnection", "hasAuthKey")

    private fun scrub(node: Any?) {
        when (node) {
            is JSONObject -> node.keys().asSequence().toList().forEach { k ->
                if (k !in HARMLESS_KEYS && SECRET_KEY.containsMatchIn(k)) node.remove(k) else scrub(node.opt(k))
            }
            is JSONArray -> for (i in 0 until node.length()) scrub(node.opt(i))
        }
    }

    // --- the viewer password ---------------------------------------------------------------------

    private const val ITERATIONS = 60_000
    private const val PREFIX = "pbkdf2-sha256"

    /** `pbkdf2-sha256$iterations$salt$hash` (hex); the plain password is never stored. */
    fun hashPassword(password: String, salt: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }): String =
        listOf(PREFIX, ITERATIONS.toString(), hex(salt), hex(derive(password, salt, ITERATIONS))).joinToString("$")

    /** Constant-time check of [password] against a [stored] hash; an empty or malformed hash matches nothing. */
    fun verifyPassword(password: String, stored: String): Boolean {
        val parts = stored.split('$')
        if (parts.size != 4 || parts[0] != PREFIX) return false
        val iterations = parts[1].toIntOrNull()?.takeIf { it in 1..1_000_000 } ?: return false
        val salt = unhex(parts[2]) ?: return false
        val expected = unhex(parts[3]) ?: return false
        return MessageDigest.isEqual(derive(password, salt, iterations), expected)
    }

    /** Why [password] cannot be the viewer password, or null when it can. */
    fun passwordError(password: String, adminPassword: String): String? = when {
        password.length !in 12..128 || password.any { it.isISOControl() } -> "Use 12–128 characters without control characters"
        MessageDigest.isEqual(password.toByteArray(), adminPassword.toByteArray()) -> "The viewer password must differ from the admin password"
        else -> null
    }

    /** True when [adminCandidate] would equal the saved viewer password, so it cannot become the admin one. */
    fun clashesWithViewer(adminCandidate: String, storedViewerHash: String): Boolean =
        storedViewerHash.isNotEmpty() && verifyPassword(adminCandidate, storedViewerHash)

    private fun derive(password: String, salt: ByteArray, iterations: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, iterations, 256)).encoded

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String): ByteArray? =
        if (s.isEmpty() || s.length % 2 != 0 || !s.all { it in '0'..'9' || it in 'a'..'f' }) null
        else ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
