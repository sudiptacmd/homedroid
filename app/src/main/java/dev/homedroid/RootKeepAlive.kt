package dev.homedroid

import android.content.Context
import org.json.JSONObject

/** Placeholder until the feature "keep-alive" is built. */
object RootKeepAlive : RootFeature {
    override val id = "keep-alive"
    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject) = RootCore.Outcome.unsupported("Not available yet")
    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject) = RootCore.Outcome.OK
}
