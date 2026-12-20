package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/**
 * Standard ports (root): lets devices on the network use ports 80, 443 and 53 while Homedroid's own
 * servers stay unprivileged on their high ports. Pure settings, planning and command building for
 * [RootPorts]; nothing here touches Android or runs a command.
 *
 * The mapping lives in one chain of our own, [CHAIN], in the `nat` table (for IPv4 and IPv6), hooked
 * once from PREROUTING. Android's own chains (tetherctrl_*, oem_*) are never edited. A rule only
 * matches traffic addressed to the phone itself and coming from a private address, never from
 * loopback or Tailscale: Tailscale's own port 53 handling (tailscaled's local port map, see
 * Tailscale.kt) stays as it is, and traffic that the phone merely forwards (for the Wi-Fi repeater)
 * is left alone.
 */
object RootPortsCore {
    const val CHAIN = "HD_PORTS"
    const val HTTP = 80
    const val HTTPS = 443
    const val DNS = 53

    /**
     * The port Homedroid serves HTTPS on (see [HttpsGateway]), so traffic to port 443 can be
     * redirected to the dashboard's HTTPS listener. The server runs unprivileged on [HttpsGateway.PORT].
     */
    val HTTPS_LISTEN_PORT: Int? = HttpsGateway.PORT

    /**
     * Traffic arriving on these is never redirected: loopback, Tailscale (tailscaled maps its own 53), and the
     * interfaces Android forwards for (Wi-Fi Direct repeater groups, USB/Bluetooth tethering, hotspot), whose
     * clients' web and DNS traffic is meant for the internet, not for this phone. iptables allows one -i per
     * rule, so each gets a RETURN at the top of the chain.
     */
    val EXCLUDED_INTERFACES = listOf("lo", "tailscale0", "p2p+", "rndis+", "ncm+", "ap+", "swlan+", "bt-pan")
    /** Only private sources are redirected, so a public address can't reach 53 through the phone. */
    const val SOURCES_V4 = "10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16"
    const val SOURCES_V6 = "fc00::/7,fe80::/10"

    data class Settings(val http: Boolean, val https: Boolean, val dns: Boolean) {
        fun json(): JSONObject = JSONObject().put("http", http).put("https", https).put("dns", dns)
    }

    fun defaults() = Settings(http = true, https = HTTPS_LISTEN_PORT != null, dns = false)

    /** The saved settings; a missing or odd value falls back to its default. */
    fun parse(json: JSONObject): Settings {
        val d = defaults()
        return Settings(json.optBooleanOr("http", d.http), json.optBooleanOr("https", d.https), json.optBooleanOr("dns", d.dns))
    }

    private fun JSONObject.optBooleanOr(key: String, fallback: Boolean): Boolean = if (has(key) && opt(key) is Boolean) getBoolean(key) else fallback

    /**
     * Older installs saved https=false while Homedroid had no HTTPS listener (the checkbox was
     * disabled). Once the listener exists, turn 443 on once; null means nothing to migrate.
     */
    fun enableHttpsOnUpgrade(current: JSONObject): JSONObject? {
        val s = parse(current)
        return if (s.https) null else s.copy(https = true).json()
    }

    /** True when [maps] redirects port 443 to the dashboard's HTTPS listener. */
    fun mapsHttps(maps: List<Mapping>): Boolean = maps.any { it.proto == "tcp" && it.from == HTTPS && it.to == HTTPS_LISTEN_PORT }

    /** Validates a posted form over [current]: only booleans for http, https and dns; anything else is rejected. */
    fun validate(posted: JSONObject, current: JSONObject): JSONObject {
        val keys = posted.keys().asSequence().toList()
        for (k in keys) {
            if (k !in listOf("http", "https", "dns")) throw RootCore.Invalid("invalid", "Unknown setting \"${k.take(40)}\"")
            if (posted.opt(k) !is Boolean) throw RootCore.Invalid("invalid", "\"$k\" must be true or false")
        }
        val base = parse(current)
        return Settings(
            if (posted.has("http")) posted.getBoolean("http") else base.http,
            if (posted.has("https")) posted.getBoolean("https") else base.https,
            if (posted.has("dns")) posted.getBoolean("dns") else base.dns,
        ).json()
    }

    /** The ports Homedroid's servers listen on now; null where the service isn't there. */
    data class Targets(val web: Int?, val https: Int?, val dns: Int?)

    data class Mapping(val proto: String, val from: Int, val to: Int) {
        fun json(): JSONObject = JSONObject().put("proto", proto).put("from", from).put("to", to)
    }

    /** A wanted mapping that was left out; [key] is "http", "https" or "dns" and [reason] a short id the dashboard translates. */
    data class Skipped(val key: String, val reason: String) {
        fun json(): JSONObject = JSONObject().put("key", key).put("reason", reason)
    }

    data class Plan(val mappings: List<Mapping>, val skipped: List<Skipped>)

    fun plan(s: Settings, t: Targets): Plan {
        val maps = ArrayList<Mapping>()
        val skipped = ArrayList<Skipped>()
        if (s.http) { if (t.web != null) maps += Mapping("tcp", HTTP, t.web) else skipped += Skipped("http", "web_off") }
        if (s.https) { if (t.https != null) maps += Mapping("tcp", HTTPS, t.https) else skipped += Skipped("https", "no_https") }
        if (s.dns) {
            if (t.dns != null) { maps += Mapping("udp", DNS, t.dns); maps += Mapping("tcp", DNS, t.dns) }
            else skipped += Skipped("dns", "dns_off")
        }
        return Plan(maps, skipped)
    }

    /** The English line for the log and the failure text; the dashboard shows its own translation of [Skipped.reason]. */
    fun skippedText(skipped: List<Skipped>): String = skipped.joinToString("; ") {
        when (it.reason) {
            "web_off" -> "port 80: the web server is off"
            "no_https" -> "port 443: Homedroid has no HTTPS listener"
            "dns_off" -> "port 53: AdGuard Home isn't installed or is switched off"
            else -> "${it.key}: ${it.reason}"
        }
    }

    fun statusJson(plan: Plan?): JSONObject = JSONObject()
        .put("mappings", JSONArray((plan?.mappings ?: emptyList()).map { it.json() }))
        .put("skipped", JSONArray((plan?.skipped ?: emptyList()).map { it.json() }))
        .put("applied", plan != null && plan.mappings.isNotEmpty())

    // --- commands --------------------------------------------------------------------------------

    /** Never edit other chains: the only thing added to PREROUTING is one jump to [CHAIN]. */
    private fun family(bin: String, sources: String, maps: List<Mapping>): String {
        val returns = EXCLUDED_INTERFACES.joinToString("\n") { "\$t -A $CHAIN -i $it -j RETURN" }
        val rules = maps.joinToString("\n") {
            "\$t -A $CHAIN -s $sources \$L -p ${it.proto} --dport ${it.from} -j REDIRECT --to-ports ${it.to}"
        }
        return """
            |fam_${bin}() (
            |set -e
            |t="$bin -w -t nat"
            |${'$'}t -N $CHAIN 2>/dev/null || true
            |${'$'}t -F $CHAIN
            |# Only packets addressed to the phone are redirected, never ones it forwards. Kernels without xt_addrtype keep the interface exclusions only.
            |L=""
            |if ${'$'}t -A $CHAIN -m addrtype --dst-type LOCAL -j RETURN 2>/dev/null; then ${'$'}t -D $CHAIN -m addrtype --dst-type LOCAL -j RETURN; L="-m addrtype --dst-type LOCAL"; fi
            |$returns
            |$rules
            |${'$'}t -C PREROUTING -j $CHAIN 2>/dev/null || ${'$'}t -I PREROUTING 1 -j $CHAIN
            |)
        """.trimMargin()
    }

    /** The script that makes [maps] the active mapping: flushes and refills the chain, so running it twice changes nothing. */
    fun applyScript(maps: List<Mapping>): String =
        family("iptables", SOURCES_V4, maps) + "\n" +
            family("ip6tables", SOURCES_V6, maps) + "\n" +
            "fam_iptables\nr=\$?\n[ \"\$r\" = 0 ] || exit 1\nfam_ip6tables\n[ \$? = 0 ] || echo 'ip6tables: IPv6 NAT is not available, only IPv4 was mapped'\nexit 0\n"

    /** Lines `iptables -S HD_PORTS` prints for [count] mappings: the -N line, the RETURNs, and one rule per source range (iptables splits "-s a,b"). */
    fun checkLines(count: Int) = 1 + EXCLUDED_INTERFACES.size + count * SOURCES_V4.split(',').size

    /** Exits 0 only when the chain is hooked and holds exactly [count] mappings' rules, so apply can be skipped. */
    fun checkScript(count: Int): String =
        "t='iptables -w -t nat'\n[ \"\$(\$t -S $CHAIN 2>/dev/null | wc -l)\" = ${checkLines(count)} ] && \$t -C PREROUTING -j $CHAIN 2>/dev/null\n"

    /** Removes the jumps and the chains (both families). Safe when nothing was applied. */
    fun revertScript(): String = listOf("iptables", "ip6tables").joinToString("\n") { bin ->
        "t='$bin -w -t nat'\nwhile \$t -D PREROUTING -j $CHAIN 2>/dev/null; do :; done\n\$t -F $CHAIN 2>/dev/null\n\$t -X $CHAIN 2>/dev/null"
    } + "\nexit 0\n"
}
