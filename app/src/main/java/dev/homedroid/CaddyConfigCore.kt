package dev.homedroid

/**
 * Caddy's admin API can replace the whole running config (`POST /load`), so it must not be
 * reachable over TCP: tailscaled forwards tailnet connections to 127.0.0.1 on the same port and
 * any Android app can connect to loopback. It listens on a Unix socket inside Homedroid's private
 * storage instead, which only this app's uid can open.
 */
object CaddyConfigCore {
    /** Pre-socket default; older Caddyfiles still carry it as an explicit `admin` line. */
    private val LEGACY_ADMIN = Regex("""(?m)^([ \t]*)admin[ \t]+(?:127\.0\.0\.1|localhost):2019[ \t]*$""")

    /** Caddy's network-address form of a Unix socket, owner-only. */
    fun adminAddress(socketPath: String) = "unix/$socketPath|0600"

    /** The `--address` for `caddy reload`: the plain `unix/<path>` form. */
    fun cliAddress(socketPath: String) = "unix/$socketPath"

    /** Environment for caddy processes; the default admin address for configs without an `admin` line. */
    fun env(socketPath: String) = mapOf("CADDY_ADMIN" to adminAddress(socketPath))

    /** Shell prologue run before `caddy run`: private socket dir, and no stale socket from a crash. */
    const val PREPARE_SOCKET =
        "case \"\$1\" in */*) d=\"\${1%/*}\";; *) d=.;; esac; mkdir -p \"\$d\" && chmod 700 \"\$d\" && rm -f \"\$1\" || exit 1; shift; exec \"\$@\""

    /** [caddy] wrapped so the socket directory exists and no stale socket is left behind. */
    fun launch(socketPath: String, caddy: List<String>) =
        listOf("/system/bin/sh", "-c", PREPARE_SOCKET, "sh", socketPath) + caddy

    /** [caddyfile] with a legacy TCP `admin` line pointed at the socket, or null if there is none. */
    fun migrate(caddyfile: String, socketPath: String): String? {
        if (!LEGACY_ADMIN.containsMatchIn(caddyfile)) return null
        return LEGACY_ADMIN.replace(caddyfile) { "${it.groupValues[1]}admin ${adminAddress(socketPath)}" }
    }

    fun default(socketPath: String) = """
        |{
        |	# Unix socket in private app storage; never a TCP port (see CaddyConfigCore).
        |	admin ${adminAddress(socketPath)}
        |	# Ports < 1024 need root and public TLS is terminated by the Cloudflare tunnel.
        |	auto_https off
        |}
        |
        |:8080 {
        |	root * {${'$'}HOME}/www
        |	encode gzip
        |	file_server
        |}
    """.trimMargin() + "\n"
}
