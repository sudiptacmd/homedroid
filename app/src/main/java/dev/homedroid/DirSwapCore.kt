package dev.homedroid

import java.io.File
import java.io.IOException

/**
 * Replaces a folder with one built beside it: the old one is renamed aside, the new one renamed
 * into place, and the old one deleted last, so a complete copy is on disk at every moment.
 */
internal object DirSwapCore {
    /**
     * Renames [dest] to [old] and [fresh] to [dest], putting [dest] back if that fails. [delete]
     * only clears a leftover [old]; the folder moved aside stays for the caller.
     */
    fun swap(fresh: File, dest: File, old: File, delete: (File) -> Unit) {
        if (dest.exists()) {
            delete(old)
            if (!dest.renameTo(old)) throw IOException("could not move ${dest.name} aside")
        }
        if (!fresh.renameTo(dest)) {
            old.renameTo(dest)
            throw IOException("could not move ${dest.name} into place")
        }
    }

    /** [swap], then moves the folders in [keep] that [fresh] doesn't bring from the old one and deletes it. */
    fun replace(
        fresh: File, dest: File, old: File, keep: List<String>, delete: (File) -> Unit,
        move: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
    ) {
        swap(fresh, dest, old, delete)
        carry(old, dest, keep, move)
        // The new folder is in place: a leftover is retried by the next recover.
        runCatching { delete(old) }
    }

    /** After a [replace] that was interrupted: puts the old folder back, or finishes dropping it. */
    fun recover(
        dest: File, old: File, keep: List<String>, delete: (File) -> Unit,
        move: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
    ) {
        if (!old.exists()) return
        if (!dest.exists()) {
            if (!old.renameTo(dest)) throw IOException("could not restore ${dest.name}")
            return
        }
        carry(old, dest, keep, move)
        delete(old)
    }

    private fun carry(from: File, to: File, keep: List<String>, move: (File, File) -> Boolean) {
        for (name in keep) {
            val old = File(from, name)
            val target = File(to, name)
            if (old.isDirectory && !target.exists() && !move(old, target)) {
                throw IOException("could not move $name into ${to.name}")
            }
        }
    }
}
