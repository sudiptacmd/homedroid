package dev.homedroid

/**
 * Pure helpers for repairing apk's TLS trust inside the Alpine rootfs (issue #28: on some
 * 32-bit phones every `apk add` failed with "TLS: server certificate not trusted").
 *
 * The repair is two steps, each tried only after apk reported a trust error:
 * 1. add Android's own CA certificates to the rootfs bundle ([mergeBundle]);
 * 2. if apk still cannot verify the mirror (for example because the guest clock or the
 *    32-bit time syscalls make every certificate look invalid), fetch over plain http
 *    ([httpRepositories]). That is safe for apk: indexes are RSA-signed by Alpine's keys in
 *    /usr/share/apk/keys and every package is checked against the signed index, independently
 *    of TLS. Nothing is installed from an unsigned source.
 */
object AlpineTrustCore {
    private val TLS_ERROR = listOf(
        Regex("TLS:.*(certificate|not trusted)", RegexOption.IGNORE_CASE),
        Regex("certificate (verify failed|is not (yet )?valid|has expired)", RegexOption.IGNORE_CASE),
        Regex("server certificate not trusted", RegexOption.IGNORE_CASE),
        Regex("SSL (routines|error)|ssl_client.*(error|fail)", RegexOption.IGNORE_CASE),
    )

    /** True when [output] (apk, wget or curl) shows a TLS certificate trust failure. */
    fun isTlsTrustError(output: String): Boolean = TLS_ERROR.any { it.containsMatchIn(output) }

    private val PEM = Regex("-----BEGIN CERTIFICATE-----(.*?)-----END CERTIFICATE-----", RegexOption.DOT_MATCHES_ALL)

    /** The certificates inside [text]. Android's cacerts files hold a PEM block plus a text dump. */
    fun pemBlocks(text: String): List<String> = PEM.findAll(text).map { m ->
        val body = m.groupValues[1].filterNot { it.isWhitespace() }
        "-----BEGIN CERTIFICATE-----\n" + body.chunked(64).joinToString("\n") + "\n-----END CERTIFICATE-----\n"
    }.toList()

    /** [existing] bundle followed by any certificate from [extraFiles] it does not yet contain. */
    fun mergeBundle(existing: String, extraFiles: List<String>): String {
        val have = pemBlocks(existing).toMutableSet()
        val add = extraFiles.flatMap(::pemBlocks).filter { have.add(it) }
        if (add.isEmpty()) return existing
        return existing.trimEnd('\n') + (if (existing.isBlank()) "" else "\n") + add.joinToString("")
    }

    /** repositories file with https:// mirrors switched to http://; comments are untouched. */
    fun httpRepositories(text: String): String = text.lines().joinToString("\n") {
        if (it.trimStart().startsWith("#")) it else it.replaceFirst("https://", "http://")
    }

    /** Whether any active repository line still uses https. */
    fun usesHttps(text: String): Boolean =
        text.lines().any { !it.trimStart().startsWith("#") && it.trim().startsWith("https://") }

    /** Whether a script is worth re-running after a repair: only ones that call apk. */
    fun runsApk(script: String): Boolean = Regex("""(^|[\s;&|(])apk\s""").containsMatchIn(script)
}
