package dev.homedroid

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Who a loopback connection really is. Tailscale (userspace) forwards every inbound tailnet
 * connection, Serve/Funnel, Caddy and cloudflared all connect from 127.0.0.1, and so does any
 * app on the phone, so "the peer is loopback" says nothing about trust and headers such as
 * Cf-Connecting-Ip are attacker-controlled there. Only the phone's own control panel (the
 * in-app WebView) is trusted: it holds a per-process secret cookie that nothing remote can know.
 */
object LoopbackTrustCore {
    const val PANEL_COOKIE = "homedroid_panel"

    /** Random per app process; the panel is handed a fresh one every time it connects. */
    val panelSecret: String by lazy { ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) } }

    fun isLoopback(remote: String): Boolean = FirewallCore.parseIp(remote)?.let(FirewallCore::loopback) == true

    /** True for a loopback connection that presents [secret] in [cookie] (constant-time compare). */
    fun isPanel(remote: String, cookie: String?, secret: String = panelSecret): Boolean =
        cookie != null && isLoopback(remote) &&
            MessageDigest.isEqual(cookie.toByteArray(Charsets.UTF_8), secret.toByteArray(Charsets.UTF_8))

    /**
     * The key for per-client rate limits and logs. The panel has its own, so remote loopback
     * traffic can't lock it out. For other loopback peers (tunnel, tailnet, local apps) a valid
     * Cf-Connecting-Ip value only splits them into "cf:<ip>" buckets, so one visitor's failed
     * logins don't lock out every other tunnel user. It is forgeable, so it never decides
     * anything else: the firewall uses the socket address, and rotating it only escapes the
     * per-client bucket, still bounded by the account-wide cap in [AuthSecurity] (and the
     * per-code cap of desktop pairing).
     */
    fun clientKey(remote: String, panel: Boolean, cfConnectingIp: String? = null): String {
        if (panel) return "panel"
        if (!isLoopback(remote)) return remote
        val ip = cfConnectingIp?.trim()?.let(FirewallCore::parseIp) ?: return remote
        return "cf:" + FirewallCore.format(ip)
    }

    fun panelCookie(secret: String = panelSecret) = "$PANEL_COOKIE=$secret; Path=/; HttpOnly; SameSite=Strict"
}
