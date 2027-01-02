package dev.homedroid

import java.net.InetAddress

/**
 * Spots another VPN app (usually the official Tailscale app) holding a tailnet address on the
 * same phone (issue #206). Homedroid's own tailscaled runs in userspace mode and has no kernel
 * interface, so any tailnet address Android reports on a network interface that is not one of
 * tailscaled's own addresses belongs to someone else, and people testing against that address
 * wonder why Homedroid's services don't answer. Pure logic: no Android imports, no I/O.
 */
object TailscaleConflictCore {
    /** A foreign tailnet [address]; [ownLoggedIn] says whether Homedroid's tailscaled has an address of its own. */
    data class Conflict(val address: String, val ownLoggedIn: Boolean) {
        /** Which dashboard message to show. */
        val messageKey: String get() = if (ownLoggedIn) "conflictLoggedIn" else "conflictLoggedOut"
    }

    /** True for 100.64.0.0/10 (CGNAT range Tailscale uses) and fd7a:115c:a1e0::/48. */
    fun isTailnetAddress(bytes: ByteArray): Boolean = when (bytes.size) {
        4 -> (bytes[0].toInt() and 0xFF) == 100 && (bytes[1].toInt() and 0xC0) == 0x40
        16 -> bytes[0] == 0xFD.toByte() && bytes[1] == 0x7A.toByte() && bytes[2] == 0x11.toByte() &&
            bytes[3] == 0x5C.toByte() && bytes[4] == 0xA1.toByte() && bytes[5] == 0xE0.toByte()
        else -> false
    }

    /** Same for an IP literal; false for a host name. */
    fun isTailnetAddress(text: String): Boolean = literal(text)?.let(::isTailnetAddress) ?: false

    /** Parses an IP literal (never a host name, so no DNS lookup); null if it isn't one. */
    private fun literal(text: String): ByteArray? {
        val t = text.trim().substringBefore('%').removePrefix("[").removeSuffix("]")
        if (t.isEmpty() || !t.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == '.' || it == ':' }) return null
        return try { InetAddress.getByName(t).address } catch (_: Exception) { null }
    }

    /**
     * [deviceAddresses] are the addresses of the phone's network interfaces; [ownAddresses] are
     * the tailnet IPs Homedroid's tailscaled reports (empty while logged out). Returns null when
     * no foreign tailnet address exists. IPv4 is preferred for display.
     */
    fun detect(deviceAddresses: List<String>, ownAddresses: List<String>): Conflict? {
        val own = ownAddresses.mapNotNull(::literal).map { it.toList() }.toSet()
        val foreign = deviceAddresses.mapNotNull { text ->
            literal(text)?.takeIf { it.toList() !in own && isTailnetAddress(it) }?.let { text.trim().substringBefore('%') to it }
        }
        val pick = foreign.firstOrNull { it.second.size == 4 } ?: foreign.firstOrNull() ?: return null
        return Conflict(pick.first, own.isNotEmpty())
    }
}
