package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Git access for deployments: a clean repository URL plus an explicit kind of credentials
 * (none, a token, a login with password, or an SSH key), so secrets never have to be typed
 * into the URL. The build scripts read them from environment variables, never from their own
 * text, so they stay out of logs and of the stored remote URL. Android-free, so it can be
 * tested off the phone.
 */
object GitAuthCore {
    /** The kinds of Git access a deployment can use. */
    val KINDS = listOf("none", "token", "password", "ssh")

    /** How a deployment reaches its Git repository. */
    data class Auth(val kind: String = "none", val user: String = "", val secret: String = "", val key: String = "")

    /** Reads the "auth" object the dashboard sends, validating it against [repo]. */
    fun parse(o: JSONObject, repo: String): Auth {
        val kind = o.optString("kind", "none").ifEmpty { "none" }
        require(kind in KINDS) { "unknown Git access kind $kind" }
        val user = o.optString("user").trim()
        val secret = o.optString("secret")
        val key = o.optString("key")
        return when (kind) {
            "token" -> {
                require(repo.startsWith("https://")) { "token access needs an https:// repository URL" }
                require(secret.isNotEmpty()) { "enter the access token" }
                Auth(kind, user, secret)
            }
            "password" -> {
                require(repo.startsWith("https://")) { "password access needs an https:// repository URL" }
                require(user.isNotEmpty()) { "enter the username" }
                require(secret.isNotEmpty()) { "enter the password" }
                Auth(kind, user, secret)
            }
            "ssh" -> {
                require(repo.startsWith("git@") || repo.startsWith("ssh://")) { "SSH access needs a git@ or ssh:// repository URL" }
                require(key.contains("PRIVATE KEY")) { "paste an OpenSSH private key" }
                Auth(kind, key = key.trim())
            }
            else -> Auth()
        }
    }

    /** The auth stored on [d]-shaped JSON, or none when it has no auth at all (older deploys). */
    fun fromStored(o: JSONObject) = Auth(
        o.optJSONObject("auth")?.optString("kind")?.ifEmpty { "none" } ?: "none",
        o.optJSONObject("auth")?.optString("user")?.trim().orEmpty(),
        o.optJSONObject("auth")?.optString("secret").orEmpty(),
        o.optJSONObject("auth")?.optString("key").orEmpty(),
    )

    /** Whether [repo] carries credentials inside the URL itself (the old way of giving a token). */
    fun hasEmbeddedCredentials(repo: String) = CREDENTIALS.containsMatchIn(repo)

    /** [repo] without credentials in the URL, for exports and clean storage. */
    fun sanitize(repo: String) = repo.replace(CREDENTIALS, "://")

    /**
     * The authenticated https URL for [auth]: the credentials percent-encoded, since tokens
     * and passwords may contain characters a URL cannot carry as is.
     */
    fun authUrl(user: String, secret: String, repo: String): String {
        require(repo.startsWith("https://")) { "not an https:// URL" }
        val enc = { s: String -> URLEncoder.encode(s, "UTF-8").replace("+", "%20") }
        val at = listOf(user, secret).filter { it.isNotEmpty() }.joinToString(":") { enc(it) }
        return repo.replaceFirst("https://", "https://${at}@")
    }

    /**
     * Environment for the build scripts: REPO_AUTH for https credentials (a repo that still
     * carries old credentials in the URL gets rebuilt around its clean URL), GIT_SSH_KEY for SSH.
     */
    fun env(auth: Auth, repo: String): Map<String, String> = when (auth.kind) {
        "token", "password" -> {
            val base = if (hasEmbeddedCredentials(repo)) sanitize(repo) else repo
            mapOf("REPO_AUTH" to authUrl(auth.user, auth.secret, base))
        }
        "ssh" -> mapOf("GIT_SSH_KEY" to auth.key)
        else -> emptyMap()
    }

    /** Shell that installs an SSH key from GIT_SSH_KEY and points Git at it; a no-op without one. */
    val SSH_SETUP = """
        |if [ -n "${'$'}{GIT_SSH_KEY:-}" ]; then
        |  command -v ssh >/dev/null || apk add --no-cache openssh-client
        |  mkdir -p "${'$'}HOME/.ssh" && chmod 700 "${'$'}HOME/.ssh"
        |  printf '%s\n' "${'$'}GIT_SSH_KEY" > "${'$'}HOME/.ssh/id_homedroid" && chmod 600 "${'$'}HOME/.ssh/id_homedroid"
        |  export GIT_SSH_COMMAND="ssh -i ${'$'}HOME/.ssh/id_homedroid -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new"
        |fi
    """.trimMargin()

    /** The URL the Git commands in the build scripts use: the authenticated one when set. */
    const val AUTH_URL_SHELL = "${'$'}{REPO_AUTH:-${'$'}REPO}"

    /**
     * A deployment's settings as a JSON file that is safe to share: no Git credentials,
     * no environment variable values, no deploy token or webhook secret. The dashboard
     * loads it back into the create or settings form, where the secrets are typed again.
     */
    fun exportJson(d: dev.homedroid.Deploy): JSONObject = JSONObject()
        .put("kind", "homedroid-deploy-settings")
        .put("version", 1)
        .put("name", d.name)
        .put("source", d.source)
        .put("repo", if (d.source == "git") sanitize(d.repo) else "")
        .put("branch", d.branch)
        .put("port", d.port)
        .put("runtime", d.runtime)
        .put("build", d.build)
        .put("start", d.start)
        .put("envKeys", JSONArray(d.env.keys.sorted()))
        .put("auth", JSONObject().put("kind", d.auth.kind).put("user", d.auth.user))
        .put("autoDeploy", d.autoDeploy)
        .put("secretKind", d.secretKind)
        .put("replicated", d.replicated)
        .put("balanced", d.balance?.toJson() ?: JSONObject.NULL)
        .put("pipeline", Pipelines.toJson(d.pipeline))

    private val CREDENTIALS = Regex("://[^/@]+@")
}
