package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertPathValidator
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

class TlsCoreTest {
    private val now = System.currentTimeMillis()
    private val auth = TlsCore.newAuthority("Homedroid CA · Test phone", now)
    private val root = auth.root
    private val ca = auth.intermediate

    private fun server(names: List<String>): Pair<X509Certificate, java.security.KeyPair> {
        val k = TlsCore.newKeyPair()
        return TlsCore.parse(TlsCore.issueServer(k.public, ca, auth.key, names, now)) to k
    }

    /**
     * What a browser's trust check does with only the root installed: the server certificate and
     * the intermediate (which the phone sends) up to the root. Java's PKIX, like all verifiers,
     * enforces the intermediate's name constraints.
     */
    private fun validate(cert: X509Certificate) {
        val path = CertificateFactory.getInstance("X.509").generateCertPath(listOf(cert, ca))
        val params = PKIXParameters(setOf(TrustAnchor(root, null))).apply { isRevocationEnabled = false; date = Date(now) }
        CertPathValidator.getInstance("PKIX").validate(path, params)
    }

    @Test fun theAuthorityIsConstrainedAndItsRootKeyIsGone() {
        root.verify(root.publicKey)
        ca.verify(root.publicKey)
        assertEquals("the root signs one level of CA", 1, root.basicConstraints)
        assertEquals("the intermediate signs only end certificates", 0, ca.basicConstraints)
        for (c in listOf(root, ca)) {
            assertTrue("signs certificates", c.keyUsage[5])
            assertTrue("name constraints are critical", "2.5.29.30" in c.criticalExtensionOIDs)
            assertTrue(c.notAfter.time - now > (TlsCore.CA_DAYS - 2) * 86400_000L)
        }
        assertEquals("CN=Homedroid CA · Test phone", root.subjectX500Principal.name)
        assertEquals(root.subjectX500Principal, ca.issuerX500Principal)
        assertEquals("the authority keeps only the intermediate's key", listOf("intermediate", "key", "root"),
            TlsCore.Authority::class.java.declaredFields.map { it.name }.filter { !it.startsWith("$") }.sorted())
        assertTrue(TlsCore.fingerprint(root).matches(Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}")))
    }

    @Test fun theServerCertificateCoversThePhonesAddresses() {
        val (cert, _) = server(listOf("192.168.1.20", "127.0.0.1", "fe80::1", "localhost", "Pixel-8.local"))
        cert.verify(ca.publicKey)
        validate(cert)
        assertEquals(-1, cert.basicConstraints)
        assertTrue(cert.keyUsage[0])
        assertEquals(listOf("1.3.6.1.5.5.7.3.1"), cert.extendedKeyUsage)
        assertEquals(setOf("192.168.1.20", "127.0.0.1", "fe80:0:0:0:0:0:0:1", "localhost", "pixel-8.local"), TlsCore.names(cert))
        val days = (cert.notAfter.time - now) / 86400_000L
        assertTrue("$days", days in (TlsCore.SERVER_DAYS - 1)..TlsCore.SERVER_DAYS)
    }

    @Test fun theCaCanNotVouchForTheRestOfTheInternet() {
        for (outside in listOf(listOf("8.8.8.8"), listOf("example.com"), listOf("mybank.com", "192.168.1.20"), listOf("2001:db8::1"), listOf("local.example.com"))) {
            val (cert, _) = server(outside)
            try { validate(cert); fail("$outside was accepted") } catch (_: CertPathValidatorException) {}
        }
        for (inside in listOf("10.1.2.3", "172.31.255.1", "100.101.102.103", "printer.local", "nas.home.arpa", "box.lan", "localhost"))
            validate(server(listOf(inside)).first)
        assertTrue(TlsCore.permitted("192.168.0.5")); assertTrue(TlsCore.permitted("100.64.0.1")); assertTrue(TlsCore.permitted("phone.local"))
        assertFalse(TlsCore.permitted("172.32.0.1")); assertFalse(TlsCore.permitted("8.8.8.8")); assertFalse(TlsCore.permitted("evil.com"))
        assertFalse(TlsCore.permitted("100.128.0.1"))
    }

    @Test fun renewal() {
        val (cert, _) = server(listOf("192.168.1.20", "localhost"))
        assertFalse(TlsCore.needsNew(cert, ca, listOf("192.168.1.20"), now))
        assertTrue("a new address", TlsCore.needsNew(cert, ca, listOf("192.168.1.21"), now))
        assertTrue("near its end", TlsCore.needsNew(cert, ca, listOf("192.168.1.20"), now + (TlsCore.SERVER_DAYS - 20) * 86400_000L))
        assertTrue("none yet", TlsCore.needsNew(null, ca, listOf("x.local"), now))
        assertTrue("another CA's", TlsCore.needsNew(cert, TlsCore.newAuthority("Other", now).intermediate, listOf("192.168.1.20"), now))
    }

    @Test fun aBrowserThatTrustsTheCaConnectsAndARenewalNeedsNoRestart() {
        val (cert, keys) = server(listOf("127.0.0.1"))
        val serverKeys = TlsCore.ServerKeys(arrayOf(cert, ca), keys.private) // what the phone sends
        val http = Http(0, tls = TlsCore.sslContext(serverKeys), bindAddress = InetAddress.getLoopbackAddress(),
            configureTls = TlsCore::configureBrowserServer) { r -> Response.json(org.json.JSONObject().put("secure", r.secure)) }
        http.start()
        try {
            // A device with only the root installed, and a fresh TLS session each time (no resumption).
            val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("root", root) }
            fun get(): String = (URL("https://127.0.0.1:${http.localPort}/").openConnection() as HttpsURLConnection).run {
                val ctx = SSLContext.getInstance("TLS").apply {
                    init(null, TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }.trustManagers, null)
                }
                sslSocketFactory = ctx.socketFactory // the default hostname check stays on
                inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            }
            assertEquals("""{"secure":true}""", get())
            // A certificate for another address only: the client refuses it...
            val (wrong, wrongKeys) = server(listOf("192.168.1.99"))
            serverKeys.chain = arrayOf(wrong, ca); serverKeys.key = wrongKeys.private
            try { get(); fail("accepted a certificate for another address") } catch (_: javax.net.ssl.SSLException) {} catch (_: java.io.IOException) {}
            // ...and the renewed one is served right away.
            val (renewed, renewedKeys) = server(listOf("127.0.0.1", "localhost"))
            serverKeys.chain = arrayOf(renewed, ca); serverKeys.key = renewedKeys.private
            assertEquals("""{"secure":true}""", get())
        } finally { http.stop() }
    }
}

class HttpsCoreTest {
    @Test fun redirects() {
        assertEquals("192.168.1.5", HttpsCore.host("192.168.1.5:8800"))
        assertEquals("phone.local", HttpsCore.host("phone.local"))
        assertEquals("[fe80::1]", HttpsCore.host("[fe80::1]:8800"))
        for (bad in listOf(null, "", "evil.com/x", "a b", "[::1", "x:y:z", "evil.com\r\nSet-Cookie: x")) assertEquals(bad.toString(), null, HttpsCore.host(bad))
        assertTrue(HttpsCore.loopback("127.0.0.1")); assertTrue(HttpsCore.loopback("::1")); assertFalse(HttpsCore.loopback("192.168.1.5"))
        for (p in listOf("/desktop/v1/events", "/hooks/x", "/mcp", "/mcp/sse", "/ca.crt")) assertTrue(p, HttpsCore.exempt(p))
        for (p in listOf("/", "/api/status", "/mcpx", "/api/mcp")) assertFalse(p, HttpsCore.exempt(p))
    }

    @Test fun rootRedirectUsesPort443OnlyForPrivateIpv4Visitors() {
        assertEquals("192.168.1.5", HttpsCore.httpsTarget("192.168.1.5", 8843, true, "192.168.1.20"))
        assertEquals("192.168.1.5:8843", HttpsCore.httpsTarget("192.168.1.5", 8843, false, "192.168.1.20"))
        assertEquals("192.168.1.5:8843", HttpsCore.httpsTarget("192.168.1.5", 8843, true, "100.101.102.103"))
        assertEquals("192.168.1.5:8843", HttpsCore.httpsTarget("192.168.1.5", 8843, true, "127.0.0.1"))
        assertEquals("[fe80::1]:8843", HttpsCore.httpsTarget("[fe80::1]", 8843, true, "192.168.1.20"))
        assertEquals("192.168.1.5", HttpsCore.httpsTarget("192.168.1.5", 8843, true, "::ffff:192.168.1.20"))
        assertTrue(HttpsCore.privateV4("10.1.2.3")); assertTrue(HttpsCore.privateV4("172.20.0.1")); assertTrue(HttpsCore.privateV4("169.254.1.2"))
        assertFalse(HttpsCore.privateV4("172.32.0.1")); assertFalse(HttpsCore.privateV4("8.8.8.8")); assertFalse(HttpsCore.privateV4("2001:db8::1"))
    }
}
