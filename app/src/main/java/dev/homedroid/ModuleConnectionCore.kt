package dev.homedroid

import java.io.File
import java.io.IOException

/** Reads the generated default password explicitly, outside the polled module status. */
class ModuleConnection(val username: String, val passwordPath: String) {
    fun password(alpineRoot: File, appDataDir: File? = null): String? =
        SecretFileCore.read(alpineRoot, appDataDir, passwordPath, null)
}

/**
 * Reads one generated credential from a file an app keeps on disk, so it can be shown on the
 * module card without the app ever printing it to its (exported, MCP-readable) log.
 */
object SecretFileCore {
    private const val MAX_PLAIN_BYTES = 129L
    private const val MAX_SCANNED_BYTES = 65536L

    /**
     * [path] is inside the Alpine root (`/var/lib/app/file`) or, with an `@data/` prefix, inside
     * the app's data directory. Paths that escape their base (`..`, symlinks) and non-files
     * give null. Without [pattern] the whole file is the secret (one trailing newline allowed);
     * with it, the first capture group of the first match is (for config files that hold the
     * secret on one line). The secret must be 1..128 printable ASCII characters.
     */
    fun read(alpineRoot: File, appDataDir: File?, path: String, pattern: Regex?): String? = try {
        val (base, rel) = if (path.startsWith("@data/")) {
            (appDataDir ?: return null) to path.removePrefix("@data/")
        } else {
            alpineRoot to path.trimStart('/')
        }
        val root = base.canonicalFile
        val file = File(root, rel).canonicalFile
        val limit = if (pattern == null) MAX_PLAIN_BYTES else MAX_SCANNED_BYTES
        if (!(file == root || file.path.startsWith(root.path + "/")) || !file.isFile || file.length() !in 1L..limit) null
        else extract(file.readText(), pattern)
    } catch (_: IOException) {
        null
    }

    fun extract(content: String, pattern: Regex?): String? {
        val text = if (pattern == null) content.removeSuffix("\n")
        else pattern.find(content)?.groupValues?.getOrNull(1) ?: return null
        return text.takeIf { it.length in 1..128 && it.all { c -> c in '!'..'~' } }
    }
}

/** One value read from a file and substituted into a notice. */
class NoticeField(val name: String, val path: String, val pattern: Regex?)

object NoticeCore {
    const val MASK = "\u2022\u2022\u2022\u2022\u2022\u2022"

    /**
     * Fills `{name}` in [text] from [fields] via [read]. Null when any field cannot be read
     * (not generated yet, or removed), so the card shows no half-filled login. With [mask] every
     * value is replaced by [MASK]: this is what the polled module list carries; the real login
     * comes only from the on-demand `GET /api/modules/<id>/notice`.
     */
    fun render(text: String, fields: List<NoticeField>, mask: Boolean = false, read: (NoticeField) -> String?): String? {
        var out = text
        for (f in fields) {
            val value = read(f) ?: return null
            // A masked render still needs the file to exist (so the card only shows a login once it is
            // generated) but never puts the value into the string it returns.
            out = out.replace("{${f.name}}", if (mask) MASK else value)
        }
        return out
    }
}
