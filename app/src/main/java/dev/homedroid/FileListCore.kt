package dev.homedroid

import java.io.File

/** A folder listing for the Files page: folders first, then case-insensitive by name. */
object FileListCore {
    class Entry(val name: String, val dir: Boolean, val size: Long, val modified: Long) {
        internal val key = name.lowercase()
    }

    /**
     * Each file is checked once, before sorting. Sorting with `isDirectory` in the comparator
     * stat'ed every file on every comparison (O(n log n) syscalls, slow on shared storage), and
     * a file changing mid-sort could break the comparator's contract.
     */
    fun list(files: Array<out File>): List<Entry> =
        files.map { f ->
            val dir = f.isDirectory
            Entry(f.name, dir, if (dir) 0 else f.length(), f.lastModified())
        }.sortedWith(compareBy<Entry>({ !it.dir }, { it.key }))
}
