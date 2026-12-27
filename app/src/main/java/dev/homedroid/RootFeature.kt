package dev.homedroid

import android.content.Context
import org.json.JSONObject

/**
 * One opt-in root feature. [Root] owns the switch, the saved settings and the root shell, and calls
 * these methods on its single worker thread, so a feature never races itself.
 *
 * Rules for every feature:
 * - [apply] is idempotent: [Root] calls it again after the server starts, after a reconcile and
 *   after settings change. Use a chain, file or marker of your own so a second call changes nothing.
 * - [revert] undoes everything [apply] did and is safe to call when nothing was applied.
 * - Build commands in a `*Core.kt` (no Android imports) with JUnit tests; quote with [RootCore.quote].
 * - [status] must not block: no root calls, no network. Return what was cached by the last apply.
 */
interface RootFeature {
    /** API and settings id: lower case, see [RootCore.validId]. */
    val id: String

    /** Undo the feature when the server stops (for example: release a held charger). Default: leave it applied. */
    val revertOnStop: Boolean get() = false

    /** Validates [posted] against [current] and returns the settings to save. Throw [RootCore.Invalid] to reject. */
    fun settings(posted: JSONObject, current: JSONObject): JSONObject = current

    fun apply(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome

    fun revert(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome

    /**
     * Called instead of [apply] while the feature is off, whenever root is available: finishes what a [revert] cut
     * short (by a reboot, say) left undone. Must be cheap when there is nothing to do. Never restarts anything.
     */
    fun settle(ctx: Context, shell: RootShell) {}

    /** Extra, cached fields for GET /api/root (for example detected hardware). Never blocks. */
    fun status(ctx: Context, settings: JSONObject): JSONObject = JSONObject()

    /**
     * POST /api/root/<id>/<action>: a one-off action such as a scan. Runs on the worker with root granted.
     * Return null for an unknown action.
     */
    fun action(ctx: Context, shell: RootShell, settings: JSONObject, action: String, body: JSONObject): RootCore.Outcome? = null
}
