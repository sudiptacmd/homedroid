package dev.homedroid

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Standard ports (root): REDIRECT rules from 80, 443 and 53 to the ports Homedroid's own servers
 * use. All the decisions and commands are in [RootPortsCore]; this reads what is running, runs the
 * scripts and caches what was applied. [Root.refresh] calls [apply] after every reconcile, which is
 * how the mappings follow config changes (web server off, AdGuard Home installed or switched off).
 */
object RootPorts : RootFeature {
    override val id = "ports"

    /** The plan in force on the phone, or null while nothing is applied (also after a restart of the app: the next apply re-checks). */
    @Volatile private var applied: RootPortsCore.Plan? = null
    /** What the last apply wanted, for the status (including what was skipped). */
    @Volatile private var shown: RootPortsCore.Plan? = null
    /** True while the installed rules send port 443 to Homedroid's HTTPS listener (for the dashboard's links). */
    @Volatile private var httpsMapped = false

    val httpsMappedNow: Boolean get() = httpsMapped

    override fun settings(posted: JSONObject, current: JSONObject): JSONObject = RootPortsCore.validate(posted, current)

    /** Where Homedroid's servers listen right now; reads files and settings only, no network. */
    private fun targets(ctx: Context): RootPortsCore.Targets {
        val cfg = Config(ctx)
        return RootPortsCore.Targets(
            web = if (cfg.webEnabled) cfg.webPort else null,
            https = RootPortsCore.HTTPS_LISTEN_PORT,
            dns = Tailscale.DNS_PORT.takeIf { adguardEnabled(ctx, cfg) },
        )
    }

    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val cfg = Config(ctx)
        val active = if (cfg.rootPortsHttpsMigrated) settings else {
            val next = RootPortsCore.enableHttpsOnUpgrade(settings)
            if (next != null) cfg.setRootFeatureSettings(id, next.toString())
            cfg.rootPortsHttpsMigrated = true
            next ?: settings
        }
        val plan = RootPortsCore.plan(RootPortsCore.parse(active), targets(ctx))
        shown = plan
        val skipped = if (plan.skipped.isEmpty()) null else RootCore.Outcome.unsupported(RootPortsCore.skippedText(plan.skipped))
        val before = applied
        if (before != null && before.mappings == plan.mappings) {
            // Nothing changed: one cheap check that the rules are still there (netd or a user may have flushed them).
            if (before.mappings.isEmpty() || shell.run(RootPortsCore.checkScript(before.mappings.size), RootCore.COMMAND_TIMEOUT_MS).ok) {
                applied = plan
                httpsMapped = RootPortsCore.mapsHttps(plan.mappings)
                return skipped ?: RootCore.Outcome.OK
            }
        }
        if (plan.mappings.isEmpty() && before == null) {
            // Never applied (or already cleaned up): make sure no chain of ours is left over from an earlier run.
            val r = shell.run(RootPortsCore.revertScript(), RootCore.COMMAND_TIMEOUT_MS)
            if (!r.ok) return RootCore.Outcome.of(r.code, r.output)
            applied = plan
            httpsMapped = false
            return skipped ?: RootCore.Outcome.OK
        }
        val r = shell.run(if (plan.mappings.isEmpty()) RootPortsCore.revertScript() else RootPortsCore.applyScript(plan.mappings), RootCore.COMMAND_TIMEOUT_MS)
        if (!r.ok) { applied = null; httpsMapped = false; return RootCore.Outcome.of(r.code, r.output) }
        applied = plan
        httpsMapped = RootPortsCore.mapsHttps(plan.mappings)
        return skipped ?: RootCore.Outcome.OK
    }

    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val r = shell.run(RootPortsCore.revertScript(), RootCore.COMMAND_TIMEOUT_MS)
        applied = null; shown = null; httpsMapped = false
        return if (r.ok) RootCore.Outcome.OK else RootCore.Outcome.of(r.code, r.output)
    }

    override fun status(ctx: Context, settings: JSONObject): JSONObject =
        RootPortsCore.statusJson(shown).put("https", RootPortsCore.HTTPS_LISTEN_PORT != null)

    /** AdGuard Home is installed and not switched off, so something listens on [Tailscale.DNS_PORT]. */
    fun adguardEnabled(ctx: Context, cfg: Config = Config(ctx)): Boolean =
        File(ctx.filesDir, "apps/adguard").exists() && !cfg.isDisabled("adguard")
}
