package dev.homedroid

import java.io.File
import java.io.IOException

/** Pure symlink maintenance helpers for [Paths], kept Android-free for JVM tests. */
object PathsCore {
    /**
     * Ensures [link] points to [target], leaving matching symlinks untouched and replacing missing
     * or mismatched symlinks atomically via a temporary sibling symlink.
     *
     * @return `true` if [link] was created or replaced, `false` if it already matched [target].
     */
    fun ensureSymlink(
        link: File,
        target: String,
        readLink: (String) -> String? = ::defaultReadLink,
        createLink: (String, String) -> Unit = ::defaultCreateLink,
        rename: (String, String) -> Unit = ::defaultRename,
    ): Boolean {
        if (readLink(link.path) == target) return false
        val parent = link.parentFile ?: throw IllegalArgumentException("Symlink must have parent directory: ${link.path}")
        val temp = File(parent, ".${link.name}.tmp")
        temp.delete()
        try {
            createLink(target, temp.path)
            rename(temp.path, link.path)
            return true
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    // FsCore instead of java.nio.file, which Android only has from 8.0 (API 26).
    private fun defaultReadLink(path: String): String? = try {
        val f = File(path)
        if (FsCore.isSymlink(f)) FsCore.readlink(f) else null
    } catch (_: Exception) {
        null
    }

    private fun defaultCreateLink(target: String, linkPath: String) {
        FsCore.symlink(target, File(linkPath))
    }

    /** rename(2): atomic within one directory, and it replaces a symlink itself, never its target. */
    private fun defaultRename(from: String, to: String) {
        if (!File(from).renameTo(File(to))) throw IOException("could not rename $from to $to")
    }
}
