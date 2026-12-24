package dev.homedroid

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream

/** What an image needs to run: its default command, environment and working directory. */
class ImageConfig(
    val entrypoint: List<String>,
    val cmd: List<String>,
    val env: Map<String, String>,
    val workdir: String,
) {
    companion object {
        fun read(rootfs: File): ImageConfig? {
            val f = File(rootfs, Oci.CONFIG_FILE)
            if (!f.exists()) return null
            val c = JSONObject(f.readText())
            fun list(key: String) = c.optJSONArray(key)?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
            val env = list("Env").associate { it.substringBefore('=') to it.substringAfter('=', "") }
            return ImageConfig(list("Entrypoint"), list("Cmd"), env, c.optString("WorkingDir").ifEmpty { "/" })
        }
    }
}

/**
 * Pulls container images (Docker Hub, ghcr.io, any registry with anonymous or basic/bearer pulls)
 * into a directory, without a container runtime: layers are streamed through gunzip (or [zstd])
 * into [Tar], which applies whiteouts and stays inside the rootfs. Each layer's digest is verified.
 */
class Oci(
    private val arch: String,
    private val zstd: ((InputStream) -> InputStream)? = null,
    private val auth: Auth? = null,
) {
    /** Optional registry credentials for private repositories. Never forwarded to blob redirect URLs. */
    data class Auth(val username: String, val password: String) {
        internal fun basicHeader(): String =
            "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
    }

    private class ManifestReply(val json: JSONObject, val headerDigest: String?)

    /** Pulls [ref] (like ghcr.io/org/app:tag) into [dest], replacing what is there. */
    fun pull(ref: String, dest: File, log: (String) -> Unit, onProgress: ((done: Long, total: Long?) -> Unit)? = null) {
        val image = parse(ref)
        log("Pulling $ref")
        val (manifest, resolvedDigest) = resolvePlatformManifest(image)
        val configDigest = manifest.getJSONObject("config").getString("digest")
        val config = fetchJson(image, "blobs/$configDigest", "*/*").json

        val partial = File(dest.path + ".partial")
        partial.deleteRecursivelyNoFollow()
        try {
            val tar = Tar(partial, oci = true)
            val layers = manifest.getJSONArray("layers")
            val total = totalLayerBytes(layers)
            var doneBefore = 0L
            onProgress?.invoke(0, total)
            for (i in 0 until layers.length()) {
                val layer = layers.getJSONObject(i)
                val digest = layer.getString("digest")
                val type = layer.optString("mediaType")
                if (!supportsLayer(type)) throw IOException("unsupported layer type $type")
                RootfsCore.requireRoom(dest, layer.optLong("size"))
                log("  layer ${i + 1}/${layers.length()}: ${layer.optLong("size") shr 20} MB")
                open(image, "blobs/$digest", "*/*").first.use { raw ->
                    // Counts the compressed bytes read from the registry, which is what the manifest's sizes are.
                    val counted = if (onProgress == null) raw
                    else JobProgressCore.CountingInputStream(raw) { n -> onProgress(doneBefore + n, total) }
                    // Sizes in the manifest are untrusted, so watch the free space while unpacking too.
                    extractLayer(counted, type, digest, { unpacked ->
                        var checked = 0L
                        tar.extract(JobProgressCore.CountingInputStream(unpacked) { n ->
                            if (n - checked >= (32L shl 20)) { checked = n; RootfsCore.requireRoom(dest, 0) }
                        })
                    }, zstd)
                }
                doneBefore += layer.optLong("size")
            }
            // A layer may ship links under our file names: unlink them so nothing is written through them.
            File(partial, CONFIG_FILE).apply { delete() }.writeText(config.getJSONObject("config").toString())
            File(partial, META_FILE).delete()
            writeMeta(partial, ref, resolvedDigest ?: configDigest)
            dest.deleteRecursivelyNoFollow()
            if (!partial.renameTo(dest)) throw IOException("could not move image into place")
            log("  done")
        } finally {
            // Gone already on success; after a failure don't leave half an image filling the phone.
            partial.deleteRecursivelyNoFollow()
        }
    }

    /** Resolves the current remote manifest digest for [ref] and [arch] without downloading layers. */
    fun resolveDigest(ref: String): String {
        val image = parse(ref)
        val (manifest, resolvedDigest) = resolvePlatformManifest(image)
        return resolvedDigest ?: manifest.getJSONObject("config").getString("digest")
    }

    private fun resolvePlatformManifest(image: ImageRef): Pair<JSONObject, String?> {
        var reply = fetchJson(image, "manifests/${image.reference}", MANIFEST_TYPES)
        var resolvedDigest = reply.headerDigest
        if (reply.json.has("manifests")) {
            val list = reply.json.getJSONArray("manifests")
            val match = (0 until list.length()).map(list::getJSONObject).firstOrNull { m ->
                val p = m.optJSONObject("platform") ?: return@firstOrNull false
                p.optString("os") == "linux" && p.optString("architecture") == arch &&
                    (arch != "arm" || p.optString("variant", "v7") == "v7")
            } ?: throw IOException("${image.repo}:${image.reference} has no linux/$arch image")
            resolvedDigest = match.getString("digest")
            reply = fetchJson(image, "manifests/$resolvedDigest", MANIFEST_TYPES)
        }
        return reply.json to resolvedDigest
    }

    private class ImageRef(val registry: String, val repo: String, val reference: String) {
        var authHeader: String? = null
    }

    private fun parse(ref: String): ImageRef {
        var name = ref
        var reference = "latest"
        val at = name.indexOf('@')
        if (at >= 0) {
            reference = name.substring(at + 1)
            name = name.substring(0, at)
            // repo:tag@sha256:… pins by digest; the tag is only a label.
            val tag = name.lastIndexOf(':')
            if (tag > name.lastIndexOf('/')) name = name.substring(0, tag)
        } else {
            val colon = name.lastIndexOf(':')
            if (colon > name.lastIndexOf('/')) {
                reference = name.substring(colon + 1)
                name = name.substring(0, colon)
            }
        }
        val first = name.substringBefore('/')
        val hasRegistry = name.contains('/') && (first.contains('.') || first.contains(':') || first == "localhost")
        var registry = if (hasRegistry) first else "docker.io"
        var repo = if (hasRegistry) name.substringAfter('/') else name
        if (registry == "docker.io") {
            registry = "registry-1.docker.io"
            if (!repo.contains('/')) repo = "library/$repo"
        }
        return ImageRef(registry, repo, reference)
    }

    private fun fetchJson(image: ImageRef, path: String, accept: String): ManifestReply {
        val (stream, digest) = open(image, path, accept)
        return stream.use { ManifestReply(JSONObject(RootfsCore.readCapped(it, MAX_JSON).toString(Charsets.UTF_8)), digest) }
    }

    /** GET from the registry, handling anonymous or credentialed Bearer/Basic auth and blob redirects. */
    private fun open(image: ImageRef, path: String, accept: String): Pair<InputStream, String?> {
        var url = URL("https://${image.registry}/v2/${image.repo}/$path")
        var withAuth = true
        var retries = 0
        repeat(12) {
            val c = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 120_000
                setRequestProperty("Accept", accept)
                if (withAuth) image.authHeader?.let { setRequestProperty("Authorization", it) }
            }
            when (val code = c.responseCode) {
                200 -> return c.inputStream to c.getHeaderField("Docker-Content-Digest")?.trim()?.ifEmpty { null }
                301, 302, 303, 307, 308 -> {
                    // Blob storage URLs are pre-signed; the registry token must not follow.
                    url = RootfsCore.requireHttps(URL(url, c.getHeaderField("Location")))
                    withAuth = false
                    c.disconnect()
                }
                401 -> {
                    if (image.authHeader != null || !withAuth) throw IOException("${image.repo}: not authorized (check registry credentials)")
                    val challenge = c.getHeaderField("WWW-Authenticate") ?: throw IOException("no auth challenge")
                    image.authHeader = authenticate(challenge, image)
                    c.disconnect()
                }
                429, 500, 502, 503, 504 -> {
                    // Rate limited or briefly unavailable: wait as asked, then retry.
                    if (++retries > 5) throw IOException("${image.repo} $path: HTTP $code, try again later")
                    val wait = c.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(1, 300) ?: (15L * retries)
                    c.disconnect()
                    Thread.sleep(wait * 1000)
                }
                else -> throw IOException("${image.repo} $path: HTTP $code")
            }
        }
        throw IOException("too many redirects or retries for ${image.repo}")
    }

    private fun authenticate(challenge: String, image: ImageRef): String {
        val trimmed = challenge.trim()
        if (trimmed.startsWith("Basic", ignoreCase = true)) {
            return auth?.basicHeader() ?: throw IOException("${image.repo}: registry requires login credentials")
        }
        return "Bearer " + token(trimmed, image)
    }

    private fun token(challenge: String, image: ImageRef): String {
        val params = Regex("""(\w+)="([^"]*)"""").findAll(challenge).associate { it.groupValues[1] to it.groupValues[2] }
        val realm = params["realm"] ?: throw IOException("bad auth challenge")
        val service = params["service"]?.let { "&service=$it" }.orEmpty()
        val scope = params["scope"] ?: "repository:${image.repo}:pull"
        val tokenUrl = RootfsCore.requireHttps(URL("$realm?scope=$scope$service"))
        val c = (tokenUrl.openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 30_000
            auth?.let { setRequestProperty("Authorization", it.basicHeader()) }
        }
        if (c.responseCode != 200) throw IOException("token request failed: HTTP ${c.responseCode}")
        val o = JSONObject(c.inputStream.use { RootfsCore.readCapped(it, MAX_JSON).toString(Charsets.UTF_8) })
        return o.optString("token").ifEmpty { o.getString("access_token") }
    }

    companion object {
        private const val MAX_JSON = 4 shl 20
        const val CONFIG_FILE = ".homedroid-image.json"
        const val META_FILE = ".homedroid-image-meta.json"

        /** Persists pulled image ref and resolved manifest/config digest alongside [CONFIG_FILE]. */
        fun writeMeta(dir: File, ref: String, digest: String) {
            File(dir, META_FILE).writeText(JSONObject().put("ref", ref).put("digest", digest).toString())
        }

        /** The image reference recorded when [rootfs] was pulled, or null for older installs. */
        fun installedRef(rootfs: File): String? {
            val f = File(rootfs, META_FILE)
            if (!f.isFile) return null
            return try {
                JSONObject(f.readText()).optString("ref").ifEmpty { null }
            } catch (_: Exception) {
                null
            }
        }

        /** The resolved manifest/config digest recorded when [rootfs] was pulled, or null. */
        fun installedDigest(rootfs: File): String? {
            val f = File(rootfs, META_FILE)
            if (!f.isFile) return null
            return try {
                JSONObject(f.readText()).optString("digest").ifEmpty { null }
            } catch (_: Exception) {
                null
            }
        }

        /** True when [dir] already holds [expectedRef] with an intact image config. */
        fun isUpToDate(dir: File, expectedRef: String): Boolean =
            File(dir, CONFIG_FILE).exists() && installedRef(dir) == expectedRef

        /** Sum of the layers' compressed sizes, or null when the manifest leaves one out. */
        internal fun totalLayerBytes(layers: org.json.JSONArray): Long? {
            var sum = 0L
            for (i in 0 until layers.length()) {
                val size = layers.optJSONObject(i)?.optLong("size", 0L) ?: 0L
                if (size <= 0) return null
                sum += size
            }
            return sum.takeIf { it > 0 }
        }

        internal fun supportsLayer(mediaType: String): Boolean =
            mediaType.endsWith("gzip") || mediaType.endsWith("zstd") || mediaType.endsWith(".tar")

        /** Decompresses (when needed) a single OCI layer blob into [extractTar] and checks [expectedDigest]. */
        internal fun extractLayer(
            raw: InputStream,
            mediaType: String,
            expectedDigest: String,
            extractTar: (InputStream) -> Unit,
            zstd: ((InputStream) -> InputStream)? = null,
        ) {
            if (!supportsLayer(mediaType)) throw IOException("unsupported layer type $mediaType")
            val md = MessageDigest.getInstance("SHA-256")
            val counted = DigestInputStream(raw.buffered(1 shl 16), md)
            if (mediaType.endsWith("zstd")) {
                val decompressor = zstd ?: throw IOException("zstd layer requires a zstd decompressor")
                val decoded = decompressor(counted)
                try {
                    extractTar(decoded)
                } catch (t: Throwable) {
                    runCatching { counted.close() }
                    runCatching { decoded.close() }
                    throw t
                }
                decoded.close()
            } else {
                val input: InputStream = if (mediaType.endsWith("gzip")) GZIPInputStream(counted, 1 shl 16) else counted
                extractTar(input)
            }
            // Finish reading so the digest covers the whole blob.
            val buf = ByteArray(1 shl 16)
            while (counted.read(buf) >= 0) Unit
            val actual = "sha256:" + md.digest().joinToString("") { "%02x".format(it) }
            if (actual != expectedDigest) throw IOException("layer $expectedDigest is corrupt")
        }

        private val MANIFEST_TYPES = listOf(
            "application/vnd.oci.image.index.v1+json",
            "application/vnd.docker.distribution.manifest.list.v2+json",
            "application/vnd.oci.image.manifest.v1+json",
            "application/vnd.docker.distribution.manifest.v2+json",
        ).joinToString()

        /** Registry architecture name for the ABI the app runs as. */
        fun archFor(nativeLibDir: File) = when (nativeLibDir.name) {
            "arm64" -> "arm64"
            "arm" -> "arm"
            "x86_64" -> "amd64"
            else -> throw IOException("unsupported CPU ${nativeLibDir.name}")
        }

        private fun File.deleteRecursivelyNoFollow() {
            if (exists()) ProcessBuilder("/system/bin/rm", "-rf", path).start().waitFor()
        }
    }
}
