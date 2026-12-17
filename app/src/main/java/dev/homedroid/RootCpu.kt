package dev.homedroid

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * "CPU power profile": sets the cpufreq governor of every CPU policy that offers the chosen one.
 * The governors found before the first change are kept in [RootCpuCore.STATE_FILE] so [revert]
 * restores them. Many phones offer a single governor; then the feature reports `unsupported`.
 */
object RootCpu : RootFeature {
    override val id = "cpu"
    @Volatile private var policies: List<RootCpuCore.Policy> = emptyList()
    @Volatile private var scannedAt = 0L
    @Volatile private var applied = ""

    override fun settings(posted: JSONObject, current: JSONObject): JSONObject = RootCpuCore.parseSettings(posted, current)

    private fun stateFile(ctx: Context) = File(ctx.filesDir, RootCpuCore.STATE_FILE)

    private fun scan(shell: RootShell): RootCore.Outcome? {
        val r = shell.run(RootCpuCore.scanScript(), RootCore.COMMAND_TIMEOUT_MS)
        if (r.code == RootCore.TIMEOUT_CODE || r.code == RootCore.NO_SHELL_CODE) return r.outcome
        policies = RootCpuCore.parseScan(r.output); scannedAt = System.currentTimeMillis()
        return null
    }

    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        scan(shell)?.let { return it }
        val governor = settings.optString("governor", "")
        if (governor.isEmpty()) { applied = ""; return RootCore.Outcome.OK }
        if (!RootCpuCore.validGovernor(governor)) return RootCore.Outcome.failed("Invalid governor name")
        val targets = RootCpuCore.offering(policies, governor)
        if (targets.isEmpty()) {
            applied = ""
            val offered = RootCpuCore.governors(policies)
            return RootCore.Outcome.unsupported("This phone doesn't offer \"$governor\"" + if (offered.isEmpty()) "" else " (available: ${offered.joinToString(", ")})")
        }
        val file = stateFile(ctx)
        val prev = RootCpuCore.mergePrevious(RootCpuCore.parsePrevious(file.takeIf { it.isFile }?.readText() ?: ""), targets)
        file.writeText(RootCpuCore.previousJson(prev))
        val r = shell.run(RootCpuCore.writeScript(targets.map { it.name }, governor), RootCore.COMMAND_TIMEOUT_MS)
        if (r.code == RootCore.TIMEOUT_CODE || r.code == RootCore.NO_SHELL_CODE) return r.outcome
        val failed = RootCpuCore.failedPolicies(r.output)
        if (failed.isNotEmpty()) return RootCore.Outcome.failed("The kernel refused \"$governor\" on ${failed.joinToString(", ")}")
        applied = governor
        scan(shell)
        return RootCore.Outcome.OK
    }

    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val file = stateFile(ctx)
        val prev = RootCpuCore.parsePrevious(file.takeIf { it.isFile }?.readText() ?: "")
        applied = ""
        if (prev.isEmpty()) { file.delete(); return RootCore.Outcome.OK }
        val failed = ArrayList<String>()
        for ((name, governor) in prev) {
            val r = shell.run(RootCpuCore.writeScript(listOf(name), governor), RootCore.COMMAND_TIMEOUT_MS)
            if (r.code == RootCore.TIMEOUT_CODE || r.code == RootCore.NO_SHELL_CODE) return r.outcome
            failed += RootCpuCore.failedPolicies(r.output)
        }
        scan(shell)
        if (failed.isNotEmpty()) return RootCore.Outcome.failed("Could not restore ${failed.joinToString(", ")}")
        file.delete()
        return RootCore.Outcome.OK
    }

    override fun status(ctx: Context, settings: JSONObject): JSONObject = RootCpuCore.statusJson(policies, scannedAt, applied)

    override fun action(ctx: Context, shell: RootShell, settings: JSONObject, action: String, body: JSONObject): RootCore.Outcome? = when (action) {
        "scan" -> scan(shell) ?: if (policies.isEmpty()) RootCore.Outcome.unsupported("No CPU frequency policies found") else RootCore.Outcome.OK
        else -> null
    }
}
