package dev.homedroid

/**
 * Which in-app disclosure to show before Android's own permission or special-access request.
 * Pure (no Android imports) so the mapping can be unit tested; the copy lives in strings.xml
 * under `disclosure_<kind>_title` / `disclosure_<kind>_body` (see [MobileUi.disclose]).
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

    private const val CAMERA = "android.permission.CAMERA"
    private const val MIC = "android.permission.RECORD_AUDIO"
    private val WIFI = setOf(
        "android.permission.NEARBY_WIFI_DEVICES",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
    )
    private val STORAGE = setOf(
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.WRITE_EXTERNAL_STORAGE",
        "android.permission.MANAGE_EXTERNAL_STORAGE",
    )

    /** The disclosure for a runtime-permission request of [permissions], or null (e.g. notifications) when none applies. */
    fun forPermissions(permissions: Collection<String>): Kind? = when {
        CAMERA in permissions && MIC in permissions -> Kind.CAMERA_MIC
        CAMERA in permissions -> Kind.CAMERA
        permissions.any { it in WIFI } -> Kind.NEARBY_WIFI
        permissions.any { it in STORAGE } -> Kind.STORAGE
        else -> null
    }

    /** Special access "Install unknown apps" (Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) for Homedroid's own updates. */
    fun forInstallPackages(): Kind = Kind.INSTALL_UPDATES

    /** A disclosure is only worth showing while Android would still ask. */
    fun needed(alreadyGranted: Boolean): Boolean = !alreadyGranted

    /** Resource names for [kind], e.g. `disclosure_camera_mic_title`. */
    fun titleKey(kind: Kind) = "disclosure_${kind.key}_title"
    fun bodyKey(kind: Kind) = "disclosure_${kind.key}_body"
}
