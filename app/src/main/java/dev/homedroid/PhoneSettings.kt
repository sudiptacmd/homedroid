package dev.homedroid

import java.net.URI

/** Validation shared by the native controls and their security boundaries. */
object PhoneSettings {
    fun validPassword(value: String) = value.length in 12..128 && value.none { it.isISOControl() }
    fun validHostname(value: String) = value.length in 1..63 && Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?").matches(value)
    /**
     * The in-app control panel is reached as `localhost`, not `127.0.0.1`. Cookies are not scoped
     * to a port, so on 127.0.0.1 the session and panel cookies would also go to every local module
     * the dashboard embeds or opens there (Home Assistant, a deployed app, ...); the dashboard
     * links to those on 127.0.0.1, a different cookie jar.
     */
    const val PANEL_HOST = "localhost"

    fun isPanelUrl(value: String, port: Int): Boolean = try {
        val uri = URI(value)
        uri.scheme == "http" && uri.host == PANEL_HOST && uri.port == port && uri.rawUserInfo == null
    } catch (_: Exception) { false }
}
