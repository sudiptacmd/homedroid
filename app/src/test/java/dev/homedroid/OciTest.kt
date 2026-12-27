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

    @Test fun imageConfigCachesReplacesInvalidatesAndEvictsOnDelete() {
        val dir = tmp.newFolder("img-cache")
        val cfgFile = File(dir, Oci.CONFIG_FILE)
        assertNull(ImageConfig.read(dir))

        cfgFile.writeText("""{"Entrypoint":["/a"],"Cmd":["1"],"Env":["K=v1"],"WorkingDir":"/w1"}""")
        val first = ImageConfig.read(dir)!!
        assertSame(first, ImageConfig.read(dir))

        val tmpFile = File(dir, Oci.CONFIG_FILE + ".tmp")
        tmpFile.writeText("""{"Entrypoint":["/b"],"Cmd":["2"],"Env":["K=v2"],"WorkingDir":"/w2"}""")
        assertTrue(tmpFile.renameTo(cfgFile))
        val updated = ImageConfig.read(dir)!!
        assertNotSame(first, updated)
        assertEquals(listOf("/b"), updated.entrypoint)
        assertEquals("/w2", updated.workdir)

        ImageConfig.invalidate(dir)
        assertNotSame(updated, ImageConfig.read(dir))

        assertTrue(cfgFile.delete())
        assertNull(ImageConfig.read(dir))
    }

    @Test fun imageConfigConcurrentReadsAndInvalidationsAreThreadSafe() {
        val dir = tmp.newFolder("img-concurrent")
        File(dir, Oci.CONFIG_FILE).writeText(
            """{"Entrypoint":["/srv"],"Cmd":["--ok"],"Env":["A=1","B=2"],"WorkingDir":"/app"}"""
        )
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val tasks = (0 until 8).map { idx ->
                java.util.concurrent.Callable {
                    repeat(200) { iter ->
                        if (idx == 0 && iter % 20 == 0) ImageConfig.invalidate(dir)
                        val cfg = ImageConfig.read(dir)!!
                        assertEquals(listOf("/srv"), cfg.entrypoint)
                        assertEquals(mapOf("A" to "1", "B" to "2"), cfg.env)
                    }
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun referencesWithTagsAndDigestsParse() {
        val d = "sha256:" + "a".repeat(64)
        fun check(ref: String, registry: String, repo: String, reference: String) {
            val r = Oci.parse(ref)
            assertEquals(ref, listOf(registry, repo, reference), listOf(r.registry, r.repo, r.reference))
        }
        check("ghcr.io/immich-app/immich-server:v3.2.4@$d", "ghcr.io", "immich-app/immich-server", d)
        check("ghcr.io/immich-app/immich-server@$d", "ghcr.io", "immich-app/immich-server", d)
        check("ghcr.io/immich-app/immich-server:v3.2.4", "ghcr.io", "immich-app/immich-server", "v3.2.4")
        check("postgres", "registry-1.docker.io", "library/postgres", "latest")
        check("postgres:16@$d", "registry-1.docker.io", "library/postgres", d)
        check("localhost:5000/app:1@$d", "localhost:5000", "app", d)
    }

    @Test fun manifestsMustMatchTheirDigest() {
        val bytes = """{"schemaVersion":2}""".toByteArray()
        val good = "sha256:" + java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertArrayEquals(bytes, Oci.verified(bytes, good))
        assertArrayEquals("no digest expected: unchecked", bytes, Oci.verified(bytes, null))
        assertThrows(IOException::class.java) { Oci.verified(bytes + ' '.code.toByte(), good) }
        assertThrows(IOException::class.java) { Oci.verified(bytes, "md5:abc") }
    }

    @Test fun pinningACatalogTagDoesNotCountAsANewImage() {
        val d = "@sha256:" + "b".repeat(64)
        val tag = "ghcr.io/immich-app/immich-server:v3.2.4"
        assertTrue(Oci.sameImage(tag, tag + d))
        assertTrue(Oci.sameImage(tag + d, tag + d))
        assertFalse("a new tag is a new image", Oci.sameImage("ghcr.io/immich-app/immich-server:v3.2.3", tag + d))
        assertFalse(Oci.sameImage(null, tag))
        assertFalse("a re-pinned digest under the same tag is a new image", Oci.sameImage(tag + "@sha256:" + "c".repeat(64), tag + d))
        assertFalse("bare digests must match exactly", Oci.sameImage("app@sha256:" + "c".repeat(64), "app$d"))
        assertEquals("v3.2.4", AppUpdatesCore.shortImageVersion(tag + d))
        assertEquals(AppUpdatesCore.STATUS_CURRENT, AppUpdatesCore.checkOci(mapOf("server" to tag + d), mapOf("server" to tag), 1).status)
    }

    // --- the digest recorded at install and the one an update check resolves --------------------

    private fun manifestBytes(config: Char) =
        """{"schemaVersion":2,"config":{"digest":"sha256:${config.toString().repeat(64)}"},"layers":[]}""".toByteArray()

    private fun indexBytes(vararg children: Pair<String, ByteArray>) = JSONObject().put("manifests", org.json.JSONArray().apply {
        for ((arch, bytes) in children) put(JSONObject().put("digest", Oci.sha256(bytes))
            .put("platform", JSONObject().put("os", "linux").put("architecture", arch)))
    }).toString().toByteArray()

    /** A registry holding [tag] plus every child by its digest; [header] is what it claims for the tag. */
    private fun resolve(tag: ByteArray, vararg children: ByteArray, header: String? = null): String =
        Oci.platformManifest("latest", "arm64", "app") { ref ->
            if (ref == "latest") tag to header else children.first { Oci.sha256(it) == ref } to ref
        }.second

    private fun status(installed: String, remote: String) = AppUpdatesCore.checkOciRemote(
        mapOf("server" to "app:latest"), mapOf("server" to "app:latest"), mapOf("server" to installed), mapOf("server" to remote), 1,
    ).status

    @Test fun singleManifestTagsAreComparedByTheirOwnBytes() {
        val v1 = manifestBytes('a')
        val installed = resolve(v1)
        assertEquals(Oci.sha256(v1), installed)
        assertEquals("a matching header changes nothing", installed, resolve(v1, header = installed))
        assertEquals(AppUpdatesCore.STATUS_CURRENT, status(installed, resolve(v1)))
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, status(installed, resolve(manifestBytes('b'))))
    }

    @Test fun multiArchTagsAreComparedByThisPhonesManifest() {
        val arm = manifestBytes('a'); val amd = manifestBytes('c')
        val installed = resolve(indexBytes("arm64" to arm, "amd64" to amd), arm)
        assertEquals(Oci.sha256(arm), installed)
        // Another platform being rebuilt is not an update for this one.
        val amdRebuilt = manifestBytes('d')
        assertEquals(AppUpdatesCore.STATUS_CURRENT, status(installed, resolve(indexBytes("arm64" to arm, "amd64" to amdRebuilt), arm)))
        val armRebuilt = manifestBytes('b')
        assertEquals(AppUpdatesCore.STATUS_OUTDATED, status(installed, resolve(indexBytes("arm64" to armRebuilt, "amd64" to amd), armRebuilt)))
    }

    @Test fun aRegistryCannotNameADigestItsBytesDoNotHave() {
        val v1 = manifestBytes('a')
        val other = "sha256:" + "f".repeat(64)
        assertThrows(IOException::class.java) { resolve(v1, header = other) }
        assertThrows(IOException::class.java) { Oci.platformManifest(other, "arm64", "app") { v1 to null } }
        val index = indexBytes("arm64" to v1)
        assertThrows(IOException::class.java) {
            Oci.platformManifest("latest", "arm64", "app") { ref -> if (ref == "latest") index to null else manifestBytes('b') to null }
        }
    }

    @Test fun catalogImagesInstalledByAnOlderVersionStayCurrent() {
        // Older versions recorded the config digest for single manifests; the catalog compares references only.
        val dir = tmp.newFolder("installed")
        val ref = "ghcr.io/org/app:1.0"
        val pinned = "$ref@sha256:" + "b".repeat(64)
        File(dir, Oci.CONFIG_FILE).writeText("{}")
        Oci.writeMeta(dir, ref, "sha256:" + "a".repeat(64))
        assertTrue(Oci.isUpToDate(dir, ref))
        assertTrue(Oci.isUpToDate(dir, pinned))
        assertEquals(AppUpdatesCore.STATUS_CURRENT,
            AppUpdatesCore.checkOci(mapOf("server" to pinned), mapOf("server" to Oci.installedRef(dir)), 1).status)
    }

    @Test fun addingADigestToAUserImageLetsTheDigestsDecide() {
        val d = "sha256:" + "a".repeat(64)
        val got = AppUpdatesCore.checkOciRemote(
            mapOf("server" to "app:1@$d"), mapOf("server" to "app:1"), mapOf("server" to d), mapOf("server" to d), 1)
        assertEquals(AppUpdatesCore.STATUS_CURRENT, got.status)
    }

    private fun image(path: String, ref: String) = File(tmp.root, path).apply {
        mkdirs()
        File(this, Oci.CONFIG_FILE).writeText("{}")
        Oci.writeMeta(this, ref, "sha256:1234")
    }

    @Test fun replaceImageSwapsAndDeletesTheOldImageLast() {
        val dest = image("app", "app:1")
        val partial = image("app.partial", "app:2")
        var completeWhenDeleting = false
        Oci.replaceImage(partial, dest) {
            if (it.exists()) completeWhenDeleting = Oci.installedRef(dest) == "app:2"
            it.deleteRecursively()
        }
        assertTrue(completeWhenDeleting)
        assertEquals("app:2", Oci.installedRef(dest))
        assertFalse(File(tmp.root, "app.old").exists())
    }

    @Test fun recoverRestoresTheOldImageWhenAPullDiedBetweenTheRenames() {
        image("app.old", "app:1")
        image("app.partial", "app:2")
        val dest = File(tmp.root, "app")
        assertNotNull(ImageConfig.read(dest))
        assertEquals("app:1", Oci.installedRef(dest))
        assertFalse(File(tmp.root, "app.old").exists())
    }

    @Test fun recoverDoesNotBringBackARemovedImage() {
        image("app.old", "app:1")
        val dest = File(tmp.root, "app")
        Oci.recover(dest)
        assertFalse(dest.exists())
    }
}
