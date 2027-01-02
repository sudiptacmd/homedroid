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
     * entry or a different hash fails. An unattended install passes [requireSums]: it never
     * installs what it cannot check.
     */
    fun verify(apk: File, apkName: String, sums: Map<String, String>?, requireSums: Boolean = false) {
        if (sums == null) {
            if (requireSums) throw IOException("This release has no SHA256SUMS, so it isn't installed automatically")
            return
        }
        val want = sums[apkName] ?: throw IOException("SHA256SUMS has no entry for $apkName")
        if (sha256(apk) != want) throw IOException("The downloaded APK doesn't match the release's SHA256SUMS")
    }

    /** Android 12 (API 31) added SessionParams.setRequireUserAction. */
    const val SILENT_MIN_SDK = 31
    const val CHECK_EVERY_MS = 24 * 3600_000L

    /** Whether to ask Android to skip its confirmation: only when the user turned the setting on, and only where it exists. */
    fun requestSilent(sdk: Int, setting: Boolean) = setting && sdk >= SILENT_MIN_SDK

    /** Whether this Android version can install updates without a prompt at all (the setting is hidden below this). */
    fun silentSupported(sdk: Int) = sdk >= SILENT_MIN_SDK

    /** The daily automatic check runs only with both settings on, and at most once every 24 hours. */
    fun autoCheckDue(sdk: Int, silentSetting: Boolean, autoSetting: Boolean, nowMs: Long, lastMs: Long): Boolean =
        autoSetting && requestSilent(sdk, silentSetting) && (lastMs <= 0 || nowMs < lastMs || nowMs - lastMs >= CHECK_EVERY_MS)

    /**
     * Why an install of Homedroid must not start or be committed, or null. Android kills the app
     * to install it, which would cut a running job (restore, move, install) off mid-write.
     */
    fun installRefusal(updaterBusy: Boolean, jobRunning: Boolean): String? = when {
        updaterBusy -> "An update is already in progress"
        jobRunning -> "Another job is running; wait for it to finish"
        else -> null
    }

    /**
     * Why an unattended install of release [latest] over [installed] must not start, or null.
     * [sumsUrl] is the release's SHA256SUMS download: without it nothing can be verified.
     */
    fun autoInstallRefusal(latest: String, installed: String, sumsUrl: String?, apkUrl: String?): String? = when {
        apkUrl.isNullOrEmpty() -> "The latest release has no APK for this phone"
        !newer(latest, installed) -> "The latest release isn't newer than the installed version"
        sumsUrl.isNullOrEmpty() -> "The latest release has no SHA256SUMS"
        else -> null
    }

    /** True when the downloaded APK is older than the installed app (Android would refuse it too). */
    fun isDowngrade(candidateCode: Long, installedCode: Long) = candidateCode < installedCode

    /** The APK must be signed by exactly the installed app's keys; an APK with no readable signer never matches. */
    fun sameSigners(candidate: Set<String>, installed: Set<String>) = candidate.isNotEmpty() && candidate == installed

    /** What the dashboard shows while Android waits for a tap: "silent-declined" when the user asked for no prompt and Android wants one anyway. */
    fun confirmReason(silentRequested: Boolean) = if (silentRequested) "silent-declined" else "manual"

    /** "0.8.10" > "0.8.9"; a pre-release suffix only breaks ties. */
    fun newer(a: String, b: String): Boolean {
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val (x, y) = parts(a) to parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return '-' in b && '-' !in a
    }

    private val LINE = Regex("([0-9a-fA-F]{64}) [ *]?([^/\\\\ ][^/\\\\]*)")
}
