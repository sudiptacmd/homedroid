package dev.homedroid

import org.json.JSONObject

/**
 * Pure transport protocol validation and non-blocking edge health classification for `cloudflared`.
 * Reads recent lines from the daemon's in-memory `LogRing` with zero network or disk I/O and no
 * Android imports so it is tested directly on the JVM.
 */
object TunnelHealthCore {
    const val PROTOCOL_AUTO = "auto"
    const val PROTOCOL_QUIC = "quic"
    const val PROTOCOL_HTTP2 = "http2"
    const val LOG_TAIL_LINES = 200

    val PROTOCOLS = listOf(PROTOCOL_AUTO, PROTOCOL_QUIC, PROTOCOL_HTTP2)

    enum class State(val wire: String) {
        CONNECTING("connecting"),
        CONNECTED("connected"),
        DEGRADED("degraded"),
    }

    enum class Issue(val wire: String) {
        QUIC_TIMEOUT("quic_timeout"),
        NO_REPLICAS("no_replicas"),
        DNS_ERROR("dns_error"),
    }

    enum class Status(val wire: String) {
        OFF("off"),
        STOPPED("stopped"),
        STARTING("starting"),
        CONNECTING("connecting"),
        CONNECTED("connected"),
        DEGRADED("degraded"),
    }

    data class EdgeHealth(
        val state: State,
        val issue: Issue? = null,
        val protocol: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("state", state.wire)
            .put("issue", issue?.wire ?: JSONObject.NULL)
            .put("protocol", protocol ?: JSONObject.NULL)
    }

    /** Normalized protocol for storage/API; unknown or blank values fall back to [PROTOCOL_AUTO]. */
    fun normalizeProtocol(raw: String?): String {
        val value = raw?.trim()?.lowercase().orEmpty()
        return if (value in PROTOCOLS) value else PROTOCOL_AUTO
    }

    /** Strict protocol parser for API requests; returns null for non-strings or unsupported values. */
    fun parseProtocol(raw: Any?): String? {
        if (raw !is String) return null
        val value = raw.trim().lowercase()
        return if (value in PROTOCOLS) value else null
    }

    /**
     * Environment overrides for `cloudflared`. Returns an empty map for [PROTOCOL_AUTO] so the
     * default launch environment stays unchanged.
     */
    fun protocolEnv(protocol: String): Map<String, String> = when (normalizeProtocol(protocol)) {
        PROTOCOL_QUIC -> mapOf("TUNNEL_TRANSPORT_PROTOCOL" to PROTOCOL_QUIC)
        PROTOCOL_HTTP2 -> mapOf("TUNNEL_TRANSPORT_PROTOCOL" to PROTOCOL_HTTP2)
        else -> emptyMap()
    }

    /**
     * Inspects recent `cloudflared` output lines (oldest first) and classifies edge health.
     * Resets state at supervisor lifecycle markers (`! ...`) and `Starting tunnel` boundaries so
     * earlier runs do not produce stale status. Subsequent `Registered tunnel connection` lines
     * clear prior timeout, replica, or DNS issues.
     */
    fun inspect(lines: List<String>): EdgeHealth {
        var state = State.CONNECTING
        var issue: Issue? = null
        var protocol: String? = null

        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("! ") || START_BOUNDARY.containsMatchIn(line)) {
                state = State.CONNECTING
                issue = null
                protocol = null
                continue
            }
            if (REGISTERED.containsMatchIn(line)) {
                state = State.CONNECTED
                issue = null
                PROTOCOL_FIELD.find(line)?.groupValues?.get(1)?.lowercase()
                    ?.takeIf { it == PROTOCOL_QUIC || it == PROTOCOL_HTTP2 }
                    ?.let { protocol = it }
                continue
            }
            when {
                QUIC_TIMEOUT.containsMatchIn(line) -> {
                    state = State.DEGRADED
                    issue = Issue.QUIC_TIMEOUT
                }
                ZERO_REPLICAS.containsMatchIn(line) -> {
                    state = State.DEGRADED
                    issue = Issue.NO_REPLICAS
                }
                isDnsFailure(line) -> {
                    state = State.DEGRADED
                    issue = Issue.DNS_ERROR
                }
            }
        }
        return EdgeHealth(state, issue, protocol)
    }

    /**
     * Overall tunnel status combining saved configuration, supervisor daemon state, and parsed
     * edge health (never reports [Status.CONNECTED] solely because a token is saved).
     */
    fun status(
        hasToken: Boolean,
        disabled: Boolean,
        daemonState: String?,
        edge: EdgeHealth,
    ): Status {
        if (!hasToken || disabled) return Status.OFF
        return when (daemonState?.lowercase()) {
            null, "stopped" -> Status.STOPPED
            "backoff" -> Status.DEGRADED
            "starting" -> Status.STARTING
            "running" -> when (edge.state) {
                State.CONNECTED -> Status.CONNECTED
                State.DEGRADED -> Status.DEGRADED
                State.CONNECTING -> Status.CONNECTING
            }
            else -> Status.CONNECTING
        }
    }

    private fun isDnsFailure(line: String): Boolean {
        if (ORIGIN_ERROR.containsMatchIn(line)) return false
        if (NO_SUCH_HOST.containsMatchIn(line)) return true
        return CONNECTION_REFUSED.containsMatchIn(line) && DNS_CONTEXT.containsMatchIn(line)
    }

    private val START_BOUNDARY = Regex(
        """(?:^|\s)INF\s+Starting tunnel\b|"message"\s*:\s*"Starting tunnel"|^Starting tunnel\b""",
        RegexOption.IGNORE_CASE,
    )
    private val REGISTERED = Regex("""Registered tunnel connection""", RegexOption.IGNORE_CASE)
    private val PROTOCOL_FIELD = Regex("""["']?protocol["']?\s*[=:]\s*["']?([a-z0-9]+)["']?""", RegexOption.IGNORE_CASE)
    private val QUIC_TIMEOUT = Regex("""timeout:\s*no recent network activity""", RegexOption.IGNORE_CASE)
    private val ZERO_REPLICAS = Regex("""\b0\s+active\s+replicas?\b""", RegexOption.IGNORE_CASE)
    private val NO_SUCH_HOST = Regex("""no such host""", RegexOption.IGNORE_CASE)
    private val CONNECTION_REFUSED = Regex("""connection refused""", RegexOption.IGNORE_CASE)
    private val DNS_CONTEXT = Regex("""(?:lookup|dns|:53\b|udp|resolv(?:e|er)|nameserver|argotunnel)""", RegexOption.IGNORE_CASE)
    private val ORIGIN_ERROR = Regex("""origin\s*service""", RegexOption.IGNORE_CASE)
}
