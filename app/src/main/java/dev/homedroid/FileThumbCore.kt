package dev.homedroid

import java.security.MessageDigest
import java.util.Locale

/**
 * Pure thumbnail rules for the web file browser (zero Android imports):
 * allowlisted raster image and video types (explicitly excluding SVG and unknown files),
 * bounded decode guards, SHA-256 cache keys, oldest-first cache eviction planning,
 * EXIF orientation mapping, and safe HTTP response headers.
 */
object FileThumbCore {
    enum class MediaKind { IMAGE, VIDEO }

    data class CacheEntry(val name: String, val sizeBytes: Long, val lastModifiedMs: Long)

    /**
     * Transform equivalent to an EXIF orientation value.
     * Apply rotation first (`postRotate(rotationDegrees)`), then horizontal flip
     * (`postScale(-1f, 1f)`) if [flipHorizontal] is true.
     */
    data class OrientationTransform(val rotationDegrees: Int, val flipHorizontal: Boolean)

    const val MAX_THUMB_PX = 256
    const val JPEG_QUALITY = 80
    const val MAX_SOURCE_DIMENSION = 16_384
    const val MAX_SOURCE_PIXELS = 64_000_000L
    const val MAX_SOURCE_BYTES_IMAGE = 64L * 1024 * 1024
    const val MAX_CACHE_BYTES = 32L * 1024 * 1024
    const val MAX_CACHE_ENTRIES = 1_000
    const val MAX_CONCURRENT_DECODES = 2

    const val CONTENT_TYPE = "image/jpeg"
    const val CACHE_CONTROL = "private, max-age=86400"
    const val CSP = "default-src 'none'; sandbox"

    /** Raster image extensions only. Vector/markup types (e.g. `.svg`, `.svgz`) are intentionally excluded. */
    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")

    /** Video extensions supported by Android's `MediaMetadataRetriever`. `.ts` is excluded (ambiguous with TypeScript). */
    val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "3gp", "wmv")

    private val CACHE_FILE_RE = Regex("^[0-9a-f]{64}\\.jpg$")

    /** Normalized lowercase extension without the dot, or null for dotfiles/extensionless/trailing-dot names. */
    fun extensionOf(fileName: String): String? {
        val base = fileName.substringAfterLast('/')
        val dot = base.lastIndexOf('.')
        if (dot <= 0 || dot == base.length - 1) return null
        return base.substring(dot + 1).lowercase(Locale.ROOT)
    }

    /** Classifies [fileName] into [MediaKind.IMAGE] or [MediaKind.VIDEO], or null if thumbnails are disallowed. */
    fun classify(fileName: String): MediaKind? {
        val ext = extensionOf(fileName) ?: return null
        return when (ext) {
            in IMAGE_EXTENSIONS -> MediaKind.IMAGE
            in VIDEO_EXTENSIONS -> MediaKind.VIDEO
            else -> null
        }
    }

    fun isSupported(fileName: String): Boolean = classify(fileName) != null

    /** True when the file byte size is non-empty and within the safety bound for its [kind]. */
    fun isSafeSourceSize(kind: MediaKind, sizeBytes: Long): Boolean = when (kind) {
        MediaKind.IMAGE -> sizeBytes in 1L..MAX_SOURCE_BYTES_IMAGE
        MediaKind.VIDEO -> sizeBytes > 0L
    }

    /** Rejects non-positive, absurdly wide/tall, or high-pixel-count inputs (decompression-bomb guard). */
    fun isSafeDimensions(
        width: Int,
        height: Int,
        maxDimension: Int = MAX_SOURCE_DIMENSION,
        maxPixels: Long = MAX_SOURCE_PIXELS,
    ): Boolean = width in 1..maxDimension &&
        height in 1..maxDimension &&
        width.toLong() * height.toLong() <= maxPixels

    /**
     * Power-of-2 `BitmapFactory.Options.inSampleSize` so the decoded image stays large enough
     * for [maxThumbPx] on its longer edge while shedding excess resolution before allocation.
     */
    fun inSampleSize(srcWidth: Int, srcHeight: Int, maxThumbPx: Int = MAX_THUMB_PX): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxThumbPx <= 0) return 1
        var sample = 1
        val halfW = srcWidth / 2
        val halfH = srcHeight / 2
        while (sample < (1 shl 30) && (halfW / sample >= maxThumbPx || halfH / sample >= maxThumbPx)) {
            sample *= 2
        }
        return sample
    }

    /** Target thumbnail dimensions fitting inside `[maxThumbPx] x [maxThumbPx]` without upscaling. */
    fun scaledSize(srcWidth: Int, srcHeight: Int, maxThumbPx: Int = MAX_THUMB_PX): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0 || maxThumbPx <= 0) return 1 to 1
        val longest = maxOf(srcWidth, srcHeight)
        if (longest <= maxThumbPx) return srcWidth to srcHeight
        val scale = maxThumbPx.toDouble() / longest.toDouble()
        val w = Math.round(srcWidth * scale).toInt().coerceIn(1, maxThumbPx)
        val h = Math.round(srcHeight * scale).toInt().coerceIn(1, maxThumbPx)
        return w to h
    }

    /** Maps EXIF orientation values 1..8 to a rotate-then-horizontal-flip transform. */
    fun exifOrientationTransform(orientation: Int): OrientationTransform = when (orientation) {
        2 -> OrientationTransform(0, true)    // FLIP_HORIZONTAL
        3 -> OrientationTransform(180, false) // ROTATE_180
        4 -> OrientationTransform(180, true)  // FLIP_VERTICAL
        5 -> OrientationTransform(90, true)   // TRANSPOSE
        6 -> OrientationTransform(90, false)  // ROTATE_90
        7 -> OrientationTransform(270, true)  // TRANSVERSE
        8 -> OrientationTransform(270, false) // ROTATE_270
        else -> OrientationTransform(0, false)
    }

    /** Opaque 64-bit hex token derived from a backing root path without exposing the path itself. */
    fun rootToken(backingPath: String): String {
        val trimmed = backingPath.trimEnd('/')
        val norm = if (trimmed.isEmpty() && backingPath.isNotEmpty()) "/" else trimmed
        return sha256Hex("root:${norm.length}:$norm").substring(0, 16)
    }

    /** Collision-safe SHA-256 hex digest over length-prefixed root, backing-root token, path, file size, and mtime. */
    fun cacheKey(
        rootId: String,
        rootToken: String,
        relativePath: String,
        fileSize: Long,
        lastModifiedMs: Long,
    ): String {
        val normPath = relativePath.trimStart('/')
        val payload = "${rootId.length}:$rootId|${rootToken.length}:$rootToken|${normPath.length}:$normPath|$fileSize|$lastModifiedMs"
        return sha256Hex(payload)
    }

    private fun sha256Hex(payload: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) append("%02x".format(Locale.ROOT, b))
        }
    }

    fun cacheFileName(key: String): String = "$key.jpg"

    fun isCacheFileName(name: String): Boolean = CACHE_FILE_RE.matches(name)

    /**
     * Returns cache filenames to delete (oldest `lastModifiedMs` first, then lexicographical name)
     * so the remaining set fits within [maxBytes] and [maxEntries].
     */
    fun evictionPlan(
        entries: List<CacheEntry>,
        maxBytes: Long = MAX_CACHE_BYTES,
        maxEntries: Int = MAX_CACHE_ENTRIES,
    ): List<String> {
        val byteCap = maxBytes.coerceAtLeast(0L)
        val entryCap = maxEntries.coerceAtLeast(0)
        var remainingBytes = entries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        var remainingCount = entries.size
        if (remainingBytes <= byteCap && remainingCount <= entryCap) return emptyList()
        val victims = ArrayList<String>()
        for (entry in entries.sortedWith(compareBy<CacheEntry>({ it.lastModifiedMs }, { it.name }))) {
            if (remainingBytes <= byteCap && remainingCount <= entryCap) break
            victims.add(entry.name)
            remainingBytes -= entry.sizeBytes.coerceAtLeast(0L)
            remainingCount--
        }
        return victims
    }

    /** Standard security and caching headers for thumbnail responses. */
    fun responseHeaders(cacheControl: String = CACHE_CONTROL): Map<String, String> = mapOf(
        "X-Content-Type-Options" to "nosniff",
        "Cache-Control" to cacheControl,
        "Content-Security-Policy" to CSP,
    )
}
