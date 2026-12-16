package dev.homedroid

import java.net.URI

/**
 * The optional Tailscale login (control) server, for self-hosted Headscale (issue #162). Empty means
 * Tailscale's own. No Android imports, so it is tested on the JVM.
 */
object TailscaleLoginCore {
    const val MAX_LENGTH = 255

    /**
     * The login server to save: "" for the default, the cleaned URL (lower-case scheme and host, no trailing
     * slash) for a valid one, or null when [raw] isn't acceptable. Only https:// with a host is accepted; no
     * username or password, no query, no fragment, no spaces or control characters.
     */
    fun normalize(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.length > MAX_LENGTH) return null
        if (s.any { it.code <= 32 || it.code == 127 || it == '\\' || it == '?' || it == '#' || it == '@' || it.code > 126 }) return null
        val uri = try { URI(s) } catch (_: Exception) { return null }
        if (!"https".equals(uri.scheme, ignoreCase = true)) return null
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: return null
        if (uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        if (uri.port == 0 || uri.port > 65535 || (uri.port < 0 && uri.rawAuthority?.endsWith(":") == true)) return null
        val path = uri.rawPath.orEmpty().trimEnd('/')
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return "https://${host.lowercase()}$port$path".takeIf { it.length <= MAX_LENGTH }
    }

    /**
     * Whether `tailscale logout` has to run before the next `tailscale up`: the server changed since the last
     * successful apply and the node is signed in (or waiting for approval) to the old one. A node that is
     * already logged out or never started just logs in to the new server.
     */
    fun logoutFirst(applied: String, wanted: String, backendState: String): Boolean =
        applied != wanted && backendState in SIGNED_IN

    private val SIGNED_IN = setOf("Running", "Starting", "NeedsMachineAuth")
}
