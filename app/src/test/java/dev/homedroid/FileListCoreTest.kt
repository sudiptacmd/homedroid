package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class FileListCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun foldersFirstThenCaseInsensitiveNameWithSizesAndDates() {
        tmp.newFolder("zeta")
        tmp.newFolder("Alpha")
        File(tmp.root, "b.txt").writeText("12345")
        File(tmp.root, "A.jpg").writeText("x")
        File(tmp.root, "c.MD").writeText("")
        File(tmp.root, "b.txt").setLastModified(1_700_000_000_000)

        val out = FileListCore.list(tmp.root.listFiles()!!)

        assertEquals(listOf("Alpha", "zeta", "A.jpg", "b.txt", "c.MD"), out.map { it.name })
        assertEquals(listOf(true, true, false, false, false), out.map { it.dir })
        assertEquals(0L, out[0].size)
        assertEquals(5L, out.first { it.name == "b.txt" }.size)
        assertEquals(1_700_000_000_000, out.first { it.name == "b.txt" }.modified)
    }

    @Test fun matchesTheOldComparatorOrderIncludingCaseTies() {
        val names = listOf("img10.JPG", "Img2.jpg", "IMG2.jpg", "_x", "äb", "Ab", "aB", "0", "Z", "y")
        names.forEachIndexed { i, n -> if (i % 3 == 0) File(tmp.root, n).mkdir() else File(tmp.root, n).writeText(n) }
        val files = tmp.root.listFiles()!!
        val old = files.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).map { it.name }
        assertEquals(old, FileListCore.list(files).map { it.name })
    }

    @Test fun emptyAndVanishedEntries() {
        assertTrue(FileListCore.list(emptyArray()).isEmpty())
        File(tmp.root, "gone.txt").writeText("12345")
        val listed = tmp.root.listFiles()!!
        assertTrue(listed.single().delete()) // listed, then deleted before it is checked
        val out = FileListCore.list(listed)
        assertEquals(listOf("gone.txt"), out.map { it.name })
        assertEquals(listOf(false), out.map { it.dir })
        assertEquals(0L, out[0].size)
    }

    @Test fun checksEachFileOnceInsteadOfPerComparison() {
        repeat(200) { File(tmp.root, "f$it").writeText("x") }
        val checks = AtomicInteger()
        val files = tmp.root.listFiles()!!.map { f ->
            object : File(f.path) {
                override fun isDirectory(): Boolean { checks.incrementAndGet(); return super.isDirectory() }
            }
        }.toTypedArray<File>()
        FileListCore.list(files)
        assertEquals(200, checks.get())
    }
}
