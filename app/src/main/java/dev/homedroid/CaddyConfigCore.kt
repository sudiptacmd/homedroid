package dev.homedroid

/** Caddy's default `localhost:2019` admin address depends on hostname resolution. */
object CaddyConfigCore {
    private const val ADMIN_ADDRESS = "127.0.0.1:2019"

    // Older Caddyfiles can inherit this default without changing the file.
    val ENV = mapOf("CADDY_ADMIN" to ADMIN_ADDRESS)

    val DEFAULT = """
        |{
        |	# Keep the admin API on IPv4 loopback; Android may not resolve `localhost`.
        |	admin $ADMIN_ADDRESS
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
