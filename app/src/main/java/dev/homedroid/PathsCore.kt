package dev.homedroid

import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/** Pure symlink maintenance helpers for [Paths], kept Android-free for JVM tests. */
object PathsCore {
    /** Single-quotes [s] for POSIX/mksh shells. */
    fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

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

    private fun defaultReadLink(path: String): String? = try {
        val p = Paths.get(path)
        if (Files.isSymbolicLink(p)) Files.readSymbolicLink(p).toString() else null
    } catch (_: Exception) {
        null
    }

    private fun defaultCreateLink(target: String, linkPath: String) {
        Files.createSymbolicLink(Paths.get(linkPath), Paths.get(target))
    }

    private fun defaultRename(from: String, to: String) {
        val src = Paths.get(from)
        val dst = Paths.get(to)
        try {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: UnsupportedOperationException) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
