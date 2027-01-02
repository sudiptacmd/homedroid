package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

/** The shared Open-Meteo client: URLs, readers and the response cap. */
class OpenMeteoCoreTest {
    @Test fun forecastUrl() {
        val url = OpenMeteoCore.forecastUrl(55.9327, 37.5146)
        assertTrue(url, url.startsWith("https://api.open-meteo.com/v1/forecast?latitude=55.9327&longitude=37.5146"))
        assertTrue(url, url.contains("relative_humidity_2m") && url.contains("precipitation_probability_max"))
        assertTrue(url, url.contains("weather_code"))
    }

    @Test fun geocodeUrl() {
        assertEquals("https://geocoding-api.open-meteo.com/v1/search?count=1&name=Dolgoprudny", OpenMeteoCore.geocodeUrl(" Dolgoprudny "))
        assertEquals("https://geocoding-api.open-meteo.com/v1/search?count=1&name=S%C3%A3o+Paulo", OpenMeteoCore.geocodeUrl("São Paulo"))
    }

    @Test fun weatherParsing() {
        val forecast = JSONObject("""{"current":{"temperature_2m":-3.4,"relative_humidity_2m":78,"weather_code":73,
            "wind_speed_10m":9.2,"precipitation":0.4,"is_day":1},
            "daily":{"temperature_2m_max":[1.2],"temperature_2m_min":[-7.1],"precipitation_probability_max":[60]}}""")
        val w = OpenMeteoCore.weather(forecast)!!
        assertEquals(73, w.code)
        assertEquals(-3.4, w.tempC, 0.001)
        assertEquals(78, w.humidity)
        assertEquals(9.2, w.windKmh, 0.001)
        assertEquals(0.4, w.precipMm, 0.001)
        assertEquals(60, w.rainChance)
        assertEquals(1.2, w.highC, 0.001)
        assertEquals(-7.1, w.lowC, 0.001)
    }

    @Test fun weatherParsingRejectsNonForecasts() {
        assertNull(OpenMeteoCore.weather(JSONObject("{}")))
        assertNull(OpenMeteoCore.weather(JSONObject("""{"current":{"weather_code":1}}""")))
        val bare = OpenMeteoCore.weather(JSONObject("""{"current":{"temperature_2m":5.0,"weather_code":0}}"""))!!
        assertEquals(5.0, bare.tempC, 0.001)
        assertEquals(-1, bare.humidity)
        assertEquals(-1, bare.rainChance)
        assertTrue(bare.windKmh.isNaN())
    }

    @Test fun placeParsing() {
        val reply = JSONObject("""{"results":[{"name":"Dolgoprudny","latitude":55.93,"longitude":37.51,
            "admin1":"Moscow Oblast","country":"Russia"}]}""")
        assertEquals(DockCore.Place("Dolgoprudny, Moscow Oblast", 55.93, 37.51), OpenMeteoCore.place(reply))
        assertEquals(DockCore.Place("Lisbon, Portugal", 38.7, -9.1), OpenMeteoCore.place(JSONObject(
            """{"results":[{"name":"Lisbon","latitude":38.7,"longitude":-9.1,"country":"Portugal"}]}""")))
        assertNull(OpenMeteoCore.place(JSONObject("{}")))
        assertNull(OpenMeteoCore.place(JSONObject("""{"results":[]}""")))
        assertNull(OpenMeteoCore.place(JSONObject("""{"results":[{"name":"Nowhere"}]}""")))
    }

    @Test fun readCapped() {
        val small = ByteArray(100) { 'a'.code.toByte() }
        assertEquals(100, OpenMeteoCore.readCapped(ByteArrayInputStream(small), 200).size)
        assertEquals(100, OpenMeteoCore.readCapped(ByteArrayInputStream(small), 100).size)
        try {
            OpenMeteoCore.readCapped(ByteArrayInputStream(small), 50)
            fail("a reply past the cap must be refused")
        } catch (_: java.io.IOException) {}
    }
}
