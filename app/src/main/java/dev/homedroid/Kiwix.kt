package dev.homedroid

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Network I/O for the Kiwix ZIM library manager: fetches the official OPDS v2 catalog
 * on demand and downloads selected .zim archives atomically through [Jobs].
 */
object Kiwix {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5
    private const val USER_AGENT = "Homedroid"
    private val downloader = Executors.newSingleThreadExecutor()

    fun fetchCatalog(query: String?, lang: String?, count: Int = KiwixCore.DEFAULT_COUNT): KiwixCore.CatalogResult {
        val url = KiwixCore.buildCatalogUrl(query, lang, count)
        val conn = openFollowingRedirects(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Kiwix library returned HTTP $code")
            val xml = conn.inputStream.bufferedReader().use { it.readText() }
            return KiwixCore.parseCatalogXml(xml)
        } finally {
            conn.disconnect()
        }
    }

    fun startDownload(dir: File, req: KiwixCore.DownloadRequest) = startDownloads(dir, listOf(req))

    fun startDownloads(dir: File, items: List<KiwixCore.DownloadRequest>) {
        if (items.isEmpty()) return
        val jobTitle = if (items.size == 1) "Downloading ${items[0].title}"
        else "Downloading ${items.size} ZIM archives"
        Jobs.begin(jobTitle)
        downloader.execute {
            val failures = mutableListOf<String>()
            var succeeded = 0
            try {
                if (!dir.exists() && !dir.mkdirs()) {
                    throw IOException("Could not create ZIM library folder: ${dir.absolutePath}")
                }
                val canonicalDir = dir.canonicalFile
                for ((idx, req) in items.withIndex()) {
                    if (items.size > 1) {
                        Jobs.step("Downloading (${idx + 1}/${items.size}): ${req.title}")
                    }
                    try {
                        downloadOne(dir, canonicalDir, req)
                        succeeded++
                    } catch (e: Exception) {
                        val msg = e.message ?: "Download failed"
                        failures += "${req.filename}: $msg"
                        Jobs.line("Failed ${req.filename}: $msg")
                    }
                }
                if (failures.isEmpty()) {
                    Jobs.finish(null)
                } else if (items.size == 1) {
                    Jobs.finish(failures[0].substringAfter(": ", failures[0]))
                } else {
                    Jobs.finish("$succeeded of ${items.size} downloaded; failed: ${failures.joinToString("; ")}")
                }
            } catch (e: Exception) {
                Jobs.finish(e.message ?: "Download failed")
            }
        }
    }

    private fun downloadOne(dir: File, canonicalDir: File, req: KiwixCore.DownloadRequest) {
        val part = File(dir, "${req.filename}.part")
        val dest = File(dir, req.filename)
        var conn: HttpURLConnection? = null
        try {
            if (dest.canonicalFile.parentFile != canonicalDir) {
                throw IllegalArgumentException("Path escapes ZIM library")
            }
            Jobs.line("Source: ${req.url}")
            Jobs.line("Target: ${dest.name}")
            conn = openFollowingRedirects(req.url)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Download server returned HTTP $code")
            val total = conn.contentLengthLong
            if (total > 0) {
                val free = dir.usableSpace
                if (free in 1 until (total + 16L * 1024 * 1024)) {
                    throw IOException("Not enough free space (${formatMb(free)} free, needs ${formatMb(total)})")
                }
            }
            var downloaded = 0L
            var lastLoggedPct = -1
            var lastLoggedBytes = 0L
            val buf = ByteArray(64 * 1024)
            conn.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        if (total > 0) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct >= lastLoggedPct + 10 || pct == 100) {
                                lastLoggedPct = pct
                                Jobs.line("Progress: $pct% (${formatMb(downloaded)} / ${formatMb(total)})")
                            }
                        } else if (downloaded - lastLoggedBytes >= 10L * 1024 * 1024) {
                            lastLoggedBytes = downloaded
                            Jobs.line("Downloaded ${formatMb(downloaded)}…")
                        }
                    }
                }
            }
            if (downloaded <= 0L) throw IOException("Downloaded file is empty")
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) {
                part.copyTo(dest, overwrite = true)
                part.delete()
            }
            Jobs.line("Saved ${dest.name} (${formatMb(downloaded)}). Kiwix will index it automatically.")
        } catch (e: Exception) {
            part.delete()
            throw e
        } finally {
            conn?.disconnect()
        }
    }

    private fun openConnection(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", USER_AGENT)
        }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var current = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            val conn = openConnection(current)
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("Redirect without Location header")
                val next = URL(URL(current), loc).toString()
                val proto = URL(next).protocol.lowercase()
                if (proto != "https" && proto != "http") {
                    throw IOException("Unsupported redirect protocol: $proto")
                }
                current = next
                continue
            }
            return conn
        }
        throw IOException("Too many redirects while downloading ZIM archive")
    }

    private fun formatMb(bytes: Long): String =
        if (bytes >= 1024L * 1024 * 1024) String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        else String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
