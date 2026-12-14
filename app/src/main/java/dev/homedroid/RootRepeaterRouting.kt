package dev.homedroid

import android.content.Context
import org.json.JSONObject

/** Placeholder until the feature "repeater-routing" is built. */
object RootRepeaterRouting : RootFeature {
    override val id = "repeater-routing"
    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject) = RootCore.Outcome.unsupported("Not available yet")
    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject) = RootCore.Outcome.OK
}
