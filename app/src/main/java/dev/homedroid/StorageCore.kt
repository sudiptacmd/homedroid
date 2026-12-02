package dev.homedroid

import java.io.File

/** A storage volume as reported by the system, or found by scanning /storage. */
class VolumeCandidate(
    val root: File,
    val description: String?,
    val removable: Boolean,
    val primary: Boolean,
    val usb: Boolean,
)

/** Pure rules for finding and naming storage volumes; no Android imports. */
object StorageCore {
    /** Volume states that can be browsed. Read-only media (a locked USB stick) still counts. */
    fun isUsableState(state: String?) = state == "mounted" || state == "mounted_ro"

    /**
     * Whether a volume is a USB drive. Android has no public flag for it, so this goes by
     * the description the system gives it ("USB drive", "SanDisk USB", "OTG").
     */
    fun looksLikeUsb(description: String?): Boolean {
        val d = description?.lowercase() ?: return false
        return "usb" in d || "otg" in d
    }

    /** "SD card" stays as the system names it; USB drives are always recognisable as such. */
    fun label(description: String?, usb: Boolean): String {
        val d = description?.trim().orEmpty()
        return when {
            !usb -> d.ifEmpty { "Storage" }
            d.isEmpty() -> "USB drive"
            looksLikeUsb(d) -> d
            else -> "USB drive ($d)"
        }
    }

    private val uuidName = Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}|[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}")

    /** Whether a name under /storage is a volume's UUID, not "emulated", "self" or a bind mount. */
    fun isVolumeDirName(name: String) = uuidName.matches(name)

    /** Readable, UUID-named folders directly under [storageDir]: mounted volumes the system API missed. */
    fun scanStorage(storageDir: File): List<File> =
        storageDir.listFiles()?.filter { isVolumeDirName(it.name) && it.isDirectory && it.canRead() }
            ?.sortedBy { it.name } ?: emptyList()

    /**
     * [declared] volumes plus any [scanned] folder not already covered at the same path.
     * Scanned extras are assumed to be removable USB drives.
     */
    fun merge(declared: List<VolumeCandidate>, scanned: List<File>): List<VolumeCandidate> {
        val out = declared.toMutableList()
        val known = declared.map { canonical(it.root) }.toMutableSet()
        for (dir in scanned) {
            val c = canonical(dir)
            if (c in known) continue
            known += c
            out += VolumeCandidate(dir, null, removable = true, primary = false, usb = true)
        }
        return out
    }

    private fun canonical(f: File) = try { f.canonicalPath } catch (_: Exception) { f.absolutePath }
}
