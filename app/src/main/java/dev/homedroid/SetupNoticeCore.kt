package dev.homedroid

import java.io.File

/**
 * The "finish setup now" notice of apps whose first-run wizard makes the first visitor the
 * administrator (`"setupNotice": true` in apps.json). It shows on the module card until the user
 * dismisses it; the choice is a marker file in the app's data folder, so it survives updates and
 * goes away with "clear data" or a data-deleting uninstall. No Android dependencies.
 */
object SetupNoticeCore {
    const val MARKER = ".setup-notice-dismissed"

    fun isDismissed(dataDir: File): Boolean = File(dataDir, MARKER).exists()

    fun dismiss(dataDir: File) {
        dataDir.mkdirs()
        File(dataDir, MARKER).writeText("1")
    }

    /** Whether the card should show the notice: only for an installed app that declares one. */
    fun visible(declared: Boolean, installed: Boolean, dataDir: File): Boolean =
        declared && installed && !isDismissed(dataDir)
}
