package dev.homedroid

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files

class AppArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun tree(name: String): File = tmp.newFolder(name).apply {
        File(this, "config/system.xml").apply { parentFile.mkdirs(); writeText("<config/>") }
        File(this, "db/data.bin").apply { parentFile.mkdirs(); writeBytes(ByteArray(200_000) { (it % 251).toByte() }) }
        File(this, "empty").mkdirs()
        File(this, ".secret").writeText("hunter2")
    }

    @Test fun roundTripKeepsFilesFoldersAndSkipsTheLibraryUnlessAsked() {
        val data = tree("src-data")
        val appdata = tree("src-appdata")
        val library = File(appdata, "storage").apply { mkdirs(); File(this, "photo.jpg").writeText("jpeg") }
        val out = ByteArrayOutputStream()
        val roots = listOf(AppArchive.Root("data0", data, library), AppArchive.Root("appdata", appdata, library))
        assertEquals(2 * (9 + 200_000 + 7L), AppArchive.size(roots))
        AppArchive.write(roots, out)

        val dData = tmp.newFolder("dst-data"); val dApp = tmp.newFolder("dst-appdata")
        val written = AppArchive.read(listOf(AppArchive.Root("data0", dData), AppArchive.Root("appdata", dApp)), ByteArrayInputStream(out.toByteArray()))
        assertEquals(AppArchive.size(roots), written)
        for ((a, b) in listOf(data to dData, appdata to dApp)) {
            assertEquals("<config/>", File(b, "config/system.xml").readText())
            assertArrayEquals(File(a, "db/data.bin").readBytes(), File(b, "db/data.bin").readBytes())
            assertTrue(File(b, "empty").isDirectory)
            assertEquals("hunter2", File(b, ".secret").readText())
        }
        assertFalse("library skipped", File(dApp, "storage").exists())
    }

    @Test fun libraryIsItsOwnPart() {
        val lib = tmp.newFolder("lib").apply { File(this, "Movies/a.mkv").apply { parentFile.mkdirs(); writeText("film") } }
        val out = ByteArrayOutputStream()
        AppArchive.write(listOf(AppArchive.Root("library", lib)), out)
        val dst = tmp.newFolder("dst").apply { File(this, "keep.txt").writeText("mine") }
        AppArchive.read(listOf(AppArchive.Root("library", dst)), ByteArrayInputStream(out.toByteArray()))
        assertEquals("film", File(dst, "Movies/a.mkv").readText())
        assertEquals("a library is merged, not replaced", "mine", File(dst, "keep.txt").readText())
    }

    @Test fun aSingleFileCanBeARoot() {
        val src = File(tmp.newFolder("a"), "movie.mkv").apply { writeBytes(ByteArray(70_000) { it.toByte() }) }
        val out = ByteArrayOutputStream()
        assertEquals(70_000L, AppArchive.size(listOf(AppArchive.Root("f", src))))
        AppArchive.write(listOf(AppArchive.Root("f", src)), out)
        val dst = File(tmp.newFolder("b"), "copy.mkv")
        AppArchive.read(listOf(AppArchive.Root("f", dst)), ByteArrayInputStream(out.toByteArray()))
        assertArrayEquals(src.readBytes(), dst.readBytes())
    }

    private fun hostile(vararg entries: Pair<Char, String>): ByteArray = ByteArrayOutputStream().also { b ->
        DataOutputStream(b).apply {
            write("HDMOVE1\n".toByteArray())
            for ((type, name) in entries) {
                writeByte(type.code); writeUTF(name)
                when (type) {
                    'F' -> { writeInt(-1); writeLong(0); writeLong(1); writeByte('x'.code) }
                    'D' -> { writeInt(-1); writeLong(0) }
                    'L' -> writeUTF("/")
                }
            }
            writeByte('E'.code)
        }
    }.toByteArray()

    @Test fun refusesPathsOutsideTheirRoot() {
        val dst = tmp.newFolder("dst")
        val roots = listOf(AppArchive.Root("appdata", dst))
        for (bad in listOf("appdata/../escape", "appdata//x", "appdata/./x", "other/x", "/appdata/x", "appdata/a\u0000b")) {
            assertThrows(bad, IOException::class.java) { AppArchive.read(roots, ByteArrayInputStream(hostile('F' to bad))) }
        }
        assertFalse(File(dst.parentFile, "escape").exists())
        assertThrows(IOException::class.java) { AppArchive.read(roots, ByteArrayInputStream("nope".toByteArray())) }
    }

    @Test fun aLinkOrFileCannotReplaceAModuleFolder() {
        val dst = tmp.newFolder("dst")
        File(dst, "keep").writeText("x")
        val roots = listOf(AppArchive.Root("appdata", dst))
        for (type in listOf('L', 'F')) {
            assertThrows(IOException::class.java) {
                AppArchive.read(roots, ByteArrayInputStream(hostile(type to "appdata")), foldersOnly = true)
            }
            assertTrue(dst.isDirectory && File(dst, "keep").exists())
        }
        // A folder entry for the root itself is how every archive starts.
        AppArchive.read(roots, ByteArrayInputStream(hostile('D' to "appdata")), foldersOnly = true)
    }

    @Test fun refusesToWriteThroughALinkItCreated() {
        val dst = tmp.newFolder("dst")
        val probe = File(dst, "probe")
        val links = try { Files.createSymbolicLink(probe.toPath(), dst.toPath()); probe.delete(); true } catch (_: Exception) { false }
        assumeTrue("symlinks need privileges on this machine", links)
        val roots = listOf(AppArchive.Root("appdata", dst))
        assertThrows(IOException::class.java) {
            AppArchive.read(roots, ByteArrayInputStream(hostile('L' to "appdata/link", 'F' to "appdata/link/etc/passwd")))
        }
    }

    @Test fun rootNamesListsPartsWithoutUnpacking() {
        val a = tree("rn-a"); val lib = tmp.newFolder("rn-lib").apply { File(this, "x.bin").writeBytes(ByteArray(300_000)) }
        val out = ByteArrayOutputStream()
        AppArchive.write(listOf(AppArchive.Root("data0", a), AppArchive.Root("appdata", tmp.newFolder("rn-b")), AppArchive.Root("library", lib)), out)
        assertEquals(setOf("data0", "appdata", "library"), AppArchive.rootNames(ByteArrayInputStream(out.toByteArray())))
        assertEquals(emptySet<String>(), AppArchive.rootNames(ByteArrayInputStream(ByteArrayOutputStream().also { AppArchive.write(emptyList(), it) }.toByteArray())))
        assertThrows(IOException::class.java) { AppArchive.rootNames(ByteArrayInputStream("not an archive at all".toByteArray())) }
        assertThrows(IOException::class.java) { AppArchive.rootNames(ByteArrayInputStream(out.toByteArray().copyOf(out.size() - 50))) }
    }

    @Test fun anArchiveCannotChmodOrEnterWhatALinkPointsTo() {
        assumeTrue(try { Files.createSymbolicLink(File(tmp.root, "probe").toPath(), tmp.root.toPath()); true } catch (_: Exception) { false })
        val outside = tmp.newFolder("outside-dir")
        val dst = tmp.newFolder("dst-link")
        Files.createSymbolicLink(File(dst, "d").toPath(), outside.toPath())
        val bytes = ByteArrayOutputStream().also { o ->
            DataOutputStream(o).apply {
                write("HDMOVE1\n".toByteArray())
                writeByte('D'.code); writeUTF("appdata/d"); writeInt(0b111_000_000); writeLong(0)
                writeByte('E'.code)
            }
        }.toByteArray()
        assertThrows(IOException::class.java) { AppArchive.read(listOf(AppArchive.Root("appdata", dst)), ByteArrayInputStream(bytes)) }
    }

    @Test fun anEntryForAnotherModulesPartIsRefused() {
        val src = tree("other")
        val out = ByteArrayOutputStream()
        AppArchive.write(listOf(AppArchive.Root("data1", src)), out)
        assertThrows(IOException::class.java) { AppArchive.read(listOf(AppArchive.Root("data0", tmp.newFolder("d0"))), ByteArrayInputStream(out.toByteArray())) }
    }

    /** Runs [change] once, when the first bytes of a large file leave the archive's buffer: mid-copy. */
    private fun changingOutput(change: () -> Unit) = object : OutputStream() {
        private var done = false
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (!done) { done = true; change() }
        }
    }

    private fun assertWriteFails(expected: String, roots: List<AppArchive.Root>, out: OutputStream = ByteArrayOutputStream()) {
        val e = assertThrows(IOException::class.java) { AppArchive.write(roots, out) }
        assertTrue(e.message, e.message!!.contains(expected))
    }

    @Test fun aFileThatShrinksWhileCopyingFailsInsteadOfBeingPadded() {
        val f = File(tmp.newFolder("shrink"), "big.bin").apply { writeBytes(ByteArray(200_000) { 1 }) }
        val out = changingOutput { RandomAccessFile(f, "rw").use { it.setLength(10) } }
        assertWriteFails("file changed while archiving: data0/big.bin", listOf(AppArchive.Root("data0", f.parentFile)), out)
    }

    @Test fun aFileThatGrowsWhileCopyingFailsInsteadOfBeingCut() {
        val f = File(tmp.newFolder("grow"), "big.bin").apply { writeBytes(ByteArray(200_000) { 1 }) }
        val out = changingOutput { f.appendText("more") }
        assertWriteFails("file changed while archiving: data0/big.bin", listOf(AppArchive.Root("data0", f.parentFile)), out)
    }

    @Test fun aRootThatCannotBeLookedUpFailsButAMissingOneIsLeftOut() {
        // A path under a regular file fails for any user, root included.
        val blocked = File(tmp.newFile("plain"), "child")
        assertWriteFails("could not read data0", listOf(AppArchive.Root("data0", blocked)))
        assertThrows(IOException::class.java) { AppArchive.size(listOf(AppArchive.Root("data0", blocked))) }
        val out = ByteArrayOutputStream()
        AppArchive.write(listOf(AppArchive.Root("data0", File(tmp.root, "missing"))), out)
        assertEquals(emptySet<String>(), AppArchive.rootNames(ByteArrayInputStream(out.toByteArray())))
    }

    @Test fun anUnreadableFileOrFolderFailsTheArchive() {
        for (folder in listOf(false, true)) {
            val dir = tmp.newFolder("locked-$folder")
            val locked = File(dir, "db/locked").apply {
                parentFile.mkdirs()
                if (folder) mkdirs() else writeText("x")
            }
            locked.setReadable(false, false)
            try {
                assumeTrue("permissions don't stop this user", !locked.canRead())
                assertWriteFails("could not read data0/db/locked", listOf(AppArchive.Root("data0", dir)))
            } finally {
                locked.setReadable(true, false)
            }
        }
    }

    @Test fun anUnreadableSkippedFolderDoesNotFailTheArchive() {
        val dir = tmp.newFolder("with-lib")
        val lib = File(dir, "storage").apply { mkdirs() }
        lib.setReadable(false, false)
        try {
            assumeTrue("permissions don't stop this user", !lib.canRead())
            AppArchive.write(listOf(AppArchive.Root("appdata", dir, lib)), ByteArrayOutputStream())
        } finally {
            lib.setReadable(true, false)
        }
    }
}
