package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class JDownloaderProotCompatTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun replacesTheProcfsSocketProbeWithAGuestSocketCheck() {
        val root = tmp.newFolder("image")
        val probe = File(root, "etc/services.d/dbus/is_ready")
        probe.parentFile!!.mkdirs()
        probe.writeText(
            "#!/bin/sh\n" +
                "set -u\n" +
                "grep -q \"/tmp/dbus.base\" /proc/net/unix 2>/dev/null\n",
        )
        assertTrue("upstream readiness script should be executable", probe.setExecutable(true, false))

        assertEquals(
            JDownloaderProotCompat.PatchResult.PATCHED,
            JDownloaderProotCompat.patchDbusReadiness(root),
        )
        assertTrue(probe.readText().contains("[ -S /tmp/dbus.base ]"))
        assertTrue("replacement readiness script must remain executable", probe.canExecute())
        assertFalse(File(probe.parentFile, "is_ready.homedroid-tmp").exists())
        assertEquals(
            JDownloaderProotCompat.PatchResult.ALREADY_PATCHED,
            JDownloaderProotCompat.patchDbusReadiness(root),
        )
    }

    @Test fun doesNotRewriteAnUnrecognizedUpstreamProbe() {
        val root = tmp.newFolder("image")
        val probe = File(root, "etc/services.d/dbus/is_ready")
        probe.parentFile!!.mkdirs()
        val original = "#!/bin/sh\nexit 1\n"
        probe.writeText(original)

        assertEquals(
            JDownloaderProotCompat.PatchResult.UNRECOGNIZED,
            JDownloaderProotCompat.patchDbusReadiness(root),
        )
        assertEquals(original, probe.readText())
    }

    @Test fun reportsMissingProbeWithoutCreatingFiles() {
        val root = tmp.newFolder("image")

        assertEquals(
            JDownloaderProotCompat.PatchResult.NOT_FOUND,
            JDownloaderProotCompat.patchDbusReadiness(root),
        )
        assertFalse(File(root, "etc").exists())
    }

    @Test fun refusesAProbeThatResolvesOutsideTheImage() {
        val root = tmp.newFolder("image")
        val outside = tmp.newFolder("outside")
        val target = File(outside, "is_ready")
        target.writeText("leave this alone")
        val probe = File(root, "etc/services.d/dbus/is_ready")
        probe.parentFile!!.mkdirs()
        Files.createSymbolicLink(probe.toPath(), target.toPath())

        assertEquals(
            JDownloaderProotCompat.PatchResult.OUTSIDE_ROOTFS,
            JDownloaderProotCompat.patchDbusReadiness(root),
        )
        assertEquals("leave this alone", target.readText())
    }
}
