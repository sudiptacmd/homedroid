package dev.homedroid

import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Pure validation, status evaluation, socket HTTP framing, and payload formatting for
 * authenticated first-run setup of apps with an [AuthSetupSpec] (currently Audiobookshelf).
 * No Android framework dependencies.
 */
object AppAuthCore {
    const val KIND_AUDIOBOOKSHELF = "audiobookshelf"
    const val STATE_FILE = ".homedroid-auth-state"
    const val PROMOTE_FILE = ".homedroid-promote-now"
    const val SETUP_DIR = ".setup"
    const val SETUP_SOCKET = "s.sock"
    const val AUDIOBOOKSHELF_DB = "absdatabase.sqlite"
    const val STATE_PENDING = "pending"
    const val STATE_CONFIGURED = "configured"
    const val ERR_UNSUPPORTED = "unsupported"
    const val ERR_VALIDATION = "validation"
    const val ERR_UNREACHABLE = "unreachable"
    const val ERR_UNEXPECTED = "unexpected_response"
    const val ERR_ALREADY_CONFIGURED = "already_configured"
    const val ERR_REJECTED = "rejected"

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

    data class RawHttpReply(
        val code: Int,
        val body: String,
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

    /** Formats an HTTP/1.1 request with `Connection: close` for transport over a Unix domain socket. */
    fun formatSocketHttpRequest(method: String, path: String, jsonBody: String? = null): ByteArray {
        require(method.isNotEmpty() && method.all { it in 'A'..'Z' }) { "Invalid HTTP method" }
        require(path.startsWith("/") && path.none { it == '\r' || it == '\n' || it == ' ' }) { "Invalid HTTP path" }
        val bodyBytes = jsonBody?.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
            append("Host: localhost\r\n")
            append("Connection: close\r\n")
            append("Accept: application/json\r\n")
            if (bodyBytes != null) {
                append("Content-Type: application/json; charset=utf-8\r\n")
                append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            }
            append("\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        if (bodyBytes == null) return headers
        return ByteArray(headers.size + bodyBytes.size).also { out ->
            headers.copyInto(out, 0)
            bodyBytes.copyInto(out, headers.size)
        }
    }

    /** Parses an HTTP/1.x response read from a Unix socket, supporting Content-Length and chunked encoding. */
    fun parseSocketHttpReply(raw: ByteArray): RawHttpReply? {
        val (headerEnd, sepLen) = findHeaderEnd(raw) ?: return null
        val headerText = String(raw, 0, headerEnd, Charsets.ISO_8859_1)
        val lines = headerText.split("\r\n", "\n")
        val statusLine = lines.firstOrNull() ?: return null
        val statusMatch = Regex("^HTTP/1\\.[01]\\s+(\\d{3})(?:\\s.*)?$").matchEntire(statusLine) ?: return null
        val code = statusMatch.groupValues[1].toIntOrNull()?.takeIf { it in 100..599 } ?: return null

        val headers = linkedMapOf<String, String>()
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) return null
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            headers[name] = headers[name]?.let { "$it, $value" } ?: value
        }

        val bodyStart = headerEnd + sepLen
        val bodyRaw = raw.copyOfRange(bodyStart, raw.size)
        val transferEncoding = headers["transfer-encoding"]?.lowercase().orEmpty()
        val isChunked = transferEncoding.split(',').any { it.trim() == "chunked" }
        val decodedBody = when {
            isChunked -> decodeChunked(bodyRaw) ?: return null
            "content-length" in headers -> {
                val len = headers["content-length"]?.toIntOrNull() ?: return null
                if (len < 0 || bodyRaw.size < len) return null
                bodyRaw.copyOfRange(0, len)
            }
            else -> bodyRaw
        }
        return RawHttpReply(code, String(decodedBody, Charsets.UTF_8))
    }

    private fun findHeaderEnd(raw: ByteArray): Pair<Int, Int>? {
        for (i in 0 until raw.size - 1) {
            if (i + 3 < raw.size &&
                raw[i] == '\r'.code.toByte() && raw[i + 1] == '\n'.code.toByte() &&
                raw[i + 2] == '\r'.code.toByte() && raw[i + 3] == '\n'.code.toByte()
            ) {
                return i to 4
            }
            if (raw[i] == '\n'.code.toByte() && raw[i + 1] == '\n'.code.toByte()) {
                return i to 2
            }
        }
        return null
    }

    private fun decodeChunked(data: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream()
        var pos = 0
        while (true) {
            val lineEnd = findLineEnd(data, pos) ?: return null
            val sizeLine = String(data, pos, lineEnd - pos, Charsets.ISO_8859_1)
                .substringBefore(';')
                .trim()
            val chunkSize = sizeLine.toIntOrNull(16) ?: return null
            if (chunkSize < 0) return null
            pos = skipLineBreak(data, lineEnd)
            if (chunkSize == 0) {
                return out.toByteArray()
            }
            if (chunkSize > data.size - pos) return null
            out.write(data, pos, chunkSize)
            pos += chunkSize
            if (pos >= data.size) return null
            pos = when {
                pos + 1 < data.size && data[pos] == '\r'.code.toByte() && data[pos + 1] == '\n'.code.toByte() -> pos + 2
                data[pos] == '\n'.code.toByte() -> pos + 1
                else -> return null
            }
        }
    }

    private fun findLineEnd(data: ByteArray, start: Int): Int? {
        for (i in start until data.size) {
            if (data[i] == '\n'.code.toByte()) {
                return if (i > start && data[i - 1] == '\r'.code.toByte()) i - 1 else i
            }
        }
        return null
    }

    private fun skipLineBreak(data: ByteArray, lineEnd: Int): Int {
        if (lineEnd + 1 < data.size && data[lineEnd] == '\r'.code.toByte() && data[lineEnd + 1] == '\n'.code.toByte()) {
            return lineEnd + 2
        }
        return if (lineEnd < data.size && data[lineEnd] == '\n'.code.toByte()) lineEnd + 1 else lineEnd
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
