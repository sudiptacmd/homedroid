package dev.homedroid

import org.json.JSONObject

/**
 * Deploy secrets: the merge, shell-quoting and parsing behind the storage/dotenv choice.
 * A deployment keeps its secrets either in the stored JSON (storage, the default) or in a
 * dotenv file beside the project (/srv/.homedroid/<id>.env), which survives git clean,
 * rebuilds and redeploys. Android-free, so it can be tested off the phone.
 */
object DeploySecretsCore {
    /** The secret storages a deployment can use. */
    val KINDS = listOf("storage", "dotenv")

    /** Env keys Homedroid accepts (the same shape the settings form already enforces). */
    private val KEY = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    /**
     * The env the deployment ends up with: a submitted "***" (the API's mask) or an empty
     * value keeps the existing one (an empty value on a new key just reserves it, because
     * with dotenv storage the value lives in the file, not in the JSON), keys sorted.
     */
    fun merge(existing: Map<String, String>, submitted: Map<String, String>): Map<String, String> {
        val env = existing.toSortedMap()
        for ((key, value) in submitted) {
            if (!KEY.matches(key)) throw IllegalArgumentException("bad env name $key")
            env[key] = if (value == "***" || value.isEmpty()) env[key] ?: "" else value
        }
        return env
    }

    /** The dotenv text for [env]: one shell-quoted `KEY='value'` line per entry. */
    fun serialize(env: Map<String, String>): String =
        env.map { (key, value) -> "$key='${value.replace("'", "'\\''")}'\n" }.joinToString("")

    /** The env a dotenv [text] holds: NAME=value lines, quotes and common escapes stripped. */
    fun parse(text: String): Map<String, String> {
        val env = mutableMapOf<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val m = Regex("^(?:export\\s+)?([A-Za-z_][A-Za-z0-9_]*)=(.*)$").find(line) ?: continue
            val value = m.groupValues[2].trim()
            val quoted = Regex("^(['\"])(.*)\\1$").find(value)
            env[m.groupValues[1]] = if (quoted != null) {
                val q = quoted.groupValues[1]
                if (q == "'") quoted.groupValues[2].replace("'\\''", "'")
                else quoted.groupValues[2].replace(Regex("\\\\(.)")) { e ->
                    when (e.value) {
                        "\\\\" -> "\\"
                        "\\\"" -> "\""
                        "\\$" -> "$"
                        else -> e.value
                    }
                }
            } else value
        }
        return env
    }
}
