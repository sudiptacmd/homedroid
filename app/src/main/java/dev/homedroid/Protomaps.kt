package dev.homedroid

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Network + extraction runner for Protomaps offline maps:
 * searches places worldwide via Nominatim (or returns curated countries/states/cities),
 * resolves the latest official Protomaps daily planet archive, and extracts each selected
 * bounding box via `/usr/local/bin/pmtiles extract` through [Jobs].
 */
object Protomaps {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val USER_AGENT = "Homedroid/1.1.0 (https://github.com/sudiptacmd/homedroid)"
    private val worker = Executors.newSingleThreadExecutor()

    fun fetchCatalog(query: String?, kind: String?): List<ProtomapsCore.MapEntry> {
        val cleanQ = query?.trim().orEmpty()
        if (cleanQ.isEmpty()) return ProtomapsCore.curatedEntries(kind)
        val url = ProtomapsCore.buildSearchUrl(cleanQ)
        val json = httpGetText(url)
        return ProtomapsCore.parseNominatimJson(json, kind)
    }

    fun fetchLatestPlanetUrl(): String {
        val json = httpGetText(ProtomapsCore.BUILDS_URL)
        return ProtomapsCore.parseBuildsJson(json)
    }

    fun startDownloads(alpine: Alpine, dir: File, items: List<ProtomapsCore.ExtractRequest>) {
        if (items.isEmpty()) return
        val jobTitle = if (items.size == 1) "Downloading map: ${items[0].title}"
        else "Downloading ${items.size} offline maps"
        Jobs.begin(jobTitle)
        worker.execute {
            val failures = mutableListOf<String>()
            var succeeded = 0
            try {
                if (!dir.exists() && !dir.mkdirs()) {
                    throw IOException("Could not create Maps library folder: ${dir.absolutePath}")
                }
                val canonicalDir = dir.canonicalFile
                Jobs.line("Resolving latest Protomaps planet build…")
                val planetUrl = fetchLatestPlanetUrl()
                Jobs.line("Source: $planetUrl")

                for ((idx, req) in items.withIndex()) {
                    if (items.size > 1) {
                        Jobs.step("Extracting (${idx + 1}/${items.size}): ${req.title}")
                    }
                    try {
                        extractOne(alpine, dir, canonicalDir, planetUrl, req)
                        succeeded++
                    } catch (e: Exception) {
                        val msg = e.message ?: "Extraction failed"
                        failures += "${req.filename}: $msg"
                        Jobs.line("Failed ${req.filename}: $msg")
                    }
                }
                if (failures.isEmpty()) {
                    Jobs.finish(null)
                } else if (items.size == 1) {
                    Jobs.finish(failures[0].substringAfter(": ", failures[0]))
                } else {
                    Jobs.finish("$succeeded of ${items.size} extracted; failed: ${failures.joinToString("; ")}")
                }
            } catch (e: Exception) {
                Jobs.finish(e.message ?: "Map download failed")
            }
        }
    }

    private fun extractOne(
        alpine: Alpine,
        dir: File,
        canonicalDir: File,
        planetUrl: String,
        req: ProtomapsCore.ExtractRequest,
    ) {
        val dest = File(dir, req.filename)
        if (dest.canonicalFile.parentFile != canonicalDir) {
            throw IllegalArgumentException("Path escapes Maps library")
        }
        val tmpGuestDir = "/tmp/homedroid-pmtiles-extract"
        val tmpGuestFile = "$tmpGuestDir/${req.filename}.part"
        val tmpHostFile = File(alpine.root, "tmp/homedroid-pmtiles-extract/${req.filename}.part")
        val bboxArg = req.bbox.toCliArg()
        Jobs.line("Region: ${req.title} (bbox=$bboxArg, maxzoom=${req.maxZoom})")
        val script = """
            set -e
            mkdir -p '$tmpGuestDir'
            rm -f '$tmpGuestFile'
            /usr/local/bin/pmtiles extract '$planetUrl' '$tmpGuestFile' --bbox='$bboxArg' --maxzoom=${req.maxZoom}
        """.trimIndent()
        val rc = alpine.run(script, Jobs::line)
        if (rc != 0 || !tmpHostFile.isFile || tmpHostFile.length() <= 0L) {
            tmpHostFile.delete()
            throw IOException("pmtiles extract exited with code $rc")
        }
        try {
            val partDest = File(dir, "${req.filename}.part")
            if (!tmpHostFile.renameTo(partDest)) {
                tmpHostFile.copyTo(partDest, overwrite = true)
                tmpHostFile.delete()
            }
            if (dest.exists()) dest.delete()
            if (!partDest.renameTo(dest)) {
                partDest.copyTo(dest, overwrite = true)
                partDest.delete()
            }
            runCatching { ProtomapsCore.writeMapsIndex(alpine.root, dir) }
            Jobs.line("Saved ${dest.name} (${formatMb(dest.length())}). Protomaps will load it automatically.")
        } finally {
            tmpHostFile.delete()
        }
    }

    private fun httpGetText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Remote service returned HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun formatMb(bytes: Long): String =
        if (bytes >= 1024L * 1024 * 1024) String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        else String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
