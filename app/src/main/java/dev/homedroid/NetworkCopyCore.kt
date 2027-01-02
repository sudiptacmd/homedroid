package dev.homedroid

/** Only accept a literal LAN address with a share and a dedicated subfolder. */
internal object NetworkCopyCore {
    data class Target(val host: String, val path: String) {
        val remote get() = "hdd:$path"
    }
    data class Credentials(val username: String, val password: String)

    /** Guest shares expose copied backup archives to every client that can reach the share. */
    fun credentials(username: String, password: String): Credentials? {
        val user = username.trim()
        if (user.isEmpty() || user.equals("guest", ignoreCase = true) || password.isEmpty() ||
            user.any { it == '\u0000' } || password.any { it == '\u0000' }) return null
        return Credentials(user, password)
    }

    fun parse(value: String): Target? {
        val parts = value.trim().split('/')
        if (parts.size != 3) return null
        val octets = parts.first().split('.').map { part ->
            val n = part.toIntOrNull() ?: return null
            if (n !in 0..255 || n.toString() != part) return null
            n
        }
        if (octets.size != 4) return null
        val (a, b) = octets
        if (a != 10 && !(a == 172 && b in 16..31) && !(a == 192 && b == 168)) return null
        if (parts.drop(1).any {
                !it.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_. -]{0,79}")) || it.endsWith('.') || it.endsWith(' ')
            }) return null
        return Target(parts.first(), parts.drop(1).joinToString("/"))
    }

    val folders = listOf(BackupsCore.FOLDER, "Homedroid")

    fun copy(target: Target, folder: String): List<String> {
        require(folder in folders)
        val filters = if (folder == BackupsCore.FOLDER) listOf("--include", "*.hdmove")
            else listOf("--exclude", "*.{tmp,part,partial}", "--exclude", ".Trash/**")
        return listOf("copy", "/mnt/source", "${target.remote}/$folder",
            "--min-age", "2m", "--transfers", "1", "--checkers", "2",
            "--buffer-size", "1M", "--multi-thread-streams", "0",
            "--modify-window", "2s", "--retries", "2") + filters
    }
}
