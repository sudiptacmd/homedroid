package dev.homedroid

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * netbirdd (native/build-netbird.sh). Not in the APK, like [LlamaRuntime]: downloaded from this
 * version's GitHub release when NetBird is turned on, and accepted only if it matches the hash
 * the APK was built with (assets/netbird-runtime.json). Runs through the system's dynamic linker,
 * since Android won't execve() a file in app storage.
 */
class NetBirdRuntime(context: Context) {
    private val ctx: Context = context.applicationContext
    val dir = File(ctx.filesDir, "netbird-runtime")
    val bin = File(dir, "netbirdd")
    private val stamp = File(dir, ".sha256")

    private val abi: String = File(ctx.applicationInfo.nativeLibraryDir).name.let {
        when (it) { "arm64" -> "arm64-v8a"; "arm" -> "armeabi-v7a"; else -> it }
    }

    /** This build's binary for this phone, or null (a build made without it). */
    val bundle: JSONObject? = try {
        JSONObject(ctx.assets.open("netbird-runtime.json").use { it.readBytes().toString(Charsets.UTF_8) })
            .optJSONObject("abis")?.optJSONObject(abi)
    } catch (_: IOException) { null }

    val supported get() = bundle != null
    /** Installed and the one this version of the app was built with. */
    val ready get() = bin.isFile && stamp.isFile && stamp.readText().trim() == bundle?.optString("sha256")

    /** Downloads this version's binary from GitHub; returns an error, or null. */
    fun download(): String? {
        val b = bundle ?: return "This build has no NetBird for this phone's CPU"
        val version = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        val url = "https://github.com/$REPO/releases/download/v$version/${b.getString("file")}"
        val tmp = File(ctx.cacheDir, "netbird-runtime.tar.gz")
        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 60_000 }
            try {
                if (conn.responseCode != 200) return "Couldn't download NetBird (HTTP ${conn.responseCode}) from $url"
                conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            } finally { conn.disconnect() }
            return install(tmp, b.optString("sha256"))
        } catch (e: IOException) {
            return "Couldn't download NetBird: ${e.message}"
        } finally { tmp.delete() }
    }

    /** Checks [tgz] against [want] and unpacks it beside [dir], swapping it in only when complete. */
    @Synchronized private fun install(tgz: File, want: String): String? {
        val got = MessageDigest.getInstance("SHA-256").let { md ->
            tgz.inputStream().use { s -> val buf = ByteArray(1 shl 16); while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
            md.digest().joinToString("") { "%02x".format(it) }
        }
        if (got != want) return "That NetBird binary doesn't belong to this version of Homedroid (checksum mismatch)"
        val next = File(ctx.filesDir, "netbird-runtime.new")
        next.deleteRecursively()
        GZIPInputStream(tgz.inputStream().buffered(), 1 shl 16).use { Tar(next).extract(it) }
        if (!File(next, "netbirdd").isFile) { next.deleteRecursively(); return "The NetBird archive has no netbirdd" }
        File(next, ".sha256").writeText(want)
        val old = File(ctx.filesDir, "netbird-runtime.old")
        old.deleteRecursively()
        if (dir.exists() && !dir.renameTo(old)) return "Couldn't replace the old NetBird binary"
        if (!next.renameTo(dir)) return "Couldn't install NetBird"
        old.deleteRecursively()
        return null
    }

    /** The linker that runs [bin] on this phone. */
    val linker get() = if (abi == "armeabi-v7a") "/system/bin/linker" else "/system/bin/linker64"

    companion object {
        private const val REPO = "sudiptacmd/homedroid"
    }
}
