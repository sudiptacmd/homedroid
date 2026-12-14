package dev.homedroid

import android.content.Context
import org.json.JSONObject

/** Placeholder until the feature "ports" is built. */
object RootPorts : RootFeature {
    override val id = "ports"
    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject) = RootCore.Outcome.unsupported("Not available yet")
    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject) = RootCore.Outcome.OK
}
