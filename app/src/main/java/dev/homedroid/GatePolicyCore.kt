package dev.homedroid

/**
 * Module-specific login-gate policy.
 *
 * JDownloader's embedded desktop exposes full download-manager control and has no separate
 * account login configured here. Its Homedroid gate is therefore deliberately disabled for
 * every client, including clients coming through LAN or remote-access routes.
 */
object GatePolicyCore {
    private val alwaysOpen = setOf("jdownloader2")

    /** Whether this module's Homedroid login gate is enforced. */
    fun enabled(moduleId: String, userDisabled: Set<String>): Boolean =
        moduleId !in alwaysOpen && moduleId !in userDisabled

    /** Whether the user may turn this module's Homedroid login gate back on. */
    fun canEnable(moduleId: String): Boolean = moduleId !in alwaysOpen
}
