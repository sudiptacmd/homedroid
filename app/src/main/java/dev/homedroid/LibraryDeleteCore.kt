package dev.homedroid

/**
 * The second confirmation for deleting an app's library (media, photos, mail). A library can
 * hold hundreds of gigabytes and is often shared by several apps, so ticking one checkbox is not
 * enough: the phone, the web dashboard and the API all require the word [PHRASE] as well.
 */
object LibraryDeleteCore {
    const val PHRASE = "delete"

    /** The JSON field carrying the typed word in `POST /api/modules/<id>/remove` and `/clear`. */
    const val FIELD = "confirmLibrary"

    const val REFUSED = "Type \"$PHRASE\" to confirm deleting everything in the library"

    /** Whether [typed] is the confirmation word, ignoring case and surrounding spaces. */
    fun confirmed(typed: String?): Boolean = typed?.trim()?.equals(PHRASE, ignoreCase = true) == true

    /** The explanation shown before the word is typed. */
    fun warning(label: String, dir: String?, sharing: List<String>): String {
        val what = label.lowercase()
        val others = when (sharing.size) {
            0 -> ""
            1 -> " ${sharing[0]} uses it too and will lose it as well."
            else -> " ${sharing.dropLast(1).joinToString(", ")} and ${sharing.last()} use it too and will lose it as well."
        }
        return "Every file in the $what is deleted: ${dir ?: "inside the app"}.$others This can't be undone."
    }

    /** Top-level folders of a storage volume that belong to the user or Android, never to one app. */
    private val SHARED_TOP = setOf(
        "android", "dcim", "pictures", "download", "downloads", "documents", "music", "movies",
        "podcasts", "audiobooks", "ringtones", "alarms", "notifications", "recordings",
    )

    /** Fixed system paths that are never an app's library, even before volumes are known. */
    private val SYSTEM_ROOTS = listOf("/", "/storage", "/storage/emulated", "/storage/emulated/0", "/sdcard", "/mnt", "/mnt/media_rw", "/data", "/data/media", "/data/media/0")

    /**
     * Why emptying the library at [library] is refused, or null when it is safe. A library is
     * refused when it is a storage volume itself, a folder holding volumes, or a volume's
     * top-level shared folder (DCIM, Download, ...): a wrong storage setting or a half-mounted
     * drive must never turn "delete this app's media" into "delete the phone's storage" (#25).
     * [volumeRoots] are the mounted volumes' root paths. Paths are compared after normalising.
     */
    fun refuseWipe(library: String, volumeRoots: List<String>): String? {
        val path = normalize(library) ?: return "The library path is not absolute"
        val roots = (SYSTEM_ROOTS + volumeRoots.mapNotNull(::normalize)).distinct()
        for (root in roots) {
            if (path == root) return "The library is the whole volume $root"
            if (root.startsWith(if (path == "/") "/" else "$path/")) return "The library $path contains the volume $root"
        }
        for (root in roots) {
            if (root == "/") continue
            val rest = path.removePrefix("$root/").takeIf { it != path } ?: continue
            if ('/' !in rest && rest.lowercase() in SHARED_TOP) return "The library is the shared folder $path"
        }
        return null
    }

    /** [p] with duplicate and trailing slashes, "." and ".." resolved; null if not absolute. */
    internal fun normalize(p: String): String? {
        if (!p.startsWith("/")) return null
        val out = ArrayDeque<String>()
        for (part in p.split('/')) when (part) {
            "", "." -> {}
            ".." -> out.removeLastOrNull()
            else -> out.addLast(part)
        }
        return "/" + out.joinToString("/")
    }
}
