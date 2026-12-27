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
        private val configCache = StatFileCache<ImageConfig?>()

        fun read(rootfs: File): ImageConfig? {
            Oci.recover(rootfs)
            val f = File(rootfs, Oci.CONFIG_FILE)
            return configCache.get(f) { file ->
                val c = JSONObject(file.readText())
                fun list(key: String) = c.optJSONArray(key)?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
                val env = list("Env").associate { it.substringBefore('=') to it.substringAfter('=', "") }
                ImageConfig(list("Entrypoint"), list("Cmd"), env, c.optString("WorkingDir").ifEmpty { "/" })
            }
        }

        internal fun invalidate(rootfs: File) {
            configCache.invalidate(File(rootfs, Oci.CONFIG_FILE))
        }
    }
}

/**
 * Pulls container images (Docker Hub, ghcr.io, any registry with anonymous or basic/bearer pulls)
 * into a directory, without a container runtime: layers are streamed through gunzip (or [zstd]) into
 * [Tar], which applies whiteouts and stays inside the rootfs. Every manifest fetched by digest, the
 * config and each layer are checked against their sha256 digests, so a reference pinned as
 * "name:tag@sha256:…" gets exactly that image whatever the registry or the tag now holds.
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

    /** Pulls [ref] (like ghcr.io/org/app:tag) into [dest], replacing what is there. */
    fun pull(ref: String, dest: File, log: (String) -> Unit, onProgress: ((done: Long, total: Long?) -> Unit)? = null) {
        val image = parse(ref)
        log("Pulling $ref")
        val (manifest, resolvedDigest) = resolvePlatformManifest(image)
        val configDigest = manifest.getJSONObject("config").getString("digest")
        val config = fetchJson(image, "blobs/$configDigest", configDigest)

        recover(dest)
        val partial = partialDir(dest)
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
                blob(image, digest, layer.optLong("size"), log).use { raw ->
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
            writeMeta(partial, ref, resolvedDigest)
            replaceImage(partial, dest) { it.deleteRecursivelyNoFollow() }
            log("  done")
        } catch (t: Throwable) {
            // A failed pull must not keep hundreds of MB on the phone.
            runCatching { partial.deleteRecursivelyNoFollow() }
            throw t
        }
    }

    /**
     * The digest of the manifest [ref] currently names for [arch], without downloading layers: the same
     * one [pull] records, so the two can be compared.
     */
    fun resolveDigest(ref: String): String = resolvePlatformManifest(parse(ref)).second

    private fun resolvePlatformManifest(image: ImageRef): Pair<JSONObject, String> =
        platformManifest(image.reference, arch, "${image.repo}:${image.reference}") { reference ->
            val (stream, header) = open(image, "manifests/$reference", MANIFEST_TYPES)
            stream.use { RootfsCore.readCapped(it, MAX_JSON) } to header
        }

    internal class ImageRef(val registry: String, val repo: String, val reference: String) {
        var authHeader: String? = null
    }

    /** The blob at [path] as JSON; its bytes must hash to [digest]. */
    private fun fetchJson(image: ImageRef, path: String, digest: String): JSONObject =
        open(image, path, "*/*").first.use { SafeJson.parse(verified(RootfsCore.readCapped(it, MAX_JSON), digest).toString(Charsets.UTF_8)) }

    /** The layer [digest], continued where it stopped if the connection drops; the caller checks the digest. */
    private fun blob(image: ImageRef, digest: String, size: Long, log: (String) -> Unit): InputStream =
        ResumingInputStream(size, onDrop = { at -> log("  connection lost at ${at shr 20} MB, continuing") }) { offset ->
            open(image, "blobs/$digest", "*/*", offset).first
        }

    /**
     * GET from the registry, starting at byte [offset], handling anonymous or credentialed Bearer/Basic auth and blob redirects.
     * Returns the body and the registry's Docker-Content-Digest header, if any.
     */
    private fun open(image: ImageRef, path: String, accept: String, offset: Long = 0): Pair<InputStream, String?> {
        var url = URL("https://${image.registry}/v2/${image.repo}/$path")
        var withAuth = true
        var authenticated = false
        var retries = 0
        repeat(12) {
            val c = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 120_000
                setRequestProperty("Accept", accept)
                if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
                if (withAuth) image.authHeader?.let { setRequestProperty("Authorization", it) }
            }
            when (val code = c.responseCode) {
                200 -> {
                    // The whole blob even though a range was asked for: skip what is already here.
                    if (offset > 0) ResumingInputStream.discard(c.inputStream, offset)
                    return c.inputStream to c.getHeaderField("Docker-Content-Digest")?.trim()?.ifEmpty { null }
                }
                206 -> {
                    if (offset == 0L || !ResumingInputStream.startsAt(c.getHeaderField("Content-Range"), offset)) {
                        throw ResumingInputStream.Refused("${image.repo} $path: unexpected partial answer")
                    }
                    return c.inputStream to null
                }
                301, 302, 303, 307, 308 -> {
                    // Blob storage URLs are pre-signed; the registry token must not follow.
                    url = requireHttps(URL(url, c.getHeaderField("Location")))
                    withAuth = false
                    c.disconnect()
                }
                401 -> {
                    // Registry tokens last minutes, so a long download can outlive its own: renew it once.
                    if (authenticated || !withAuth) throw ResumingInputStream.Refused("${image.repo}: not authorized (check registry credentials)")
                    val challenge = c.getHeaderField("WWW-Authenticate") ?: throw ResumingInputStream.Refused("no auth challenge")
                    authenticated = true
                    image.authHeader = authenticate(challenge, image)
                    c.disconnect()
                }
                429, 500, 502, 503, 504 -> {
                    // Rate limited or briefly unavailable: wait as asked, then retry.
                    if (++retries > 5) throw ResumingInputStream.Refused("${image.repo} $path: HTTP $code, try again later")
                    val wait = c.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(1, 300) ?: (15L * retries)
                    c.disconnect()
                    Thread.sleep(wait * 1000)
                }
                else -> throw ResumingInputStream.Refused("${image.repo} $path: HTTP $code")
            }
        }
        throw ResumingInputStream.Refused("too many redirects or retries for ${image.repo}")
    }

    /** An insecure address is a final answer, not a dropped connection. */
    private fun requireHttps(url: URL): URL = try {
        RootfsCore.requireHttps(url)
    } catch (e: IOException) {
        throw ResumingInputStream.Refused(e.message ?: "not https")
    }

    private fun authenticate(challenge: String, image: ImageRef): String {
        val trimmed = challenge.trim()
        if (trimmed.startsWith("Basic", ignoreCase = true)) {
            return auth?.basicHeader() ?: throw ResumingInputStream.Refused("${image.repo}: registry requires login credentials")
        }
        return "Bearer " + token(trimmed, image)
    }

    private fun token(challenge: String, image: ImageRef): String {
        val params = Regex("""(\w+)="([^"]*)"""").findAll(challenge).associate { it.groupValues[1] to it.groupValues[2] }
        val realm = params["realm"] ?: throw ResumingInputStream.Refused("bad auth challenge")
        val service = params["service"]?.let { "&service=$it" }.orEmpty()
        val scope = params["scope"] ?: "repository:${image.repo}:pull"
        val tokenUrl = requireHttps(URL("$realm?scope=$scope$service"))
        val c = (tokenUrl.openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 30_000
            auth?.let { setRequestProperty("Authorization", it.basicHeader()) }
        }
        try {
            if (c.responseCode != 200) throw ResumingInputStream.Refused("token request failed: HTTP ${c.responseCode}")
            val o = SafeJson.parse(c.inputStream.use { RootfsCore.readCapped(it, MAX_JSON).toString(Charsets.UTF_8) })
            return o.optString("token").ifEmpty { o.getString("access_token") }
        } finally {
            c.disconnect()
        }
    }

    companion object {
        /**
         * Registry, repository and reference of [ref]: "name", "name:tag", "name@sha256:…" or
         * "name:tag@sha256:…" (the digest wins; the tag is only for people).
         */
        internal fun parse(ref: String): ImageRef {
            var name = ref
            var reference = "latest"
            val at = name.indexOf('@')
            if (at >= 0) {
                reference = name.substring(at + 1)
                name = name.substring(0, at)
            }
            val colon = name.lastIndexOf(':')
            if (colon > name.lastIndexOf('/')) {
                if (at < 0) reference = name.substring(colon + 1)
                name = name.substring(0, colon)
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

        private const val MAX_JSON = 4 shl 20

        internal fun sha256(bytes: ByteArray): String =
            "sha256:" + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /**
         * The image manifest [reference] leads to on [arch] and its digest. [fetch] returns a manifest's bytes
         * and the registry's Docker-Content-Digest header. A digest is always computed from the bytes: one
         * asked for must match them, and so must the header when the registry sends a sha256 one.
         */
        internal fun platformManifest(
            reference: String,
            arch: String,
            name: String,
            fetch: (String) -> Pair<ByteArray, String?>,
        ): Pair<JSONObject, String> {
            fun read(ref: String): Pair<JSONObject, String> {
                val (bytes, header) = fetch(ref)
                verified(bytes, ref.takeIf { it.startsWith("sha256:") })
                val digest = sha256(bytes)
                if (header != null && header.startsWith("sha256:") && header != digest) {
                    throw IOException("$name: the registry's digest $header doesn't match what it sent ($digest)")
                }
                return SafeJson.parse(bytes.toString(Charsets.UTF_8)) to digest
            }
            val (manifest, digest) = read(reference)
            if (!manifest.has("manifests")) return manifest to digest
            val list = manifest.getJSONArray("manifests")
            val match = (0 until list.length()).map(list::getJSONObject).firstOrNull { m ->
                val p = m.optJSONObject("platform") ?: return@firstOrNull false
                p.optString("os") == "linux" && p.optString("architecture") == arch &&
                    (arch != "arm" || p.optString("variant", "v7") == "v7")
            } ?: throw IOException("$name has no linux/$arch image")
            val child = match.getString("digest")
            // Verified against the index; an index entry is never trusted to be anything but sha256.
            if (!child.startsWith("sha256:")) throw IOException("unsupported digest $child")
            return read(child)
        }

        /** [bytes], if they hash to [digest] (or no digest is expected). */
        internal fun verified(bytes: ByteArray, digest: String?): ByteArray {
            if (digest == null) return bytes
            if (!digest.startsWith("sha256:")) throw IOException("unsupported digest $digest")
            val actual = sha256(bytes)
            if (actual != digest) throw IOException("$digest doesn't match what the registry sent ($actual)")
            return bytes
        }

        /**
         * Whether an image pulled as [installed] is the one [expected] names. A digest added to a
         * tag ("name:tag" → "name:tag@sha256:…") doesn't count as a change, so pinning the catalog
         * doesn't download images that are already there; a new tag does, and so does a new digest
         * once the installed reference carries one.
         */
        fun sameImage(installed: String?, expected: String): Boolean {
            if (installed == null) return false
            if ('@' in installed && '@' in expected) return installed == expected
            fun tagged(r: String) = r.substringBefore('@').let { n -> if (n.lastIndexOf(':') > n.lastIndexOf('/')) n else null }
            val a = tagged(installed); val b = tagged(expected)
            return if (a != null && b != null) a == b else installed == expected
        }

        private val SWAP_LOCK = Any()

        private fun partialDir(dest: File) = File(dest.path + ".partial")

        private fun oldDir(dest: File) = File(dest.path + ".old")

        /** Puts the complete image [partial] at [dest], deleting the one it replaces only afterwards. */
        internal fun replaceImage(partial: File, dest: File, delete: (File) -> Unit) {
            val old = oldDir(dest)
            // Outside the lock: deleting a leftover image can take long.
            if (dest.exists()) delete(old)
            synchronized(SWAP_LOCK) { DirSwapCore.swap(partial, dest, old, delete) }
            ImageConfig.invalidate(dest)
            installedRefCache.invalidate(File(dest, META_FILE))
            delete(old)
        }

        /**
         * Puts the previous image back if a pull died between moving it aside and moving the new one
         * in. The .partial folder marks that moment, so a removed image is never brought back.
         */
        fun recover(dest: File) {
            if (File(dest, CONFIG_FILE).exists()) return
            synchronized(SWAP_LOCK) {
                val old = oldDir(dest)
                if (!File(dest, CONFIG_FILE).exists() && old.isDirectory && partialDir(dest).isDirectory) {
                    // Retried on every read, pull and stack start; said out loud so a disk that keeps
                    // refusing it isn't silent.
                    if (!old.renameTo(dest)) Jobs.line("Images: could not put ${dest.name} back after an interrupted pull")
                }
            }
        }

        const val CONFIG_FILE = ".homedroid-image.json"
        const val META_FILE = ".homedroid-image-meta.json"
        private val installedRefCache = StatFileCache<String?>()

        /** Persists pulled image ref and platform manifest digest alongside [CONFIG_FILE]. */
        fun writeMeta(dir: File, ref: String, digest: String) {
            val file = File(dir, META_FILE)
            file.writeText(JSONObject().put("ref", ref).put("digest", digest).toString())
            installedRefCache.invalidate(file)
        }

        /** The image reference recorded when [rootfs] was pulled, or null for older installs. */
        fun installedRef(rootfs: File): String? {
            val f = File(rootfs, META_FILE)
            return installedRefCache.get(f) { file ->
                try {
                    JSONObject(file.readText()).optString("ref").ifEmpty { null }
                } catch (_: Exception) {
                    null
                }
            }
        }

        /** The platform manifest's digest recorded when [rootfs] was pulled (older versions: maybe the config's), or null. */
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
            File(dir, CONFIG_FILE).exists() && sameImage(installedRef(dir), expectedRef)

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
