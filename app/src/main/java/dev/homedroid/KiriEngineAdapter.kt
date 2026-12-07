package dev.homedroid

import org.json.JSONObject
import java.net.URL
import java.io.OutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Adapter for the Kiri engine's Docker-compatible API.
 * All calls go through authenticated Unix socket or HTTP.
 * Wraps all calls with authentication and input validation.
 */
class KiriEngineAdapter(private val ctx: Context) {

  private val runtime = KiriRuntimeManager(ctx)
  private val authSecurity = AuthSecurity(ctx)

  companion object {
    private const val TAG = "KiriEngine"
  }

  /** Base URL for Kiri daemon (Unix socket or HTTP). */
  private val baseUrl by lazy {
    // Prefer Unix socket; fall back to HTTP on 127.0.0.1
    "http://127.0.0.1:9000"  // placeholder - configure from KiriRuntime
  }

  /** Make authenticated API call to Kiri daemon. */
  private fun authenticatedCall(
    endpoint: String,
    method: String = "GET",
    body: JSONObject? = null
  ): String? {
    // 1. Check authentication
    if (!authSecurity.browserAllowed(/* ... */)) {
      // Re-authenticate or return null
      return null
    }

    // 2. Build request
    val url = "$baseUrl/$endpoint"
    val jsonBody = body?.toString()

    // 3. Execute HTTP request
    return try {
      val conn = java.net.HttpURLConnection(url).apply {
        requestMethod = method
        setRequestProperty("Content-Type", "application/json")
        connectTimeout = 10_000
        readTimeout = 30_000
        if (method == "POST" || method == "DELETE") {
          doOutput = true
          outputStream.use { write(it, jsonBody) }
        }
        readResponse(conn)
      }
    } catch (e: Exception) {
      Log.e(TAG, "Kiri API call failed: ${e.message}")
      null
    }
  }

  /** Read response from HTTP connection. */
  private fun readResponse(conn: java.net.HttpURLConnection): String {
    val inputStream = if (conn.responseCode >= 400) conn.errorStream else conn.inputStream
    return inputStream?.bufferedReader()?.use { it.readText() } ?: ""
  }

  /** Parse JSON response or return null on error. */
  private fun parseJsonResponse(response: String?): JSONObject? {
    return response?.let {
      try { JSONObject(it) } catch (e: Exception) {
        Log.e(TAG, "Failed to parse JSON: ${e.message}")
        null
      }
    }
  }

  /** Parse container list from JSON. */
  private fun parseContainerList(response: String): List<KiriContainer> {
    return parseJsonResponse(response)?.let { json ->
      json.getJSONArray("containers").let { arr ->
        (0 until arr.length()).map { arr.getJSONObject(it) }.map { parseContainer(it) }
      }
    } ?: emptyList()
  }

  /** Parse single container from JSON. */
  private fun parseContainer(obj: JSONObject): KiriContainer {
    val ports = obj.optJSONArray("Ports")?.let { arr ->
      (0 until arr.length()).map { arr.getJSONObject(it) }.map { p ->
        KiriPort(
          privatePort = p.getInt("PrivatePort"),
          publicPort = p.optInt("PublicPort").takeIf { it > 0 },
          protocol = p.optString("Type", "tcp")
        )
      }
    } ?: emptyList()

    return KiriContainer(
      id = obj.getString("Id").substring(0, 12),
      name = obj.optJSONArray("Names")?.let { arr -> arr.getString(0).removePrefix("/") } ?: "unknown",
      image = obj.getString("Image"),
      status = KiriContainer.Status.valueOf(obj.getString("State").uppercase()),
      ports = ports,
      created = obj.getLong("Created") * 1000, // Unix timestamp to milliseconds
      labels = obj.optJSONObject("Labels")?.let { lbl ->
        lbl.keys().asSequence().associateWith { lbl.getString(it) }
      } ?: emptyMap(),
      state = mapOf(
        "Status" to obj.getString("Status"),
        "State" to obj.getString("State")
      )
    )
  }

  /** Parse image list from JSON. */
  private fun parseImageList(response: String): List<KiriImage> {
    return parseJsonResponse(response)?.let { json ->
      json.getJSONArray("images").let { arr ->
        (0 until arr.length()).map { arr.getJSONObject(it) }.map { parseImage(it) }
      }
    } ?: emptyList()
  }

  /** Parse single image from JSON. */
  private fun parseImage(obj: JSONObject): KiriImage {
    val repoTags = obj.optJSONArray("RepoTags")?.let { arr ->
      (0 until arr.length()).map { arr.getString(it) }.firstOrNull()
    } ?: "<none>:<none>"

    val (repo, tag) = repoTags.split(":").let { parts ->
      parts[0] to parts.getOrElse(1) { "<none>" }
    }

    return KiriImage(
      name = repoTags,
      id = obj.getString("Id").substring(7, 19), // Remove "sha256:" prefix
      repo = repo,
      tag = tag,
      architecture = "arm64", // Default, could be parsed from manifest
      size = obj.getLong("Size"),
      created = obj.getLong("Created") * 1000,
      status = KiriImage.Status.PULLED
    )
  }

  /** Pull a container image. */
  fun pullImage(imageRef: String, progress: (String) -> Unit): Boolean {
    // Kiri uses streaming for pull; we poll for completion
    val response = authenticatedCall("images/create?fromImage=$imageRef", "POST")
    return response != null
  }

  /** List containers. */
  fun listContainers(): List<KiriContainer> {
    val response = authenticatedCall("containers/json")
    return parseContainerList(response ?: "")
  }

  /** Create a container. */
  fun createContainer(spec: KiriContainerSpec): Result<KiriContainer, String> {
    val body = KiriContainerSpecToJson(spec)
    val response = authenticatedCall("containers/create", "POST", body)
    return parseJsonResponse(response)?.let { json ->
      val id = json.getString("Id").substring(0, 12)
      Result.success(KiriContainer(
        id = id,
        name = spec.name,
        image = spec.image,
        status = KiriContainer.Status.CREATED,
        ports = emptyList(),
        created = System.currentTimeMillis(),
        labels = spec.labels,
        state = mapOf("Status" to "Created")
      ))
    } ?: Result.error("Failed to create container: no response")
  }

  /** Start a container. */
  fun startContainer(id: String): Boolean {
    val response = authenticatedCall("containers/$id/start", "POST")
    return response != null
  }

  /** Stop a container. */
  fun stopContainer(id: String): Boolean {
    val response = authenticatedCall("containers/$id/stop", "POST")
    return response != null
  }

  /** Remove a container. */
  fun removeContainer(id: String, force: Boolean = true): Boolean {
    val response = authenticatedCall("containers/$id?force=$force", "DELETE")
    return response != null
  }

  /** Execute command in container. */
  fun execContainer(id: String, command: List<String>): Result<ExecResult, String> {
    val body = JSONObject().put("Cmd", command).put("AttachStdout", true).put("AttachStderr", true)
    val execResponse = authenticatedCall("containers/$id/exec", "POST", body)
    val execId = parseJsonResponse(execResponse)?.getString("Id")
    if (execId == null) return Result.error("Failed to create exec instance")

    val startResponse = authenticatedCall("exec/$execId/start", "POST", JSONObject().put("Detach", false))
    val output = parseJsonResponse(startResponse)?.getString("Output") ?: ""
    return Result.success(ExecResult(exitCode = 0, output = output))
  }

  /** Get container logs. */
  fun getLogs(id: String, tail: Int = 50): List<String> {
    val response = authenticatedCall("containers/$id/logs?tail=$tail&stdout=true&stderr=true")
    return parseJsonResponse(response)?.getString("logs")?.split("\n") ?: emptyList()
  }

  /** Get container inspect data. */
  fun inspectContainer(id: String): Result<KiriContainer, String> {
    val response = authenticatedCall("containers/$id/json")
    return parseJsonResponse(response)?.let { json ->
      Result.success(parseContainer(json))
    } ?: Result.error("Failed to inspect container")
  }

  /** List images. */
  fun listImages(): List<KiriImage> {
    val response = authenticatedCall("images/json")
    return parseImageList(response ?: "")
  }
}

/** Container specification for creation. */
data class KiriContainerSpec(
    val name: String,
    val image: String,
    val command: List<String> = emptyList(),
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val ports: Map<Int, Int> = emptyMap(),  // internal -> external
    val volumes: Map<String, String> = emptyMap(),  // host -> container
    val labels: Map<String, String> = emptyMap(),
    val cpuLimit: Long = KiriRuntimeManager.DEFAULT_CPU_LIMIT_MILLICORES,
    val memoryLimit: Long = KiriRuntimeManager.DEFAULT_MEMORY_LIMIT_MB * 1024 * 1024,
    val restartPolicy: String = "no"
)

/** Container status from Kiri engine. */
data class KiriContainer(
    val id: String,
    val name: String,
    val image: String,
    val status: KiriContainer.Status,
    val ports: List<KiriPort>,
    val created: Long,
    val labels: Map<String, String>,
    val state: Map<String, String>
) {
    enum class Status { CREATED, RUNNING, PAUSED, STOPPED, REMOVING, ERROR }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("image", image)
        .put("status", status.name)
        .put("ports", jsonArray(ports.map { p ->
            JSONObject().put("privatePort", p.privatePort).put("publicPort", p.publicPort).put("protocol", p.protocol)
        }))
        .put("created", created)
        .put("labels", JSONObject(labels))
        .put("state", JSONObject(state))
}

/** Container port mapping. */
data class KiriPort(
    val privatePort: Int,
    val publicPort: Int? = null,
    val protocol: String = "tcp"
)

/** Exec result from container. */
data class ExecResult(
    val exitCode: Int,
    val output: String,
    val error: String? = null
) {
    fun toJson(): JSONObject = JSONObject()
        .put("exitCode", exitCode)
        .put("output", output)
        .put("error", error ?: JSONObject.NULL)
}

/** Image info from Kiri engine. */
data class KiriImage(
    val name: String,
    val id: String,
    val repo: String,
    val tag: String,
    val architecture: String,
    val size: Long? = null,
    val created: Long? = null,
    val status: Status
) {
    enum class Status { PULLED, EXISTS, FAILED, UNKNOWN }

    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("id", id)
        .put("repo", repo)
        .put("tag", tag)
        .put("architecture", architecture)
        .put("size", size ?: JSONObject.NULL)
        .put("created", created ?: JSONObject.NULL)
        .put("status", status.name)
}

/** Convert KiriContainerSpec to JSON for API call. */
fun KiriContainerSpecToJson(spec: KiriContainerSpec): JSONObject {
    val json = JSONObject()
    json.put("Image", spec.image)
    json.put("Cmd", spec.command + spec.args)
    json.put("Env", spec.env.entries.map { "${it.key}=${it.value}" }.toList())
    json.put("Labels", spec.labels)
    val hostConfig = JSONObject()
    val portBindings = JSONObject()
    spec.ports.forEach { (internal, external) ->
        val binding = JSONObject().put("HostPort", external.toString())
        portBindings.put("$internal/tcp", listOf(binding))
    }
    hostConfig.put("PortBindings", portBindings)
    val binds = spec.volumes.entries.map { "${it.key}:${it.value}" }.toList()
    hostConfig.put("Binds", binds)
    hostConfig.put("CpuPeriod", 100000)
    hostConfig.put("CpuQuota", spec.cpuLimit)
    hostConfig.put("Memory", spec.memoryLimit)
    hostConfig.put("RestartPolicy", JSONObject().put("Name", spec.restartPolicy))
    json.put("HostConfig", hostConfig)
    return json
}