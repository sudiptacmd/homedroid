package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class PathsCoreTest {
    @Rule @JvmField val tmp = TemporaryFolder()

    @Test fun createsMissingSymlink() {
        assumeSymlinks()
        val bin = tmp.newFolder("bin")
        val target = tmp.newFile("libtailscaled.so").path
        val link = File(bin, "tailscale")

        assertTrue(PathsCore.ensureSymlink(link, target))
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertEquals(target, Files.readSymbolicLink(link.toPath()).toString())
        assertFalse(File(bin, ".tailscale.tmp").exists())
    }

    @Test fun skipsMatchingSymlinkWithoutUnlinking() {
        assumeSymlinks()
        val bin = tmp.newFolder("bin")
        val target = tmp.newFile("libsshd.so").path
        val link = File(bin, "sshd")
        assertTrue(PathsCore.ensureSymlink(link, target))

        var createCalls = 0
        var renameCalls = 0
        val changed = PathsCore.ensureSymlink(
            link = link,
            target = target,
            createLink = { _, _ -> createCalls++ },
            rename = { _, _ -> renameCalls++ },
        )
        assertFalse(changed)
        assertEquals(0, createCalls)
        assertEquals(0, renameCalls)
    }

    @Test fun replacesChangedTargetAndStaleTempFileAtomically() {
        assumeSymlinks()
        val bin = tmp.newFolder("bin")
        val oldTarget = tmp.newFile("libold.so").path
        val newTarget = tmp.newFile("libnew.so").path
        val link = File(bin, "tailscale")
        assertTrue(PathsCore.ensureSymlink(link, oldTarget))

        val staleTmp = File(bin, ".tailscale.tmp")
        staleTmp.writeText("stale")

        assertTrue(PathsCore.ensureSymlink(link, newTarget))
        assertEquals(newTarget, Files.readSymbolicLink(link.toPath()).toString())
        assertFalse(staleTmp.exists())
    }

    @Test fun replacesRegularFileAtLinkPath() {
        assumeSymlinks()
        val bin = tmp.newFolder("bin")
        val target = tmp.newFile("libcaddy.so").path
        val link = File(bin, "caddy")
        link.writeText("not-a-symlink")

        assertTrue(PathsCore.ensureSymlink(link, target))
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertEquals(target, Files.readSymbolicLink(link.toPath()).toString())
    }

    @Test fun shellQuotesSingleQuotesAndMetacharacters() {
        assertEquals("'/data/user/0/dev.homedroid/files'", PathsCore.shellQuote("/data/user/0/dev.homedroid/files"))
        assertEquals("'it'\\''s $(id); `nope`'", PathsCore.shellQuote("it's $(id); `nope`"))
    }
}
