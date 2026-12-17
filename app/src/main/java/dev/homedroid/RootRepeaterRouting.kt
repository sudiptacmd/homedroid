package dev.homedroid

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Repeater without a proxy (root): routes the Wi-Fi repeater's clients through the phone (forwarding,
 * NAT, policy routing, DNS) instead of making them use the proxy. The commands and the parsing of
 * `ip rule` / `ip route` are in [RootRepeaterRoutingCore]. The group's interface name is dynamic, so
 * [WifiRepeater] calls [Root.refresh] when the group comes up or goes down, and apply waits (and does
 * nothing) while there is no group.
 */
object RootRepeaterRouting : RootFeature {
    override val id = "repeater-routing"

    /** What is in force on the phone, or null while nothing is. */
    @Volatile private var applied: RootRepeaterRoutingCore.Plan? = null
    @Volatile private var shown: JSONObject = RootRepeaterRoutingCore.statusJson("waiting", null)

    /** Exists while this feature is the one that switched IPv4 forwarding on, so revert only turns off what it turned on. */
    private fun marker(ctx: Context) = File(ctx.filesDir, "root-repeater-forwarding").path

    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val group = WifiRepeater.get(ctx).groupInterface()
        if (group == null) {
            // No group (the repeater is off, starting or has failed): nothing to route. Clean up if a group went away.
            if (applied != null) { val r = shell.run(RootRepeaterRoutingCore.revertScript(marker(ctx)), RootCore.COMMAND_TIMEOUT_MS); if (r.ok) applied = null }
            shown = RootRepeaterRoutingCore.statusJson("waiting", null)
            return RootCore.Outcome.OK
        }
        val (iface, address) = group
        val probeRun = shell.run(RootRepeaterRoutingCore.probeScript(), RootCore.COMMAND_TIMEOUT_MS)
        if (!probeRun.ok) return RootCore.Outcome.of(probeRun.code, probeRun.output)
        val probe = RootRepeaterRoutingCore.parseProbe(probeRun.output)
        val up = RootRepeaterRoutingCore.upstream(probe.routes, probe.rules, iface)
        if (up == null) {
            shown = RootRepeaterRoutingCore.statusJson("no_upstream", null)
            return RootCore.Outcome.failed("The phone has no network to route through (is its Wi-Fi connected?)")
        }
        val dns = RootRepeaterRoutingCore.dnsTarget(RootPorts.adguardEnabled(ctx), address, up, probe.dns)
        val plan = RootRepeaterRoutingCore.plan(iface, address, up, dns, Config(ctx).repeaterAllowLan)
            ?: return RootCore.Outcome.failed("The Wi-Fi network has an unexpected address: $address")
        if (plan == applied && probe.rulesInPlace && probe.forwarding == true) {
            shown = RootRepeaterRoutingCore.statusJson("routing", plan)
            return RootCore.Outcome.OK
        }
        val r = shell.run(RootRepeaterRoutingCore.applyScript(plan, marker(ctx)), RootCore.COMMAND_TIMEOUT_MS)
        if (!r.ok) { applied = null; return RootCore.Outcome.of(r.code, r.output) }
        applied = plan
        shown = RootRepeaterRoutingCore.statusJson("routing", plan)
        return RootCore.Outcome.OK
    }

    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val r = shell.run(RootRepeaterRoutingCore.revertScript(marker(ctx)), RootCore.COMMAND_TIMEOUT_MS)
        applied = null
        shown = RootRepeaterRoutingCore.statusJson("waiting", null)
        return if (r.ok) RootCore.Outcome.OK else RootCore.Outcome.of(r.code, r.output)
    }

    override fun status(ctx: Context, settings: JSONObject): JSONObject = JSONObject(shown.toString())
}
