package dev.homedroid

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The small part of the Tailscale control-plane API Homedroid needs for Tailscale Services.
 *
 * Called only when the user saves Tailscale settings or when Homedroid applies Service host
 * configuration — never from the polled status endpoints, and only with an API access token the
 * user supplied. All token handling stays in memory; the encrypted value lives in [Config].
 * Endpoint paths match tailscale.com/api (`vip-services` for Service definitions, `services` for
 * host approvals).
 */
class TailscaleApi(private val base: String = TailscaleServiceCore.API_BASE) {
    /** Returns the HTTP status code and response body; never throws for network or HTTP errors. */
    fun request(method: String, path: String, token: String, body: String? = null, timeoutMs: Int = 10_000): Pair<Int, String> {
        val conn = try {
            (URL(base + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Authorization", TailscaleServiceCore.authorization(token))
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "Homedroid")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }
        } catch (e: IOException) {
            return -1 to (e.message ?: "could not reach the Tailscale API")
        }
        return try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty().trim()
            code to text
        } catch (e: IOException) {
            -1 to (e.message ?: "could not reach the Tailscale API")
        } finally {
            conn.disconnect()
        }
    }

    fun tailnetPath(vararg parts: String) =
        "/tailnet/${TailscaleServiceCore.DEFAULT_TAILNET}/" + parts.joinToString("/")

    fun listServices(token: String) = request("GET", tailnetPath("vip-services"), token)
    fun createService(token: String, name: String, port: Int = TailscaleServiceCore.LISTEN_PORT): Pair<Int, String> {
        if (!TailscaleServiceCore.isServiceName(name)) return -1 to "invalid service name"
        return request("PUT", tailnetPath("vip-services", name), token, TailscaleServiceCore.createBody(name, port))
    }
    fun listDevices(token: String) = request("GET", tailnetPath("devices"), token)
    fun approve(token: String, service: String, deviceId: String): Pair<Int, String> {
        if (!TailscaleServiceCore.isServiceName(service) || !DEVICE_ID.matches(deviceId)) return -1 to "invalid approval target"
        return request("POST", tailnetPath("services", service, "device", deviceId, "approved"), token, TailscaleServiceCore.approvalBody())
    }

    /** Pulls a human-readable message out of a Tailscale API error body (`{"message": "..."}`). */
    fun errorMessage(code: Int, body: String): String {
        val api = runCatching { org.json.JSONObject(body).optString("message") }.getOrNull().orEmpty()
        return api.ifEmpty { "Tailscale API error ($code)" }
    }

    companion object {
        private val DEVICE_ID = Regex("[A-Za-z0-9_-]{1,64}")
    }
}
