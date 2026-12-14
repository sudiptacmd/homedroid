package dev.homedroid

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Download rules for [Updater], kept free of Android so they can be tested. */
object UpdaterCore {
    /** Same ceiling as an APK uploaded from the browser. */
    const val MAX_APK_BYTES = 512L shl 20

    /** The release asset that lists the SHA-256 of every file of the release (`sha256sum` format). */
    const val SUMS_ASSET = "SHA256SUMS"
    const val MAX_SUMS_BYTES = 64 * 1024

    /** `<64 hex>  <name>` lines (a `*` before the name marks binary mode) as name to lower-case hash. */
    fun parseSums(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (line in text.lineSequence()) {
            val m = LINE.matchEntire(line.trim()) ?: continue
            out[m.groupValues[2]] = m.groupValues[1].lowercase()
        }
        return out
    }

    /** Throws if a download of [declared] bytes (-1 unknown) or [received] bytes so far is over the cap. */
    fun checkSize(declared: Long, received: Long, max: Long = MAX_APK_BYTES) {
        if (declared > max || received > max) throw IOException("The update is larger than ${max shr 20} MB; not downloading it")
    }

    /** Up to [max] bytes of [input] (API 26 has no readNBytes). */
    fun readCapped(input: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) {
            val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Checks [apk] against the release's [sums]. With no [sums] (a release that doesn't publish
     * them) there is nothing to compare and the signer check alone applies; with them, a missing
     * entry or a different hash fails.
     */
    fun verify(apk: File, apkName: String, sums: Map<String, String>?) {
        if (sums == null) return
        val want = sums[apkName] ?: throw IOException("SHA256SUMS has no entry for $apkName")
        if (sha256(apk) != want) throw IOException("The downloaded APK doesn't match the release's SHA256SUMS")
    }

    private val LINE = Regex("([0-9a-fA-F]{64}) [ *]?([^/\\\\ ][^/\\\\]*)")
}
