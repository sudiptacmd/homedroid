package dev.homedroid

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * FsCore stands in for java.nio.file on Android 7. On the JVM it falls back to java.nio.file
 * reflected by name, so these tests exercise the same fallback path the app never uses, plus
 * the parts shared with Android: the constants, normalize, moveReplace and the fail-closed
 * answer when a path cannot be read.
 */
class FsCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun statReportsFileDirectoryAndLinkWithoutFollowingTheFinalLink() {
        val file = tmp.newFile("movie.mkv").apply { writeBytes(ByteArray(70_000)) }
        val dir = tmp.newFolder("library")
        val linkToFile = File(tmp.root, "movie-link").also { FsCore.symlink(file.path, it) }
        val linkToDir = File(tmp.root, "dir-link").also { FsCore.symlink(dir.path, it) }
        val dangling = File(tmp.root, "gone-link").also { FsCore.symlink("/nonexistent-homedroid", it) }

        FsCore.stat(file)!!.let {
            assertFalse(it.link); assertFalse(it.dir); assertTrue(it.file)
            assertEquals(70_000L, it.size)
        }
        FsCore.stat(dir)!!.let {
            assertFalse(it.link); assertTrue(it.dir); assertFalse(it.file)
        }
        for (link in listOf(linkToFile, linkToDir, dangling)) {
            val st = FsCore.stat(link)!!
            assertTrue("${link.name} is a link", st.link)
            assertFalse("${link.name} is not a directory", st.dir)
            assertFalse("${link.name} is not a regular file", st.file)
            assertTrue(FsCore.exists(link))
            assertTrue(FsCore.isSymlink(link))
            assertFalse(FsCore.isDirectory(link))
        }
        assertTrue("FsCore sees a dangling link", FsCore.exists(dangling))
        assertFalse("java.io File.exists() follows it and says no", dangling.exists())
        assertFalse("a link to a folder does not count as one", FsCore.isDirectory(linkToDir))
    }

    @Test fun aMissingPathHasNoEntryAndIsNotALink() {
        val missing = File(tmp.root, "not-there")
        assertNull(FsCore.stat(missing))
        assertFalse(FsCore.exists(missing))
        assertFalse(FsCore.isSymlink(missing))
        assertFalse(FsCore.isDirectory(missing))
        assertFalse(FsCore.mayBeSymlink(missing))
        assertFalse(FsCore.mayBeSymlink(File(missing, "below-a-missing-folder")))
    }

    @Test fun readlinkReturnsWhateverTheLinkPointsAt() {
        val target = tmp.newFile("target.txt").apply { writeText("hello") }
        val relative = File(tmp.root, "relative-link").also { FsCore.symlink("target.txt", it) }
        val absolute = File(tmp.root, "absolute-link").also { FsCore.symlink(target.path, it) }
        assertEquals("target.txt", FsCore.readlink(relative))
        assertEquals(target.path, FsCore.readlink(absolute))
        assertEquals("hello", File(tmp.root, "relative-link").readText())
    }

    @Test fun normalizeResolvesDotsLexicallyLikePathNormalize() {
        val inputs = listOf(
            "/a/b/../c", "/a/./b", "//a//b", "/a/../../x", "/a/b/", "/a/b/./../c/",
            "/", "/..", "/a/..", "/a/b/c/../../../d",
        )
        for (p in inputs) {
            val java = Path.of(p).normalize().toString()
            assertEquals(p, java, FsCore.normalize(File(p)).path)
        }
        // Relative paths are made absolute first, as Path.toAbsolutePath().normalize() does.
        val abs = FsCore.normalize(File("a/../b"))
        assertTrue(abs.isAbsolute)
        assertEquals(File(System.getProperty("user.dir"), "b").path, abs.path)
    }

    @Test fun moveReplaceOverwritesInPlace() {
        val dir = tmp.newFolder("dst")
        val src = tmp.newFile("src.txt").apply { writeText("new") }
        val dst = File(dir, "dst.txt").apply { writeText("old") }
        assertTrue(FsCore.moveReplace(src, dst))
        assertEquals("new", dst.readText())
        assertFalse("the source is gone", src.exists())
    }

    @Test fun moveReplaceFallsBackToACopyAcrossFileSystems() {
        val shm = File("/dev/shm")
        assumeTrue("/dev/shm is a writable folder", shm.isDirectory && shm.canWrite())
        val src = tmp.newFile("cross.bin").apply { writeBytes(ByteArray(300_000) { (it % 251).toByte() }) }
        assumeTrue("a separate file system", device(src) != device(shm))

        val dir = File.createTempFile("homedroid-cross", "", shm).apply { delete(); mkdirs() }
        try {
            val dst = File(dir, "dst.bin")
            val outside = tmp.newFile("outside").apply { writeText("protected") }
            Files.createSymbolicLink(dst.toPath(), outside.toPath())
            assertTrue("rename(2) cannot cross devices, so this is the copy fallback", FsCore.moveReplace(src, dst))
            assertEquals("protected", outside.readText())
            assertFalse(Files.isSymbolicLink(dst.toPath()))
            assertArrayEquals(ByteArray(300_000) { (it % 251).toByte() }, dst.readBytes())
            assertFalse("the source is deleted after the copy", src.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun moveReplaceKeepsTheSourceWhenTheTargetCannotBeWritten() {
        val src = tmp.newFile("keep.txt").apply { writeText("mine") }
        val dst = tmp.newFolder("full").apply { File(this, "child.txt").writeText("x") }
        assertFalse("a folder that is not empty is not replaced", FsCore.moveReplace(src, dst))
        assertEquals("mine", src.readText())
    }

    @Test fun mayBeSymlinkFailsClosedWhenThePathCannotBeRead() {
        val locked = tmp.newFolder("locked")
        File(locked, "child.txt").writeText("secret")
        assumeTrue("chmod 0 does not stop this user (root?)", locked.setExecutable(false) && locked.setReadable(false) && locked.list() == null)
        try {
            val child = File(locked, "child.txt")
            assertNull("stat can't tell", FsCore.stat(child))
            assertFalse("plain isSymlink stays false", FsCore.isSymlink(child))
            assertTrue("guards refuse to write through an unreadable path", FsCore.mayBeSymlink(child))
        } finally {
            locked.setReadable(true); locked.setExecutable(true)
        }
    }

    @Test fun chmodSetsTheExecuteBitOnTheJvmFallback() {
        val f = tmp.newFile("tool.sh").apply { writeText("#!/bin/sh\n") }
        FsCore.chmod(f, 0x1ED) // 0755
        assertTrue(f.canExecute())
        FsCore.chmod(f, 0x1A4) // 0644
        assertFalse(f.canExecute())
        FsCore.chmod(f, -1) // "no idea": leave it alone
        assertFalse(f.canExecute())
    }

    private fun device(f: File): Any = Files.getAttribute(f.toPath(), "unix:dev")
}
