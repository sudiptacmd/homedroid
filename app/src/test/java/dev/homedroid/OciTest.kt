package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class OciTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun writeMetaAndInstalledRefHandleValidMissingAndInvalidFiles() {
        val dir = tmp.newFolder("rootfs")
        assertNull(Oci.installedRef(dir))

        val ref = "ghcr.io/seerr-team/seerr:v3.5.2"
        Oci.writeMeta(dir, ref, "sha256:deadbeef")
        assertEquals(ref, Oci.installedRef(dir))
        assertEquals("sha256:deadbeef", Oci.installedDigest(dir))
        val meta = JSONObject(File(dir, Oci.META_FILE).readText())
        assertEquals("sha256:deadbeef", meta.getString("digest"))

        File(dir, Oci.META_FILE).writeText("""{"ref":""}""")
        assertNull(Oci.installedRef(dir))
        assertNull(Oci.installedDigest(dir))

        File(dir, Oci.META_FILE).writeText("{not json")
        assertNull(Oci.installedRef(dir))
        assertNull(Oci.installedDigest(dir))
    }

    @Test fun ociAuthBuildsStandardBasicHeader() {
        val auth = Oci.Auth("alice", "s3cret")
        assertEquals("Basic YWxpY2U6czNjcmV0", auth.basicHeader())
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

    @Test fun extractLayerSupportsZstdStreamsAndVerifiesDigest() {
        val rawBytes = "hello-zstd-tar-payload".toByteArray()
        val digest = "sha256:" + MessageDigest.getInstance("SHA-256").digest(rawBytes)
            .joinToString("") { "%02x".format(it) }
        var extracted = ""
        Oci.extractLayer(
            raw = ByteArrayInputStream(rawBytes),
            mediaType = "application/vnd.oci.image.layer.v1.tar+zstd",
            expectedDigest = digest,
            extractTar = { input ->
                // Simulate Tar stopping before trailing padding; close() drains the rest.
                val buf = ByteArray(5)
                val n = input.read(buf)
                extracted = String(buf, 0, n)
            },
            zstd = { input ->
                object : FilterInputStream(input) {
                    override fun close() {
                        val rest = ByteArray(64)
                        while (`in`.read(rest) >= 0) Unit
                    }
                }
            },
        )
        assertEquals("hello", extracted)
    }

    @Test fun extractLayerRejectsMissingOrFailingZstdAndCorruptDigest() {
        val rawBytes = "payload".toByteArray()
        val digest = "sha256:" + MessageDigest.getInstance("SHA-256").digest(rawBytes)
            .joinToString("") { "%02x".format(it) }

        assertThrows(IOException::class.java) {
            Oci.extractLayer(
                raw = ByteArrayInputStream(rawBytes),
                mediaType = "application/vnd.oci.image.layer.v1.tar+zstd",
                expectedDigest = digest,
                extractTar = {},
                zstd = null,
            )
        }

        assertThrows(IOException::class.java) {
            Oci.extractLayer(
                raw = ByteArrayInputStream(rawBytes),
                mediaType = "application/vnd.oci.image.layer.v1.tar+zstd",
                expectedDigest = "sha256:" + "0".repeat(64),
                extractTar = { it.readBytes() },
                zstd = { input -> object : FilterInputStream(input) { override fun close() {} } },
            )
        }

        assertThrows(IOException::class.java) {
            Oci.extractLayer(
                raw = ByteArrayInputStream(rawBytes),
                mediaType = "application/vnd.oci.image.layer.v1.tar+zstd",
                expectedDigest = digest,
                extractTar = { it.readBytes() },
                zstd = { input ->
                    object : FilterInputStream(input) {
                        override fun close(): Unit = throw IOException("zstd exited with 1")
                    }
                },
            )
        }
    }

    @Test fun totalLayerBytesSumsCompressedSizesAndIsNullWhenAnyIsMissing() {
        fun layers(vararg sizes: Long?) = org.json.JSONArray().also { a ->
            sizes.forEach { a.put(JSONObject().apply { if (it != null) put("size", it) }) }
        }
        assertEquals(31_000_000L, Oci.totalLayerBytes(layers(1_000_000, 30_000_000)))
        assertEquals(5L, Oci.totalLayerBytes(layers(5)))
        assertNull(Oci.totalLayerBytes(layers(1_000, null)))
        assertNull(Oci.totalLayerBytes(layers(1_000, 0)))
        assertNull(Oci.totalLayerBytes(org.json.JSONArray()))
    }

    @Test fun layerReadProgressCountsTheWholeBlobEvenWhenTheTarStopsEarly() {
        val blob = ByteArray(200_000) { (it % 251).toByte() }
        val digest = "sha256:" + MessageDigest.getInstance("SHA-256").digest(blob).joinToString("") { "%02x".format(it) }
        val seen = mutableListOf<Long>()
        val counted = JobProgressCore.CountingInputStream(ByteArrayInputStream(blob)) { seen += it }
        Oci.extractLayer(counted, "application/vnd.oci.image.layer.v1.tar", digest, { input -> input.read(ByteArray(10)) })
        assertEquals(blob.size.toLong(), seen.last())
        assertTrue("running totals only grow", seen.zipWithNext().all { (a, b) -> b >= a })
    }
}
