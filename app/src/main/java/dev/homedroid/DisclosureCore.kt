package dev.homedroid

/**
 * In-app disclosure kinds shown before Android's permission or special-access requests, along with
 * pure checks for whether a disclosure is needed and which kind covers app-update installs.
 * The copy lives in strings.xml under `disclosure_<kind>_title` / `disclosure_<kind>_body`
 * (see [MobileUi.disclose]).
 */
object DisclosureCore {
    enum class Kind(val key: String) {
        CAMERA_MIC("camera_mic"),
        CAMERA("camera"),
        BATTERY("battery"),
        STORAGE("storage"),
        FULL_SCREEN("full_screen"),
        NEARBY_WIFI("nearby_wifi"),
        INSTALL_UPDATES("install_updates"),
    }

    /** Special access "Install unknown apps" (Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) for Homedroid's own updates. */
    fun forInstallPackages(): Kind = Kind.INSTALL_UPDATES

    /** A disclosure is only worth showing while Android would still ask. */
    fun needed(alreadyGranted: Boolean): Boolean = !alreadyGranted
}
