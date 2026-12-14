package dev.homedroid

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder

/**
 * Open-Meteo's forecast and geocoder, kept free of Android so the Dock weather tile and routines
 * share one client: the same URLs, the same readers and the same response cap.
 */
object OpenMeteoCore {
    /** A forecast or geocoder reply is a few KB; anything past this is not one. */
    const val MAX_BYTES = 64 * 1024

    /** The forecast for [lat], [lon]; it carries every field the Dock tile and routines read. */
    fun forecastUrl(lat: Double, lon: Double): String =
        "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&timezone=auto&forecast_days=1" +
            "&current=temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m,precipitation,is_day" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"

    /** The first place called [name], or none. */
    fun geocodeUrl(name: String): String =
        "https://geocoding-api.open-meteo.com/v1/search?count=1&name=${URLEncoder.encode(name.trim(), "UTF-8")}"

    /** Reads [input] to its end, but never more than [max] bytes. */
    fun readCapped(input: InputStream, max: Int = MAX_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1 shl 12)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) throw IOException("Open-Meteo reply is larger than $max bytes")
        }
        return out.toByteArray()
    }

    /** The reading in [json], or null if it isn't a forecast with a temperature for now. */
    fun weather(json: String): DockCore.WeatherInfo? = weather(JSONObject(json))

    /** The reading in [o], or null if it isn't a forecast with a temperature for now. */
    fun weather(o: JSONObject): DockCore.WeatherInfo? {
        val now = o.optJSONObject("current") ?: return null
        val temp = now.optDouble("temperature_2m", Double.NaN)
        if (temp.isNaN()) return null
        val daily = o.optJSONObject("daily")
        fun first(key: String): Double? = (daily?.optJSONArray(key)?.opt(0) as? Number)?.toDouble()
        return DockCore.WeatherInfo(
            code = now.optInt("weather_code", -1),
            tempC = temp,
            humidity = now.optInt("relative_humidity_2m", -1),
            windKmh = now.optDouble("wind_speed_10m", Double.NaN),
            precipMm = now.optDouble("precipitation", 0.0),
            rainChance = first("precipitation_probability_max")?.toInt() ?: -1,
            highC = first("temperature_2m_max") ?: Double.NaN,
            lowC = first("temperature_2m_min") ?: Double.NaN,
            day = now.optInt("is_day", 1) != 0,
        )
    }

    /** The first match of a geocoder reply, named "Berlin, Berlin"; null if there is none. */
    fun place(json: String): DockCore.Place? = place(JSONObject(json))

    /** The first match of a geocoder reply object, named "Berlin, Berlin"; null if there is none. */
    fun place(o: JSONObject): DockCore.Place? {
        val r = o.optJSONArray("results")?.optJSONObject(0) ?: return null
        val lat = r.optDouble("latitude", Double.NaN)
        val lon = r.optDouble("longitude", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return null
        val name = r.optString("name").trim().ifEmpty { return null }
        val region = r.optString("admin1").trim().ifEmpty { r.optString("country").trim() }
        return DockCore.Place(if (region.isEmpty()) name else "$name, $region", lat, lon)
    }
}
