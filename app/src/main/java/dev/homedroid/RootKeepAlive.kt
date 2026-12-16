package dev.homedroid

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File

/**
 * "Keep modules alive": stops Android killing Homedroid's child processes and the app in the
 * background. The values found before the first apply are kept in [RootKeepAliveCore.STATE_FILE]
 * (in the app's files, not in the feature settings) and [revert] puts exactly those back.
 */
object RootKeepAlive : RootFeature {
    override val id = "keep-alive"
    @Volatile private var appliedAt = 0L

    private fun stateFile(ctx: Context) = File(ctx.filesDir, RootKeepAliveCore.STATE_FILE)
    private fun saved(ctx: Context) = RootKeepAliveCore.Snapshot.fromJson(stateFile(ctx).takeIf { it.isFile }?.readText() ?: "")

    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val pkg = ctx.packageName
        if (!RootKeepAliveCore.validPackage(pkg)) return RootCore.Outcome.failed("Unexpected package name")
        val sdk = Build.VERSION.SDK_INT
        if (saved(ctx) == null) {
            val snap = shell.run(RootKeepAliveCore.snapshotScript(sdk, pkg), RootCore.COMMAND_TIMEOUT_MS)
            if (!snap.ok) return snap.outcome
            stateFile(ctx).writeText(RootKeepAliveCore.parseSnapshot(snap.output).json().toString())
        }
        val r = shell.run(RootKeepAliveCore.applyScript(sdk, pkg), RootCore.COMMAND_TIMEOUT_MS)
        if (r.code == RootCore.TIMEOUT_CODE || r.code == RootCore.NO_SHELL_CODE) return r.outcome
        val failed = RootKeepAliveCore.failedSteps(r.output)
        if (failed.isNotEmpty()) return RootCore.Outcome.failed("Could not set: ${failed.joinToString(", ")}")
        appliedAt = System.currentTimeMillis()
        return RootCore.Outcome.OK
    }

    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val snap = saved(ctx)
        if (snap == null) { stateFile(ctx).delete(); appliedAt = 0; return RootCore.Outcome.OK }
        val r = shell.run(RootKeepAliveCore.revertScript(Build.VERSION.SDK_INT, ctx.packageName, snap), RootCore.COMMAND_TIMEOUT_MS)
        if (r.code == RootCore.TIMEOUT_CODE || r.code == RootCore.NO_SHELL_CODE) return r.outcome
        val failed = RootKeepAliveCore.failedSteps(r.output)
        if (failed.isNotEmpty()) return RootCore.Outcome.failed("Could not restore: ${failed.joinToString(", ")}")
        stateFile(ctx).delete(); appliedAt = 0
        return RootCore.Outcome.OK
    }

    override fun status(ctx: Context, settings: JSONObject): JSONObject = JSONObject()
        .put("applied", appliedAt > 0)
        .put("time", appliedAt / 1000)
        .put("package", ctx.packageName)
        .put("sdk", Build.VERSION.SDK_INT)
        .put("phantom", RootKeepAliveCore.hasPhantomLimit(Build.VERSION.SDK_INT))
}
