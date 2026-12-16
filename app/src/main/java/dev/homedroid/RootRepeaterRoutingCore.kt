package dev.homedroid

import org.json.JSONObject

/**
 * Repeater without a proxy (root): the Wi-Fi Direct group's clients are routed through the phone like
 * a router would, instead of using the HTTP/SOCKS proxy. Pure parsing and command building for
 * [RootRepeaterRouting]; nothing here touches Android or runs a command.
 *
 * What it sets up for group interface G (p2p-*, the phone is 192.168.49.1) and upstream interface U
 * (the phone's Wi-Fi, usually wlan0):
 * - IPv4 forwarding on (and remembered, so only a switch we flipped is flipped back);
 * - nat POSTROUTING: MASQUERADE the group's subnet out of U (chain [POST_CHAIN]);
 * - filter FORWARD: ACCEPT G -> U and replies U -> G (chain [FWD_CHAIN], inserted first so it comes
 *   before Android's tetherctrl_FORWARD and friends); the home network is blocked unless the repeater's
 *   "reach the home network" setting is on, like the proxy does;
 * - policy routing: Android keeps one routing table per network and only looks them up by socket mark
 *   or by the packet's interface, so forwarded packets from G need `ip rule iif G lookup <U's table>`,
 *   and packets for the group's subnet need `lookup main` (where Android puts the group's route);
 * - nat PREROUTING: the clients' DNS (they get 192.168.49.1 from DHCP) goes to the phone's upstream
 *   DNS, or to AdGuard Home on this phone when it runs (chain [PRE_CHAIN]).
 */
object RootRepeaterRoutingCore {
    const val PRE_CHAIN = "HD_RPT_PRE"
    const val POST_CHAIN = "HD_RPT_POST"
    const val FWD_CHAIN = "HD_RPT_FWD"
    /** `ip rule` priorities of ours: after Android's fwmark rules (10000), before its per-network ones (16000+). */
    const val RULE_UPSTREAM = 12970
    const val RULE_SUBNET = 12971
    const val FORWARD_FILE = "/proc/sys/net/ipv4/ip_forward"
    const val ADGUARD_PORT = 1053

    private val IFACE = Regex("[A-Za-z0-9_.:-]{1,15}")
    private val TABLE = Regex("[A-Za-z0-9_.-]{1,32}")
    private val IPV4 = Regex("""(25[0-5]|2[0-4]\d|1?\d?\d)(\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}""")
    /** Interfaces that are never the way out: loopback, dummy, VPNs, the p2p group itself, tunnels, VoWiFi. */
    private val NOT_UPSTREAM = Regex("""^(lo|dummy\d*|p2p.*|.*-p2p-.*|tun\d*|tailscale\d*|ip6tnl\d*|ip_vti\d*|ip6_vti\d*|sit\d*|epdg\d*|umts_dm\d*)$""")

    fun validInterface(name: String) = IFACE.matches(name)
    fun validAddress(a: String) = IPV4.matches(a)

    /** What the phone showed: its routing rules and routes, forwarding switch and DNS properties. */
    class Probe(val rules: String, val routes: String, val forwarding: Boolean?, val dns: List<String>, val rulesInPlace: Boolean)

    /** The commands of [probeScript] print these markers; [parseProbe] splits the output at them. */
    fun probeScript(): String = """
        |echo @@rule; ip -4 rule
        |echo @@route; ip -4 route show table all
        |echo @@forward; cat $FORWARD_FILE
        |echo @@dns; for i in 1 2 3 4; do getprop net.dns${'$'}i; done
        |echo @@check
        |if iptables -w -t nat -C PREROUTING -j $PRE_CHAIN 2>/dev/null && iptables -w -t nat -C POSTROUTING -j $POST_CHAIN 2>/dev/null && iptables -w -C FORWARD -j $FWD_CHAIN 2>/dev/null && ip -4 rule | grep -q '^$RULE_UPSTREAM:'; then echo ok; else echo missing; fi
        |echo @@end
    """.trimMargin() + "\n"

    fun parseProbe(output: String): Probe {
        val sections = HashMap<String, StringBuilder>()
        var cur: StringBuilder? = null
        for (line in output.lines()) {
            if (line.startsWith("@@")) { cur = if (line == "@@end") null else StringBuilder().also { sections[line.substring(2).trim()] = it }; continue }
            cur?.append(line)?.append('\n')
        }
        val get = { k: String -> sections[k]?.toString().orEmpty() }
        val forwarding = when (get("forward").trim()) { "1" -> true; "0" -> false; else -> null }
        val dns = get("dns").lines().map { it.trim() }.filter { validAddress(it) && it != "0.0.0.0" }
        return Probe(get("rule"), get("route"), forwarding, dns, get("check").trim() == "ok")
    }

    /** The network a packet leaves through: its interface, the routing table holding its default route, and the gateway if there is one. */
    data class Upstream(val iface: String, val table: String, val gateway: String?)

    private fun rank(iface: String) = when {
        Regex("wlan\\d+").matches(iface) -> 0
        Regex("(eth|en)\\d+").matches(iface) -> 1
        else -> 2
    }

    /** The IPv4 default routes of `ip -4 route show table all`, in order: (interface, table, gateway). */
    fun defaultRoutes(routes: String): List<Upstream> = routes.lines().mapNotNull { line ->
        val t = line.trim().split(Regex("\\s+"))
        if (t.firstOrNull() != "default" || "error" in t) return@mapNotNull null
        val dev = t.getOrNull(t.indexOf("dev") + 1).takeIf { "dev" in t } ?: return@mapNotNull null
        val table = t.getOrNull(t.indexOf("table") + 1).takeIf { "table" in t } ?: "main"
        val via = t.getOrNull(t.indexOf("via") + 1).takeIf { "via" in t && validAddress(t.getOrNull(t.indexOf("via") + 1).orEmpty()) }
        Upstream(dev, table, via)
    }

    /** The table `ip rule` sends traffic leaving through [iface] to, from rules like `17000: from all iif lo oif wlan0 lookup wlan0`. */
    fun tableFromRules(rules: String, iface: String): String? = rules.lines().firstNotNullOfOrNull { line ->
        val t = line.trim().split(Regex("\\s+"))
        val at = t.indexOf("oif")
        if (at < 0 || t.getOrNull(at + 1) != iface || "uidrange" in t || "lookup" !in t) null
        else t.getOrNull(t.indexOf("lookup") + 1)
    }

    /**
     * The way out for the group: the phone's Wi-Fi when it has a default route, else any other network that has one
     * (mobile data). [group] and VPN/dummy interfaces never count. Null when the phone has no network.
     */
    fun upstream(routes: String, rules: String, group: String): Upstream? {
        val best = defaultRoutes(routes)
            .filter { it.iface != group && !NOT_UPSTREAM.matches(it.iface) && validInterface(it.iface) }
            .sortedBy { rank(it.iface) }.firstOrNull() ?: return null
        val table = if (best.table == "main") tableFromRules(rules, best.iface) ?: "main" else best.table
        return if (TABLE.matches(table)) best.copy(table = table) else null
    }

    /** Where the clients' DNS goes: [address] with [port] (null: keep port 53). */
    data class Dns(val address: String, val port: Int?) {
        val target get() = if (port == null) address else "$address:$port"
    }

    /** AdGuard Home on this phone if it runs; else the upstream's gateway (the router, which handed out the DNS on DHCP); else the phone's own DNS properties. */
    fun dnsTarget(adguard: Boolean, groupAddress: String, upstream: Upstream, props: List<String>): Dns? = when {
        adguard -> Dns(groupAddress, ADGUARD_PORT)
        upstream.gateway != null -> Dns(upstream.gateway, null)
        props.isNotEmpty() -> Dns(props.first(), null)
        else -> null
    }

    /** The group's /24 from the address of its owner ("192.168.49.1" -> "192.168.49.0/24"); null if it isn't an IPv4 address. */
    fun subnetOf(address: String): String? = if (validAddress(address)) address.substringBeforeLast('.') + ".0/24" else null

    data class Plan(val group: String, val address: String, val subnet: String, val upstream: Upstream, val dns: Dns?, val allowLan: Boolean)

    /**
     * Null when the group isn't usable (no valid name or address); [upstream] null is handled by the caller as "no network".
     */
    fun plan(group: String, address: String, upstream: Upstream, dns: Dns?, allowLan: Boolean): Plan? {
        val subnet = subnetOf(address) ?: return null
        if (!validInterface(group) || !validInterface(upstream.iface)) return null
        return Plan(group, address, subnet, upstream, dns, allowLan)
    }

    private val PRIVATE_V4 = "10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16,100.64.0.0/10"

    /**
     * Creates the marker without ever following a link: the marker sits in the app's files, so anything running as the
     * app could replace it with a symlink, and a plain `: > file` as root would then truncate the link's target.
     * The link is removed first and the file made with O_EXCL (noclobber), which refuses to open through a link.
     */
    fun markerCreate(markerFile: String): String { val m = RootCore.quote(markerFile); return "rm -f $m; ( set -C; : > $m )" }

    /** Sets everything up for [p]. [markerFile] records that this run switched forwarding on. Running it again changes nothing. */
    fun applyScript(p: Plan, markerFile: String): String {
        val g = RootCore.quote(p.group); val u = RootCore.quote(p.upstream.iface)
        val dnsRules = p.dns?.let { d ->
            listOf("udp", "tcp").joinToString("\n") { proto ->
                "iptables -w -t nat -A $PRE_CHAIN -i $g -d ${p.address} -p $proto --dport 53 -j DNAT --to-destination ${d.target}"
            }
        }.orEmpty()
        val dnsAccept = p.dns?.takeIf { !it.address.startsWith(p.subnet.substringBeforeLast('.')) }?.let { d ->
            listOf("udp", "tcp").joinToString("\n") { proto ->
                "iptables -w -A $FWD_CHAIN -i $g -d ${d.address} -p $proto --dport ${d.port ?: 53} -j ACCEPT"
            }
        }.orEmpty()
        val block = if (p.allowLan) "" else "iptables -w -A $FWD_CHAIN -i $g -d $PRIVATE_V4 -j DROP"
        return """
            |set -e
            |if [ "${'$'}(cat $FORWARD_FILE)" != 1 ]; then echo 1 > $FORWARD_FILE; ${markerCreate(markerFile)}; fi
            |for c in "nat $PRE_CHAIN" "nat $POST_CHAIN" "filter $FWD_CHAIN"; do
            |  set -- ${'$'}c
            |  iptables -w -t ${'$'}1 -N ${'$'}2 2>/dev/null || true
            |  iptables -w -t ${'$'}1 -F ${'$'}2
            |done
            |$dnsRules
            |iptables -w -t nat -A $POST_CHAIN -s ${p.subnet} -o $u -j MASQUERADE
            |$dnsAccept
            |$block
            |iptables -w -A $FWD_CHAIN -i $g -o $u -j ACCEPT
            |iptables -w -A $FWD_CHAIN -i $u -o $g -m state --state ESTABLISHED,RELATED -j ACCEPT
            |iptables -w -t nat -C PREROUTING -j $PRE_CHAIN 2>/dev/null || iptables -w -t nat -I PREROUTING 1 -j $PRE_CHAIN
            |iptables -w -t nat -C POSTROUTING -j $POST_CHAIN 2>/dev/null || iptables -w -t nat -I POSTROUTING 1 -j $POST_CHAIN
            |iptables -w -C FORWARD -j $FWD_CHAIN 2>/dev/null || iptables -w -I FORWARD 1 -j $FWD_CHAIN
            |while ip rule del pref $RULE_UPSTREAM 2>/dev/null; do :; done
            |while ip rule del pref $RULE_SUBNET 2>/dev/null; do :; done
            |ip rule add pref $RULE_UPSTREAM iif $g lookup ${p.upstream.table}
            |ip rule add pref $RULE_SUBNET to ${p.subnet} lookup main
        """.trimMargin().lines().filter { it.isNotBlank() }.joinToString("\n") + "\n"
    }

    /** Undoes everything: the jumps and chains, our `ip rule`s, and forwarding if [markerFile] says this feature switched it on. */
    fun revertScript(markerFile: String): String = """
        |for h in "nat PREROUTING $PRE_CHAIN" "nat POSTROUTING $POST_CHAIN" "filter FORWARD $FWD_CHAIN"; do
        |  set -- ${'$'}h
        |  while iptables -w -t ${'$'}1 -D ${'$'}2 -j ${'$'}3 2>/dev/null; do :; done
        |  iptables -w -t ${'$'}1 -F ${'$'}3 2>/dev/null
        |  iptables -w -t ${'$'}1 -X ${'$'}3 2>/dev/null
        |done
        |while ip rule del pref $RULE_UPSTREAM 2>/dev/null; do :; done
        |while ip rule del pref $RULE_SUBNET 2>/dev/null; do :; done
        |if [ -e ${RootCore.quote(markerFile)} ]; then echo 0 > $FORWARD_FILE; rm -f ${RootCore.quote(markerFile)}; fi
        |exit 0
    """.trimMargin() + "\n"

    fun statusJson(state: String, plan: Plan?): JSONObject = JSONObject().put("state", state).apply {
        if (plan != null) put("group", plan.group).put("address", plan.address).put("upstream", plan.upstream.iface)
            .put("dns", plan.dns?.target ?: JSONObject.NULL).put("allowLan", plan.allowLan)
    }
}
