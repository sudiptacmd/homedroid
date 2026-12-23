package dev.homedroid

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * The java.io.File workalikes for the java.nio.file calls the app makes, which only exist
 * since API 26 (and would still lack NOFOLLOW semantics for these uses). Everything here
 * runs through [Os] and plain streams, so it works on Android 5.
 */
object NioCore {

    /** True for a symlink, without following it; false for anything missing or regular. */
    fun isSymlink(f: File): Boolean = lstat(f)?.let { it.st_mode and OsConstants.S_IFMT.toInt() == OsConstants.S_IFLNK.toInt() } == true

    /** [java.nio.file.Files.isRegularFile] with NOFOLLOW_LINKS: the file itself must be regular. */
    fun isRegularFile(f: File): Boolean = lstat(f)?.let { it.st_mode and OsConstants.S_IFMT.toInt() == OsConstants.S_IFREG.toInt() } == true

    /** [java.nio.file.Files.isDirectory] without following symlinks. */
    fun isDirectory(f: File): Boolean = lstat(f)?.let { it.st_mode and OsConstants.S_IFMT.toInt() == OsConstants.S_IFDIR.toInt() } == true

    /** [java.nio.file.Files.readSymbolicLink]. */
    fun readSymlink(f: File): String? = try {
        Os.readlink(f.path)
    } catch (_: ErrnoException) {
        null
    }

    /** [java.nio.file.Files.createSymbolicLink]. */
    fun createSymlink(target: File, link: File) {
        link.delete()
        Os.symlink(target.path, link.path)
    }

    /** True when [child] is [parent] or lives somewhere under it, by canonical paths. */
    fun isInside(child: File, parent: File): Boolean {
        val c = child.canonicalPath.trimEnd('/') + "/"
        val p = parent.canonicalPath.trimEnd('/') + "/"
        return c.startsWith(p)
    }

    /** [java.nio.file.Files.move]: same-directory rename with a copy fallback for cross-device moves. */
    fun move(from: File, to: File, replaceExisting: Boolean = false) {
        if (replaceExisting) to.delete()
        if (from.renameTo(to)) return
        copy(from, to)
        from.delete()
    }

    /** [java.nio.file.Files.copy] with REPLACE_EXISTING. */
    fun copy(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        }
    }

    private fun lstat(f: File): android.system.StructStat? = try {
        Os.lstat(f.path)
    } catch (_: ErrnoException) {
        null
    }
}
