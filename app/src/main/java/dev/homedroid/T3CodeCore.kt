package dev.homedroid

import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

/**
 * Pure email validation, CLI argument construction, JSON parsing, expiry logic, and
 * serialization for the T3 Code module (T3 Connect headless enrollment + direct pairing).
 * Zero Android imports so JVM unit tests run directly.
 */
object T3CodeCore {
    const val APP_ID = "t3code"
    const val SERVICE_NAME = "t3code-server"
    const val DEFAULT_PORT = 3773
    const val TAILSCALE_PROXY_PORT = 1055
    const val NO_PROXY = "127.0.0.1,localhost,::1"
    const val BASE_DIR = "/root/.t3"
    const val RUNTIME_DIR = "/opt/t3code"
    const val T3_BIN = "$RUNTIME_DIR/t3"

    private val EMAIL_RE = Regex("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    private val ISO_UTC_RE = Regex(
        "^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?Z$",
    )

    data class ConnectStatus(
        val desired: Boolean,
        val linked: Boolean,
        val revoked: Boolean,
        val relayUrl: String?,
        val relayClientStatus: String?,
        val linkMode: String? = null,
        val publishAgentActivity: Boolean = false,
    )

    data class DeviceAuthPrompt(
        val url: String,
        val code: String?,
    )

    data class ConnectRequest(
        val requestId: String?,
        val status: String,
        val code: String?,
        val maskedAddress: String?,
        val expiresAt: String?,
        val lastError: String?,
    )

    data class Pairing(
        val id: String?,
        val token: String,
        val expiresAt: Long,
        val url: String?,
    )

    data class Status(
        val linked: Boolean = false,
        val desired: Boolean = false,
        val revoked: Boolean = false,
        val relayUrl: String? = null,
        val relayClientStatus: String? = null,
        val linkMode: String? = null,
        val publishAgentActivity: Boolean = false,
        /** The user turned on T3 Code's Tailscale address; [tailscaleUrl] is null while Tailscale has no name yet. */
        val tailscaleOn: Boolean = false,
        val tailscaleUrl: String? = null,
        val publishAuthUrl: String? = null,
        val publishAuthCode: String? = null,
        val requestStatus: String? = null,
        val requestCode: String? = null,
        val requestFor: String? = null,
        val requestExpiresAt: String? = null,
        val pairToken: String? = null,
        val pairUrl: String? = null,
        val pairExpiresAt: Long? = null,
        val error: String? = null,
    ) {
        fun hasActivePairing(nowMs: Long = System.currentTimeMillis()): Boolean =
            !pairToken.isNullOrBlank() && pairExpiresAt != null && pairExpiresAt > nowMs

        fun hasPendingRequest(): Boolean =
            requestStatus == "pending" || requestStatus == "approved"

        fun isPublishOnly(): Boolean = linkMode == "publish_only"

        /** Mobile notifications without a tunnel: active, or waiting for the browser sign-in. */
        fun pushOn(): Boolean = !publishAuthUrl.isNullOrBlank() || linked && isPublishOnly() && publishAgentActivity

        /** Full T3 Connect: linked, or waiting for approval. */
        fun connectOn(): Boolean = linked && !isPublishOnly() || hasPendingRequest()

        fun toJson(nowMs: Long = System.currentTimeMillis()): JSONObject {
            val o = JSONObject()
                .put("linked", linked)
                .put("desired", desired)
                .put("revoked", revoked)
                .put("publishAgentActivity", publishAgentActivity)
                .put("tailscaleOn", tailscaleOn)
                .put("pushOn", pushOn())
                .put("connectOn", connectOn())
            if (!relayUrl.isNullOrBlank()) o.put("relayUrl", relayUrl)
            if (!relayClientStatus.isNullOrBlank()) o.put("relayClientStatus", relayClientStatus)
            if (!linkMode.isNullOrBlank()) o.put("linkMode", linkMode)
            if (!tailscaleUrl.isNullOrBlank()) o.put("tailscaleUrl", tailscaleUrl)
            if (!publishAuthUrl.isNullOrBlank()) o.put("publishAuthUrl", publishAuthUrl)
            if (!publishAuthCode.isNullOrBlank()) o.put("publishAuthCode", publishAuthCode)
            if (!requestStatus.isNullOrBlank()) o.put("requestStatus", requestStatus)
            if (!requestCode.isNullOrBlank()) o.put("requestCode", requestCode)
            if (!requestFor.isNullOrBlank()) o.put("requestFor", requestFor)
            if (!requestExpiresAt.isNullOrBlank()) o.put("requestExpiresAt", requestExpiresAt)
            if (hasActivePairing(nowMs)) {
                val exp = checkNotNull(pairExpiresAt)
                o.put("pairToken", pairToken)
                    .put("pairExpiresAt", exp)
                    .put("pairRemainingSec", ((exp - nowMs) / 1000L).coerceAtLeast(0L))
                if (!pairUrl.isNullOrBlank()) o.put("pairUrl", pairUrl)
            }
            if (!error.isNullOrBlank()) o.put("error", error)
            return o
        }
    }

    /**
     * Validates and trims an email address for `t3 connect --for <email>`.
     * Rejects leading `-`, whitespace, control characters, shell metacharacters, and invalid shapes.
     */
    fun normalizeEmail(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s.length > 254 || s.startsWith("-")) return null
        if (s.any { it <= ' ' || it == '\u007f' }) return null
        if (!EMAIL_RE.matches(s)) return null
        val domain = s.substringAfter('@')
        if (domain.startsWith('.') || domain.endsWith('.') || ".." in domain) return null
        return s
    }

    /** Parses `t3 connect status --json`, returning null if malformed or missing expected keys. */
    fun parseConnectStatus(raw: String): ConnectStatus? {
        return try {
            val obj = extractJsonObject(raw) ?: return null
            if (!obj.has("linked") || !obj.has("desired")) return null
            val relayUrl = obj.optStringOrNull("relayUrl")
            val relayClientStatus = obj.optJSONObject("relayClient")?.optStringOrNull("status")
            ConnectStatus(
                desired = obj.optBoolean("desired", false),
                linked = obj.optBoolean("linked", false),
                revoked = obj.optBoolean("revoked", false),
                relayUrl = relayUrl,
                relayClientStatus = relayClientStatus,
                linkMode = obj.optStringOrNull("linkMode"),
                publishAgentActivity = obj.optBoolean("publishAgentActivity", false),
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Parses `t3 connect --for <email> --json` or `t3 connect request status --json`. */
    fun parseConnectRequest(raw: String): ConnectRequest? {
        return try {
            val obj = extractJsonObject(raw) ?: return null
            val status = obj.optStringOrNull("status") ?: return null
            ConnectRequest(
                requestId = obj.optStringOrNull("requestId"),
                status = status,
                code = obj.optStringOrNull("code"),
                maskedAddress = obj.optStringOrNull("for"),
                expiresAt = obj.optStringOrNull("expiresAt"),
                lastError = obj.optStringOrNull("lastError"),
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Parses `t3 auth pairing create --json` and computes an optional Tailscale pairing URL. */
    fun parsePairing(
        raw: String,
        tailscaleDns: String? = null,
        port: Int = DEFAULT_PORT,
    ): Pairing? {
        return try {
            val obj = extractJsonObject(raw) ?: return null
            val token = obj.optStringOrNull("credential") ?: return null
            val expiresAt = parseIsoMillis(obj.optStringOrNull("expiresAt")) ?: return null
            Pairing(
                id = obj.optStringOrNull("id"),
                token = token,
                expiresAt = expiresAt,
                url = fallbackPairingUrl(token, tailscaleDns, port),
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Parses an ISO-8601 UTC timestamp (`YYYY-MM-DDTHH:MM:SS(.sss)Z`) into epoch milliseconds. */
    fun parseIsoMillis(raw: String?): Long? {
        val m = ISO_UTC_RE.matchEntire(raw?.trim().orEmpty()) ?: return null
        val year = m.groupValues[1].toIntOrNull() ?: return null
        val month = m.groupValues[2].toIntOrNull() ?: return null
        val day = m.groupValues[3].toIntOrNull() ?: return null
        val hour = m.groupValues[4].toIntOrNull() ?: return null
        val minute = m.groupValues[5].toIntOrNull() ?: return null
        val second = m.groupValues[6].toIntOrNull() ?: return null
        val frac = m.groupValues[7]
        val millis = when {
            frac.isEmpty() -> 0
            frac.length >= 3 -> frac.substring(0, 3).toIntOrNull() ?: return null
            else -> frac.padEnd(3, '0').toIntOrNull() ?: return null
        }
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) {
            return null
        }
        val cal = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            isLenient = false
            clear()
            set(year, month - 1, day, hour, minute, second)
            set(Calendar.MILLISECOND, millis)
        }
        return runCatching { cal.timeInMillis }.getOrNull()
    }

    val ROUTE = TailscaleServeCore.Route(APP_ID, "tailnet", DEFAULT_PORT, DEFAULT_PORT)

    /** Whether T3 Code has its own address on the tailnet: the saved route is the only state, shared with Tailscale's settings. */
    fun tailnetOn(routesJson: String): Boolean = ROUTE in TailscaleServeCore.parseRoutes(routesJson)

    fun withTailnetRoute(routesJson: String, on: Boolean): String {
        val others = TailscaleServeCore.parseRoutes(routesJson).filter { it.app != APP_ID }
        return TailscaleServeCore.routesJson((if (on) others + ROUTE else others).sortedBy { it.app })
    }

    /** Builds `https://<tailscaleDns>:<port>` when Tailscale DNS is known, or null otherwise. */
    fun tailscaleUrl(
        tailscaleDns: String?,
        port: Int = DEFAULT_PORT,
    ): String? {
        val dns = tailscaleDns?.trim()?.trimEnd('.').orEmpty()
        return if (dns.isEmpty()) null else "https://$dns:$port"
    }

    /**
     * Environment for `t3code-server`. Homedroid runs `tailscaled` in userspace mode without a
     * kernel tun/MagicDNS resolver, so processes inside proot get `ENOTFOUND` for `*.ts.net`
     * peers unless outbound HTTP/HTTPS goes through Tailscale's local proxy (`127.0.0.1:1055`)
     * with `NODE_USE_ENV_PROXY=1` (honored by T3 Code's undici/PeerLinks dispatcher).
     */
    fun serverEnv(
        baseEnv: Map<String, String>,
        tailscaleProxyEnabled: Boolean,
        proxyPort: Int = TAILSCALE_PROXY_PORT,
    ): Map<String, String> {
        if (!tailscaleProxyEnabled) return baseEnv
        val proxyUrl = "http://127.0.0.1:$proxyPort"
        return LinkedHashMap(baseEnv).apply {
            put("HTTP_PROXY", proxyUrl)
            put("HTTPS_PROXY", proxyUrl)
            put("NO_PROXY", NO_PROXY)
            put("NODE_USE_ENV_PROXY", "1")
        }
    }

    /**
     * Makes `t3code-server` wait for `tailscaled`'s local proxy port at startup whenever it is
     * configured to route outbound requests through it, preventing boot races against `127.0.0.1:1055`.
     */
    fun withTailscaleProxyWait(
        waits: Map<String, List<StartOrderCore.Wait>>,
        t3codeRunning: Boolean,
        tailscaleProxyEnabled: Boolean,
        proxyPort: Int = TAILSCALE_PROXY_PORT,
    ): Map<String, List<StartOrderCore.Wait>> {
        if (!t3codeRunning || !tailscaleProxyEnabled) return waits
        val tsWait = StartOrderCore.Wait("tailscaled", proxyPort)
        val existing = waits[SERVICE_NAME].orEmpty()
        if (tsWait in existing) return waits
        return LinkedHashMap(waits).apply {
            put(SERVICE_NAME, existing + tsWait)
        }
    }

    /** Parses the HTTPS sign-in URL and optional device code printed by `t3 connect link --publish-only --headless`. */
    fun parseDeviceAuthPrompt(text: String): DeviceAuthPrompt? {
        val url = Regex("https://[^\\s\"'<>]+")
            .findAll(text)
            .map { it.value.trimEnd('.', ',', ';', ')') }
            .firstOrNull { candidate ->
                val uri = runCatching { URI(candidate) }.getOrNull() ?: return@firstOrNull false
                val host = uri.host?.trim().orEmpty()
                uri.scheme == "https" && host.isNotEmpty() && '.' in host
            } ?: return null
        val code = Regex("(?im)^\\s*Code:\\s*([A-Za-z0-9-]+)\\s*$").find(text)?.groupValues?.getOrNull(1)?.trim()
        return DeviceAuthPrompt(url = url, code = code?.takeIf { it.isNotEmpty() })
    }

    /** Builds `https://<tailscaleDns>:<port>/pair#token=<token>` when Tailscale DNS is known. */
    fun fallbackPairingUrl(
        token: String,
        tailscaleDns: String?,
        port: Int = DEFAULT_PORT,
    ): String? {
        val cleanToken = token.trim()
        val base = tailscaleUrl(tailscaleDns, port) ?: return null
        if (cleanToken.isEmpty()) return null
        val encoded = URLEncoder.encode(cleanToken, "UTF-8").replace("+", "%20")
        return "$base/pair#token=$encoded"
    }

    fun connectStatusCommand(): List<String> =
        listOf(T3_BIN, "connect", "status", "--base-dir", BASE_DIR, "--json")

    fun connectRequestStatusCommand(): List<String> =
        listOf(T3_BIN, "connect", "request", "status", "--base-dir", BASE_DIR, "--json")

    fun connectForCommand(email: String): List<String> {
        val clean = normalizeEmail(email)
            ?: throw IllegalArgumentException("Enter a valid email address")
        return listOf(T3_BIN, "connect", "--for", clean, "--base-dir", BASE_DIR, "--json")
    }

    fun connectCancelCommand(): List<String> =
        listOf(T3_BIN, "connect", "request", "cancel", "--base-dir", BASE_DIR)

    fun connectUnlinkCommand(): List<String> =
        listOf(T3_BIN, "connect", "unlink", "--base-dir", BASE_DIR)

    fun createPairingCommand(label: String = "Homedroid"): List<String> =
        listOf(T3_BIN, "auth", "pairing", "create", "--base-dir", BASE_DIR, "--label", label, "--json")

    fun connectPublishOnlyLinkCommand(): List<String> =
        listOf(T3_BIN, "connect", "link", "--publish-only", "--headless", "--base-dir", BASE_DIR)

    fun publishToggleCommand(enable: Boolean): List<String> =
        if (enable) listOf(T3_BIN, "connect", "publish", "--base-dir", BASE_DIR)
        else listOf(T3_BIN, "connect", "publish", "--disable", "--base-dir", BASE_DIR)

    /** Extracts the last JSON object from CLI stdout (tolerates leading log lines). */
    private fun extractJsonObject(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) return JSONObject(trimmed)
        val idx = trimmed.indexOf('{')
        if (idx < 0) return null
        return JSONObject(trimmed.substring(idx))
    }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }
}
