package dev.homedroid

import com.sun.net.httpserver.HttpsServer
import com.sun.net.httpserver.HttpsConfigurator
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.*

class BatteryGuardHttpTest {
    private fun defaults() = BatteryGuardCore.Settings(30, 80, "POST", "https://localhost/on", "https://localhost/off", "fixture-token")

    @Test fun settingsRetainClearAndValidate() {
        val current = defaults()
        assertEquals("fixture-token", BatteryGuardCore.settings(JSONObject("{\"bearerToken\":\"\"}"), current).getOrThrow().bearerToken)
        assertEquals("", BatteryGuardCore.settings(JSONObject("{\"clearBearerToken\":true}"), current).getOrThrow().bearerToken)
        for (body in listOf(JSONObject().put("bearerToken", "bad\r\nInjected: x"), JSONObject().put("contentType", "bad\n"), JSONObject().put("onUrl", "http://localhost/on"), JSONObject().put("onPayload", "x").put("method", "GET"), JSONObject().put("offPayload", "x".repeat(65537)))) {
            assertTrue(BatteryGuardCore.settings(body, current).isFailure)
        }
        val got = BatteryGuardCore.settings(JSONObject().put("onPayload", "{\"on\":true}").put("offPayload", "{\"on\":false}").put("contentType", ""), current).getOrThrow()
        assertEquals("application/json", got.contentType)
        assertNotEquals(got.onPayload, got.offPayload)
    }

    @Test fun authenticatedHttpsBodiesAndRedirects() {
        val tempRoot = File(System.getenv("TMPDIR") ?: System.getProperty("java.io.tmpdir"))
        val dir = Files.createTempDirectory(tempRoot.toPath(), "plug-tls").toFile()
        val oldFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
        var server: HttpsServer? = null
        try {
            val storeFile = File(dir, "test.p12")
            val process = ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-storetype", "PKCS12", "-keystore", storeFile.path, "-storepass", "fixture-pass", "-keypass", "fixture-pass", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-validity", "1").redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output, 0, process.waitFor())
            val store = KeyStore.getInstance("PKCS12").apply { storeFile.inputStream().use { load(it, "fixture-pass".toCharArray()) } }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, "fixture-pass".toCharArray()) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            val ssl = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, trust.trustManagers, null) }
            HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
            val captured = mutableListOf<List<String>>()
            server = HttpsServer.create(InetSocketAddress("localhost", 0), 0).apply {
                httpsConfigurator = HttpsConfigurator(ssl)
                createContext("/") { exchange ->
                    captured += listOf(exchange.requestURI.path, exchange.requestHeaders.getFirst("Authorization") ?: "", exchange.requestHeaders.getFirst("Content-Type") ?: "", exchange.requestBody.bufferedReader().readText())
                    if (exchange.requestURI.path == "/redirect") exchange.responseHeaders.add("Location", "https://localhost:${address.port}/stolen")
                    exchange.sendResponseHeaders(if (exchange.requestURI.path == "/redirect") 307 else 200, -1)
                    exchange.close()
                }
                start()
            }
            val base = "https://localhost:${server.address.port}"
            for ((action, body) in listOf("on" to "{\"value\":true}", "off" to "{\"value\":false}")) {
                assertTrue(BatteryGuardPlug.request("$base/$action", "POST", bearerToken = "fixture-token", payload = body).ok)
                assertEquals(listOf("/$action", "Bearer fixture-token", "application/json", body), captured.last())
            }
            assertTrue(BatteryGuardPlug.request("$base/custom", "POST", payload = "plain", contentType = "text/plain").ok)
            assertEquals("text/plain", captured.last()[2])
            assertEquals("redirect", BatteryGuardPlug.request("$base/redirect", "POST", bearerToken = "fixture-token", payload = "x").code)
            assertEquals(4, captured.size)
            assertFalse(BatteryGuardPlug.request("http://localhost:${server.address.port}/insecure", "POST", bearerToken = "fixture-token").ok)
            assertEquals(4, captured.size)
        } finally {
            server?.stop(0)
            HttpsURLConnection.setDefaultSSLSocketFactory(oldFactory)
            dir.deleteRecursively()
        }
    }
}
