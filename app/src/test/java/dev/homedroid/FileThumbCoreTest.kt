package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class FileThumbCoreTest {
    @Test fun allowlistsRasterImagesAndVideosOnly() {
        for (name in listOf("photo.jpg", "PHOTO.JPEG", "pic.png", "anim.gif", "a.webp", "b.bmp", "c.heic", "d.heif", "e.avif")) {
            assertEquals(name, FileThumbCore.MediaKind.IMAGE, FileThumbCore.classify(name))
            assertTrue(name, FileThumbCore.isSupported(name))
        }
        for (name in listOf("clip.mp4", "CLIP.M4V", "movie.mkv", "v.webm", "cam.mov", "old.avi", "phone.3gp", "legacy.wmv")) {
            assertEquals(name, FileThumbCore.MediaKind.VIDEO, FileThumbCore.classify(name))
            assertTrue(name, FileThumbCore.isSupported(name))
        }
    }

    @Test fun rejectsSvgScriptsDocumentsAmbiguousAndUnknownTypes() {
        for (name in listOf(
            "icon.svg", "ICON.SVG", "vector.svgz", "photo.jpg.svg", "index.html", "page.xhtml", "doc.xml",
            "app.ts", "notes.txt", "archive.zip", "app.apk", "song.mp3", "doc.pdf", "README", ".jpg",
            "trailing.", "", "dir/noext", "evil.jpg.html",
        )) {
            assertNull(name, FileThumbCore.classify(name))
            assertFalse(name, FileThumbCore.isSupported(name))
        }
    }

    @Test fun sourceSizeGuardsEmptyAndOversizedImages() {
        assertFalse(FileThumbCore.isSafeSourceSize(FileThumbCore.MediaKind.IMAGE, 0L))
        assertFalse(FileThumbCore.isSafeSourceSize(FileThumbCore.MediaKind.IMAGE, -5L))
        assertTrue(FileThumbCore.isSafeSourceSize(FileThumbCore.MediaKind.IMAGE, FileThumbCore.MAX_SOURCE_BYTES_IMAGE))
        assertFalse(FileThumbCore.isSafeSourceSize(FileThumbCore.MediaKind.IMAGE, FileThumbCore.MAX_SOURCE_BYTES_IMAGE + 1L))
        assertFalse(FileThumbCore.isSafeSourceSize(FileThumbCore.MediaKind.VIDEO, 0L))
        assertTrue(FileThumbCore.isSafeSourceSize(FileThumbCore.MediaKind.VIDEO, 4L * 1024 * 1024 * 1024))
    }

    @Test fun dimensionGuardRejectsDecompressionBombsAndInvalidSizes() {
        assertTrue(FileThumbCore.isSafeDimensions(1, 1))
        assertTrue(FileThumbCore.isSafeDimensions(4000, 3000))
        assertTrue(FileThumbCore.isSafeDimensions(8000, 8000)) // 64 MP exact limit
        assertFalse(FileThumbCore.isSafeDimensions(8001, 8000))
        assertFalse(FileThumbCore.isSafeDimensions(10_000, 10_000)) // 100 MP bomb
        assertFalse(FileThumbCore.isSafeDimensions(FileThumbCore.MAX_SOURCE_DIMENSION + 1, 1))
        assertFalse(FileThumbCore.isSafeDimensions(1, FileThumbCore.MAX_SOURCE_DIMENSION + 1))
        assertFalse(FileThumbCore.isSafeDimensions(0, 100))
        assertFalse(FileThumbCore.isSafeDimensions(100, -1))
        assertFalse(FileThumbCore.isSafeDimensions(Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test fun inSampleSizeUsesPowersOfTwoWithoutUndersampling() {
        assertEquals(1, FileThumbCore.inSampleSize(0, 0))
        assertEquals(1, FileThumbCore.inSampleSize(100, 80))
        assertEquals(1, FileThumbCore.inSampleSize(256, 256))
        assertEquals(1, FileThumbCore.inSampleSize(300, 200))
        assertEquals(2, FileThumbCore.inSampleSize(512, 512))
        assertEquals(4, FileThumbCore.inSampleSize(1024, 1024))
        assertEquals(8, FileThumbCore.inSampleSize(4000, 3000))
        assertEquals(8, FileThumbCore.inSampleSize(4000, 400)) // wide panorama still downsampled
        assertEquals(8, FileThumbCore.inSampleSize(400, 4000)) // tall strip still downsampled
    }

    @Test fun scaledSizePreservesAspectRatioWithoutUpscaling() {
        assertEquals(200 to 100, FileThumbCore.scaledSize(200, 100))
        assertEquals(256 to 192, FileThumbCore.scaledSize(4000, 3000))
        assertEquals(192 to 256, FileThumbCore.scaledSize(3000, 4000))
        assertEquals(256 to 1, FileThumbCore.scaledSize(5000, 1))
        assertEquals(1 to 1, FileThumbCore.scaledSize(0, 200))
    }

    @Test fun exifOrientationTransformsAllEightValues() {
        assertEquals(FileThumbCore.OrientationTransform(0, false), FileThumbCore.exifOrientationTransform(0))
        assertEquals(FileThumbCore.OrientationTransform(0, false), FileThumbCore.exifOrientationTransform(1))
        assertEquals(FileThumbCore.OrientationTransform(0, true), FileThumbCore.exifOrientationTransform(2))
        assertEquals(FileThumbCore.OrientationTransform(180, false), FileThumbCore.exifOrientationTransform(3))
        assertEquals(FileThumbCore.OrientationTransform(180, true), FileThumbCore.exifOrientationTransform(4))
        assertEquals(FileThumbCore.OrientationTransform(90, true), FileThumbCore.exifOrientationTransform(5))
        assertEquals(FileThumbCore.OrientationTransform(90, false), FileThumbCore.exifOrientationTransform(6))
        assertEquals(FileThumbCore.OrientationTransform(270, true), FileThumbCore.exifOrientationTransform(7))
        assertEquals(FileThumbCore.OrientationTransform(270, false), FileThumbCore.exifOrientationTransform(8))
        assertEquals(FileThumbCore.OrientationTransform(0, false), FileThumbCore.exifOrientationTransform(99))
    }

    @Test fun rootTokenIsOpaqueDeterministicAndNormalizesTrailingSlashes() {
        val rawPath = "/storage/1234-ABCD/Android/data"
        val t1 = FileThumbCore.rootToken(rawPath)
        val t2 = FileThumbCore.rootToken("$rawPath///")
        val tOther = FileThumbCore.rootToken("/storage/5678-EFGH/Android/data")
        assertTrue(Regex("^[0-9a-f]{16}$").matches(t1))
        assertEquals(t1, t2)
        assertNotEquals(t1, tOther)
        assertFalse(t1.contains("1234"))
        assertFalse(t1.contains("storage"))
        assertFalse(t1.contains("/"))
        assertEquals(FileThumbCore.rootToken("/"), FileThumbCore.rootToken("///"))
        assertNotEquals(FileThumbCore.rootToken("/"), FileThumbCore.rootToken(""))
    }

    @Test fun cacheKeyIsSafeDeterministicAndDistinguishesMetadataAndDelimiters() {
        val phoneToken = FileThumbCore.rootToken("/storage/emulated/0")
        val homeToken = FileThumbCore.rootToken("/data/user/0/dev.homedroid/files/home")
        val k1 = FileThumbCore.cacheKey("phone", phoneToken, "DCIM/a.jpg", 123L, 456L)
        val k2 = FileThumbCore.cacheKey("phone", phoneToken, "/DCIM/a.jpg", 123L, 456L)
        assertEquals(k1, k2)
        assertEquals(64, k1.length)
        assertTrue(FileThumbCore.isCacheFileName(FileThumbCore.cacheFileName(k1)))
        assertFalse(FileThumbCore.isCacheFileName("../evil.jpg"))
        assertFalse(FileThumbCore.isCacheFileName("not-hex.jpg"))
        assertFalse(FileThumbCore.isCacheFileName("${k1}.png"))

        assertNotEquals(k1, FileThumbCore.cacheKey("phone", phoneToken, "DCIM/a.jpg", 124L, 456L))
        assertNotEquals(k1, FileThumbCore.cacheKey("phone", phoneToken, "DCIM/a.jpg", 123L, 457L))
        assertNotEquals(k1, FileThumbCore.cacheKey("home", homeToken, "DCIM/a.jpg", 123L, 456L))
        assertNotEquals(k1, FileThumbCore.cacheKey("phone", phoneToken, "DCIM/A.jpg", 123L, 456L))

        // Switching volume1 between two backing roots with identical metadata must yield distinct cache keys.
        val volAToken = FileThumbCore.rootToken("/storage/AAAA-1111")
        val volBToken = FileThumbCore.rootToken("/storage/BBBB-2222")
        assertNotEquals(
            FileThumbCore.cacheKey("volume1", volAToken, "DCIM/same.jpg", 1024L, 1_700_000_000_000L),
            FileThumbCore.cacheKey("volume1", volBToken, "DCIM/same.jpg", 1024L, 1_700_000_000_000L),
        )

        // Length-prefixing prevents delimiter smuggling collisions across rootId, rootToken, and relativePath.
        assertNotEquals(
            FileThumbCore.cacheKey("a|b", "t", "c", 1L, 2L),
            FileThumbCore.cacheKey("a", "b|t", "c", 1L, 2L),
        )
        assertNotEquals(
            FileThumbCore.cacheKey("a", "b|c", "d", 1L, 2L),
            FileThumbCore.cacheKey("a", "b", "c|d", 1L, 2L),
        )
        assertNotEquals(
            FileThumbCore.cacheKey("a|b", "c", "d", 1L, 2L),
            FileThumbCore.cacheKey("a", "b|c", "d", 1L, 2L),
        )
    }

    @Test fun evictionPlanRemovesOldestFirstWithinByteAndEntryBudgets() {
        val entries = listOf(
            FileThumbCore.CacheEntry("c.jpg", 40L, 300L),
            FileThumbCore.CacheEntry("a.jpg", 40L, 100L),
            FileThumbCore.CacheEntry("b.jpg", 40L, 200L),
            FileThumbCore.CacheEntry("d.jpg", 40L, 100L),
        )
        assertEquals(emptyList<String>(), FileThumbCore.evictionPlan(entries, maxBytes = 160L, maxEntries = 4))
        // Byte limit 100 requires deleting two 40-byte entries (oldest, tie-broken by name).
        assertEquals(listOf("a.jpg", "d.jpg"), FileThumbCore.evictionPlan(entries, maxBytes = 100L, maxEntries = 10))
        // Entry limit 2 also evicts oldest two even if bytes fit.
        assertEquals(listOf("a.jpg", "d.jpg"), FileThumbCore.evictionPlan(entries, maxBytes = 1_000L, maxEntries = 2))
        // Handles zero budgets and negative sizes safely.
        assertEquals(listOf("a.jpg", "d.jpg", "b.jpg", "c.jpg"), FileThumbCore.evictionPlan(entries, maxBytes = 0L, maxEntries = 0))
    }

    @Test fun responseHeadersContainSafeCachingAndNosniff() {
        assertEquals("image/jpeg", FileThumbCore.CONTENT_TYPE)
        val headers = FileThumbCore.responseHeaders()
        assertEquals("nosniff", headers["X-Content-Type-Options"])
        assertEquals("private, max-age=86400", headers["Cache-Control"])
        assertEquals("default-src 'none'; sandbox", headers["Content-Security-Policy"])
    }
}
