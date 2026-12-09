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
     * The key for rate limits and logs: the socket's address. Headers naming another address are
     * ignored. The panel has its own key so remote loopback traffic (the tunnel) can't lock it out.
     */
    fun clientKey(remote: String, panel: Boolean): String = if (panel) "panel" else remote

    fun panelCookie(secret: String = panelSecret) = "$PANEL_COOKIE=$secret; Path=/; HttpOnly; SameSite=Strict"
}
