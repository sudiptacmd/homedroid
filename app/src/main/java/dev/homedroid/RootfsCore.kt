package dev.homedroid

import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.nio.file.LinkOption

/** Pure rules for handling files and data that come from a container image or registry. No Android imports. */
object RootfsCore {
    /** Free space an image pull must leave on the phone. */
    const val RESERVE_BYTES = 256L shl 20

    /**
     * The host file for the guest path [rel] under [root], following symlinks as if [root] were "/", so a link
     * shipped in an image can never point a host-side read or write outside it. With [followLast] false the
     * final component is returned as it is, even when it is a link.
     */
    fun resolve(root: File, rel: String, followLast: Boolean = true): File {
        val rootPath = root.path
        var current = rootPath
        val pending = ArrayDeque(rel.split('/').filter { it.isNotEmpty() && it != "." })
        var hops = 0
        while (pending.isNotEmpty()) {
            val part = pending.removeFirst()
            if (part == "..") {
                if (current != rootPath) current = current.substringBeforeLast('/')
                continue
            }
            val next = "$current/$part"
            val path = File(next).toPath()
            if (Files.isSymbolicLink(path) && (pending.isNotEmpty() || followLast)) {
                if (++hops > 40) throw IOException("too many symlinks at $rel")
                val dest = Files.readSymbolicLink(path).toString()
                if (dest.startsWith("/")) current = rootPath
                dest.split('/').filter { it.isNotEmpty() && it != "." }.asReversed().forEach(pending::addFirst)
            } else {
                current = next
            }
        }
        return File(current)
    }

    /** Guest path of `env` inside [rootfs], or null for scratch and distroless images without one. */
    fun envBinary(rootfs: File): String? = listOf("/usr/bin/env", "/bin/env").firstOrNull {
        runCatching { Files.exists(resolve(rootfs, it, followLast = false).toPath(), LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)
    }

    /**
     * Whether [guestPath] in [rootfs] is a real executable file, with symlinks resolved as if [rootfs] were "/".
     * A dangling link, a directory, or a missing file is not. Used to decide whether a pulled image can be
     * started in a chroot at all: without a working shell and `env` there is nothing to run.
     */
    fun hasExecutable(rootfs: File, guestPath: String): Boolean {
        val file = try { resolve(rootfs, guestPath) } catch (_: IOException) { return false }
        val path = file.toPath()
        return Files.isRegularFile(path) && Files.isExecutable(path)
    }

    /** The first of `/usr/bin/env` and `/bin/env` that is a real executable in [rootfs], or null. */
    fun resolvedEnvBinary(rootfs: File): String? = listOf("/usr/bin/env", "/bin/env").firstOrNull { hasExecutable(rootfs, it) }

    /** Whether [rootfs] has a working `/bin/sh`: the shell the chroot launcher runs every command with. */
    fun hasShell(rootfs: File): Boolean = hasExecutable(rootfs, "/bin/sh")

    /**
     * Removes variables that would act on the host-side proot process itself. Only used for images without
     * `env`, where the container's variables have to travel through proot's own environment.
     */
    fun hostSafeEnv(env: Map<String, String>): Map<String, String> =
        env.filterKeys { !it.startsWith("LD_") && !it.startsWith("PROOT_") }

    /** A tar entry that names the rootfs itself ("", after normalizing "./" or "/") may only be a directory. */
    fun tarEntryAllowed(rel: String, type: Char): Boolean = rel.isNotEmpty() || type == '5'

    /** True when a whiteout's target name is a real file name (not empty, "." or ".."). */
    fun whiteoutNameAllowed(name: String): Boolean = name.isNotEmpty() && name != "." && name != ".."

    /** Registry redirects and token services must be HTTPS: anything else could leak credentials or reach local services. */
    fun requireHttps(url: URL): URL {
        if (!url.protocol.equals("https", ignoreCase = true)) throw IOException("registry pointed to a non-HTTPS address")
        return url
    }

    /** The whole stream as bytes, refusing answers over [max]: manifests and tokens are read into memory. */
    fun readCapped(input: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > max) throw IOException("registry answer is too large")
            out.write(buf, 0, n)
        }
    }

    /** Throws when writing [incoming] more bytes on the volume of [dir] would leave less than [RESERVE_BYTES]. */
    fun requireRoom(dir: File, incoming: Long) {
        val existing = generateSequence(dir.absoluteFile) { it.parentFile }.firstOrNull { it.exists() } ?: return
        if (existing.usableSpace - incoming.coerceAtLeast(0) < RESERVE_BYTES) {
            throw IOException("Not enough free space for this image")
        }
    }
}
