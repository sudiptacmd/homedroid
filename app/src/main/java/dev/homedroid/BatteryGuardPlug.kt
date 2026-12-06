package dev.homedroid

import java.net.HttpURLConnection
import java.net.URL

/** The one request [BatteryGuard] makes. No Android imports, so it is tested against a local server. */
object BatteryGuardPlug {
    const val CONNECT_MS = 5_000
    const val READ_MS = 8_000

    /**
     * Sends [method] to [url] and says how it went. Redirects are not followed, so the address
     * (and a token in it) only ever goes to the host the user entered.
     */
    fun request(url: String, method: String, connectMs: Int = CONNECT_MS, readMs: Int = READ_MS): BatteryGuardCore.Outcome = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectMs; readTimeout = readMs
            instanceFollowRedirects = false
            requestMethod = method
            setRequestProperty("User-Agent", "Homedroid")
            if (method == "POST") { doOutput = true; setFixedLengthStreamingMode(0) }
        }
        try {
            if (method == "POST") conn.outputStream.close()
            BatteryGuardCore.outcome(conn.responseCode)
        } finally { conn.disconnect() }
    } catch (e: Exception) {
        BatteryGuardCore.failure(e)
    }
}
