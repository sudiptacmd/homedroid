package dev.homedroid

import org.json.JSONObject

/**
 * Pure validation, status evaluation, and payload formatting for authenticated first-run setup
 * of apps with an [AuthSetupSpec] (currently Audiobookshelf). No Android framework dependencies.
 */
object AppAuthCore {
    const val KIND_AUDIOBOOKSHELF = "audiobookshelf"
    const val STATE_FILE = ".homedroid-auth-state"
    const val PROMOTE_FILE = ".homedroid-promote-now"
    const val AUDIOBOOKSHELF_DB = "absdatabase.sqlite"
    const val STATE_PENDING = "pending"
    const val STATE_CONFIGURED = "configured"

    data class LoginSetupStatus(
        val pending: Boolean,
        val localOnly: Boolean,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("pending", pending)
            .put("localOnly", localOnly)
    }

    data class AudiobookshelfStatus(
        val isInit: Boolean,
        val serverVersion: String?,
    )

    /**
     * Evaluates whether first-run login setup is still pending. Fail-closed: if the database
     * does not exist, setup is always pending even if a stale marker file says "configured".
     */
    fun status(
        dbExists: Boolean,
        stateMarker: String?,
        dbHasRootUser: () -> Boolean? = { null },
    ): LoginSetupStatus? {
        if (!dbExists) return LoginSetupStatus(pending = true, localOnly = true)
        return when (stateMarker?.trim()?.lowercase()) {
            STATE_CONFIGURED -> null
            STATE_PENDING -> LoginSetupStatus(pending = true, localOnly = true)
            else -> if (dbHasRootUser() == true) null else LoginSetupStatus(pending = true, localOnly = true)
        }
    }

    /** Validates dashboard-supplied first-run credentials without echoing secrets back. */
    fun validateCredentials(username: String, password: String, confirmPassword: String?): String? {
        if (username.any { it.code < 0x20 || it.code == 0x7f }) return "Username contains invalid control characters"
        val user = username.trim()
        if (user.isEmpty()) return "Enter a username"
        if (user.length > 64) return "Username must be 64 characters or fewer"
        if (password.isEmpty()) return "Enter a password"
        if (password.length < 8) return "Use a password of at least 8 characters"
        if (password.length > 128) return "Password must be 128 characters or fewer"
        if (password.any { it.code < 0x20 || it.code == 0x7f }) return "Password contains invalid control characters"
        if (confirmPassword != null && password != confirmPassword) return "Passwords do not match"
        return null
    }

    /** Parses `GET /status` from Audiobookshelf; returns null if missing `isInit` or unexpected app. */
    fun parseAudiobookshelfStatus(body: String): AudiobookshelfStatus? {
        val obj = try {
            JSONObject(body)
        } catch (_: Exception) {
            return null
        }
        if (!obj.has("isInit") || obj.opt("isInit") !is Boolean) return null
        if (obj.has("app") && !obj.isNull("app") && obj.optString("app") != KIND_AUDIOBOOKSHELF) {
            return null
        }
        val version = if (obj.isNull("serverVersion")) null else obj.optString("serverVersion").ifBlank { null }
        return AudiobookshelfStatus(
            isInit = obj.getBoolean("isInit"),
            serverVersion = version,
        )
    }

    /** Builds the `POST /init` payload expected by Audiobookshelf. */
    fun buildAudiobookshelfInitPayload(username: String, password: String): JSONObject =
        JSONObject().put(
            "newRoot",
            JSONObject()
                .put("username", username.trim())
                .put("password", password),
        )

    /** Extracts a short, single-line plain-text error message; discards HTML responses. */
    fun sanitizeError(body: String): String? {
        val cleaned = body.replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("[\\u0000-\\u001f\\u007f]+"), "")
            .trim()
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase()
        if (lower.startsWith("<!doctype") || lower.startsWith("<html") || "<html" in lower) return null
        return cleaned.take(200).trim().ifEmpty { null }
    }
}
