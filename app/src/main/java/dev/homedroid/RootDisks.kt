package dev.homedroid

import android.content.Context
import org.json.JSONObject

/** Placeholder until the feature "disks" is built. */
object RootDisks : RootFeature {
    override val id = "disks"
    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject) = RootCore.Outcome.unsupported("Not available yet")
    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject) = RootCore.Outcome.OK
}
