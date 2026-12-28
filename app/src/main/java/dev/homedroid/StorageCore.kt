package dev.homedroid

import java.io.File
import java.io.IOException

/** A storage volume as reported by the system or found under a platform mount directory. */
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

    private val uuidName = Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}|[0-9A-Fa-f]{16}|[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}")

    /** Whether a name under /storage is a volume's UUID, not "emulated", "self" or a bind mount. */
    fun isVolumeDirName(name: String) = uuidName.matches(name)

    /** Readable, UUID-named folders directly under [storageDir]: mounted volumes the system API missed. */
    fun scanStorage(storageDir: File): List<File> =
        storageDir.listFiles()?.filter { isVolumeDirName(it.name) && it.isDirectory && it.canRead() }
            ?.sortedBy { it.name } ?: emptyList()

    /** Extracts only direct raw-storage UUIDs from Linux /proc/self/mountinfo. */
    fun rawMountNames(lines: Sequence<String>): List<String> = lines.mapNotNull { line ->
        line.split(' ', limit = 6).getOrNull(4)?.takeIf { it.startsWith("/mnt/media_rw/") }
            ?.removePrefix("/mnt/media_rw/")?.takeIf(::isVolumeDirName)
    }.distinct().toList()

    /** A known UUID can be probed even if the parent grants search but not directory listing. */
    fun scanMediaRw(mediaRwDir: File, knownNames: List<String> = emptyList(), mountNames: () -> List<String> = { emptyList() }): List<File> = try {
        val parent = mediaRwDir.canonicalFile
        val listed = parent.list()?.toList().orEmpty()
        (listed + mountNames() + knownNames).asSequence()
            .filter(::isVolumeDirName).distinct().sorted().map { File(parent, it) }.filter { dir ->
                dir.isDirectory && dir.canRead() && dir.canExecute() && try { dir.canonicalFile == dir } catch (_: IOException) { false }
            }.toList()
    } catch (_: IOException) {
        emptyList()
    }

    /**
     * [declared] volumes plus any [scanned] folder not already covered at the same path.
     * Scanned extras are assumed to be removable USB drives.
     */
    fun merge(
        declared: List<VolumeCandidate>,
        scanned: List<File>,
        rawMounts: List<File> = emptyList(),
        hasSpace: (File) -> Boolean = { it.totalSpace > 0L },
    ): List<VolumeCandidate> {
        val out = declared.toMutableList()
        val known = declared.map { canonical(it.root) }.toMutableSet()
        for (dir in scanned) {
            if (known.add(canonical(dir))) out += usbDrive(dir)
        }
        for (dir in rawMounts) {
            val sameVolume = out.indexOfFirst { it.removable && it.root.name.equals(dir.name, ignoreCase = true) }
            if (sameVolume == -1) {
                if (known.add(canonical(dir))) out += usbDrive(dir)
            } else {
                val declaredVolume = out[sameVolume]
                val publicRoot = declaredVolume.root
                val publicUnusable = !publicRoot.isDirectory || !publicRoot.canRead() || !publicRoot.canExecute()
                if (publicUnusable || (!hasSpace(publicRoot) && hasSpace(dir))) {
                    out[sameVolume] = usbDrive(dir, declaredVolume.description)
                }
            }
        }
        return out
    }

    private fun usbDrive(dir: File, description: String? = null) =
        VolumeCandidate(dir, description, removable = true, primary = false, usb = true)

    private fun canonical(f: File) = try { f.canonicalPath } catch (_: Exception) { f.absolutePath }
}
