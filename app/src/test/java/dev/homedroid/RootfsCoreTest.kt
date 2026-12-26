package dev.homedroid

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files

class RootfsCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun link(at: File, to: String) {
        at.parentFile!!.mkdirs()
        Files.createSymbolicLink(at.toPath(), File(to).toPath())
    }

    @Test fun imageLinksNeverLeaveTheRootfs() {
        val root = tmp.newFolder("root")
        val outside = tmp.newFolder("outside")
        link(File(root, "etc"), outside.path)
        link(File(root, "climb"), "../../..")
        assertEquals(root.path + outside.path + "/hosts", RootfsCore.resolve(root, "etc/hosts").path)
        assertEquals(File(root, "x").path, RootfsCore.resolve(root, "climb/x").path)
        assertEquals(root.path, RootfsCore.resolve(root, "../..").path)
        assertEquals(File(root, "etc").path, RootfsCore.resolve(root, "etc", followLast = false).path)
        link(File(root, "loop"), "/loop")
        assertThrows(IOException::class.java) { RootfsCore.resolve(root, "loop") }
    }

    @Test fun envBinaryDetectsLinksAndScratchImages() {
        assertNull(RootfsCore.envBinary(tmp.newFolder("scratch")))
        val busybox = tmp.newFolder("busybox")
        link(File(busybox, "usr/bin/env"), "/bin/busybox")
        assertEquals("/usr/bin/env", RootfsCore.envBinary(busybox))
        // usr-merged images with an absolute directory link.
        val merged = tmp.newFolder("merged")
        File(merged, "usr/bin").mkdirs()
        File(merged, "usr/bin/env").writeText("")
        link(File(merged, "bin"), "/usr/bin")
        assertEquals("/usr/bin/env", RootfsCore.envBinary(merged))
        val binOnly = tmp.newFolder("binOnly")
        File(binOnly, "bin").mkdirs()
        File(binOnly, "bin/env").writeText("")
        assertEquals("/bin/env", RootfsCore.envBinary(binOnly))
        // A link to the host's own /usr must not count the host's env.
        val escape = tmp.newFolder("escape")
        link(File(escape, "usr"), "/usr")
        assertNull(RootfsCore.envBinary(escape))
    }

    @Test fun variablesThatActOnProotAreRemoved() {
        val env = mapOf("LD_PRELOAD" to "x", "LD_LIBRARY_PATH" to "y", "PROOT_NO_SECCOMP" to "1", "PATH" to "/bin", "A" to "1")
        assertEquals(mapOf("PATH" to "/bin", "A" to "1"), RootfsCore.hostSafeEnv(env))
    }

    @Test fun tarEntriesCannotReplaceTheRootfsItself() {
        assertTrue(RootfsCore.tarEntryAllowed("", '5'))
        for (type in listOf('0', '1', '2', '\u0000')) assertFalse(RootfsCore.tarEntryAllowed("", type))
        assertTrue(RootfsCore.tarEntryAllowed("etc", '2'))
        for (name in listOf("", ".", "..")) assertFalse(RootfsCore.whiteoutNameAllowed(name))
        assertTrue(RootfsCore.whiteoutNameAllowed("file"))
    }

    @Test fun registryAnswersAreHttpsAndBounded() {
        assertEquals("a.example", RootfsCore.requireHttps(URL("https://a.example/x")).host)
        for (bad in listOf("http://127.0.0.1/x", "file:///etc/passwd", "ftp://a.example/x")) {
            assertThrows(IOException::class.java) { RootfsCore.requireHttps(URL(bad)) }
        }
        assertEquals(3, RootfsCore.readCapped("abc".byteInputStream(), 3).size)
        assertThrows(IOException::class.java) { RootfsCore.readCapped("abcd".byteInputStream(), 3) }
        RootfsCore.requireRoom(File(tmp.root, "not/yet/there"), 0)
        assertThrows(IOException::class.java) { RootfsCore.requireRoom(tmp.root, Long.MAX_VALUE / 2) }
    }
}
