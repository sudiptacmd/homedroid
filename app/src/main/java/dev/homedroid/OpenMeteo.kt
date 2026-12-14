package dev.homedroid

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** "Homedroid/1.2.2 (+https://github.com/sudiptacmd/homedroid)", with the installed version. */
fun appUserAgent(ctx: Context): String {
    val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }
        .getOrNull().orEmpty().ifEmpty { "unknown" }
    return "Homedroid/$version (+https://github.com/sudiptacmd/homedroid)"
}

/**
 * The one client for Open-Meteo, used by the Dock weather tile and by routines. It sends no
 * device details: only the city's coordinates or the name the user typed.
 */
object OpenMeteo {

    /** A short GET, capped at [OpenMeteoCore.MAX_BYTES]. */
    fun get(ctx: Context, url: String): ByteArray {
        require(url.startsWith("https://")) { "only https" }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 8_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", appUserAgent(ctx))
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.use { OpenMeteoCore.readCapped(it) }
        } finally { conn.disconnect() }
    }

    /** The forecast for [place], or null when the reply has no reading. */
    fun forecast(ctx: Context, place: DockCore.Place): DockCore.WeatherInfo? =
        OpenMeteoCore.weather(String(get(ctx, OpenMeteoCore.forecastUrl(place.lat, place.lon))))

    /** The first place called [name], or null when there is no such place. */
    fun place(ctx: Context, name: String): DockCore.Place? =
        OpenMeteoCore.place(String(get(ctx, OpenMeteoCore.geocodeUrl(name))))
}
