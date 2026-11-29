package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class OciTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun writeMetaAndInstalledRefHandleValidMissingAndInvalidFiles() {
        val dir = tmp.newFolder("rootfs")
        assertNull(Oci.installedRef(dir))

        val ref = "ghcr.io/seerr-team/seerr:v3.5.2"
        Oci.writeMeta(dir, ref, "sha256:deadbeef")
        assertEquals(ref, Oci.installedRef(dir))
        val meta = JSONObject(File(dir, Oci.META_FILE).readText())
        assertEquals("sha256:deadbeef", meta.getString("digest"))

        File(dir, Oci.META_FILE).writeText("""{"ref":""}""")
        assertNull(Oci.installedRef(dir))

        File(dir, Oci.META_FILE).writeText("{not json")
        assertNull(Oci.installedRef(dir))
    }

    @Test fun imageConfigReadsAlongsideMetaAndIsUpToDateRequiresBoth() {
        val dir = tmp.newFolder("img")
        val ref = "ghcr.io/immich-app/immich-server:v3.2.4"

        // Missing config -> not up to date even if meta exists.
        Oci.writeMeta(dir, ref, "sha256:1234")
        assertFalse(Oci.isUpToDate(dir, ref))

        // Config present alongside meta -> ImageConfig reads cleanly and isUpToDate checks exact ref.
        File(dir, Oci.CONFIG_FILE).writeText(
            """{"Entrypoint":["/bin/start"],"Cmd":["--port","2283"],"Env":["PORT=2283"],"WorkingDir":"/app"}"""
        )
        val cfg = ImageConfig.read(dir)
        assertNotNull(cfg)
        assertEquals(listOf("/bin/start"), cfg!!.entrypoint)
        assertEquals(listOf("--port", "2283"), cfg.cmd)
        assertEquals(mapOf("PORT" to "2283"), cfg.env)
        assertEquals("/app", cfg.workdir)

        assertTrue(Oci.isUpToDate(dir, ref))
        assertFalse(Oci.isUpToDate(dir, "ghcr.io/immich-app/immich-server:v3.3.0"))

        // Legacy install without META_FILE -> never treated as up to date.
        File(dir, Oci.META_FILE).delete()
        assertFalse(Oci.isUpToDate(dir, ref))
    }

    @Test fun archForMapsSupportedAbisAndRejectsUnknown() {
        assertEquals("arm64", Oci.archFor(File("/data/app/lib/arm64")))
        assertEquals("arm", Oci.archFor(File("/data/app/lib/arm")))
        assertEquals("amd64", Oci.archFor(File("/data/app/lib/x86_64")))
        assertThrows(IOException::class.java) { Oci.archFor(File("/data/app/lib/mips")) }
    }
}
