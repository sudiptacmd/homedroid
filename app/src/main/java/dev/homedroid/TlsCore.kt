package dev.homedroid

import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The certificates behind the dashboard's HTTPS, free of Android so they can be tested.
 *
 * Each phone has its own certificate authority, which you install on your computers once. It is
 * name-constrained (RFC 5280 §4.2.1.10) to local addresses: private and Tailscale IP ranges,
 * localhost and .local/.home.arpa/.lan names. A browser that trusts it accepts it for those only,
 * so even a stolen key can't vouch for anyone's real website. The CA signs a short-lived server
 * certificate for the phone's current addresses, renewed on the phone as they change.
 */
object TlsCore {
    const val CA_DAYS = 3650
    /** Apple's limit for any TLS server certificate, locally trusted ones included, is 825 days; browsers' public one is 398. */
    const val SERVER_DAYS = 397
    const val RENEW_DAYS = 30
    private const val DAY_MS = 24 * 3600_000L

    /** IPv4 ranges the CA may vouch for: private, CGNAT/Tailscale and loopback. */
    val PERMITTED_V4 = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16")
    /** IPv6: unique local, link-local and loopback. */
    val PERMITTED_V6 = listOf("fc00::/7", "fe80::/10", "::1/128")
    /** DNS names, each also covering its subdomains. */
    val PERMITTED_DNS = listOf("localhost", "local", "home.arpa", "lan", "internal")

    fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun parse(der: ByteArray) = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

    /** SHA-256 of the certificate as browsers and OSes show it: "AB:CD:…". */
    fun fingerprint(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    // --- DER pieces beyond ClusterCore's Der ----------------------------------------------------------

    private fun integer(v: BigInteger) = Der.tlv(0x02, v.toByteArray())
    private fun integer(v: Int) = integer(BigInteger.valueOf(v.toLong()))
    private fun bool(v: Boolean) = Der.tlv(0x01, byteArrayOf(if (v) 0xff.toByte() else 0))
    private fun octets(b: ByteArray) = Der.tlv(0x04, b)
    private fun bits(unused: Int, vararg b: Byte) = Der.tlv(0x03, byteArrayOf(unused.toByte()) + b)
    private fun explicit(n: Int, content: ByteArray) = Der.tlv(0xa0 + n, content)
    private fun name(cn: String) = Der.seq(Der.set(Der.seq(Der.oid(2, 5, 4, 3), Der.utf8(cn))))
    private val EC_SHA256 = Der.seq(Der.oid(1, 2, 840, 10045, 4, 3, 2))

    /** UTCTime before 2050, GeneralizedTime from then on (RFC 5280 §4.1.2.5). */
    private fun time(ms: Long): ByteArray {
        val d = Date(ms)
        fun fmt(p: String) = SimpleDateFormat(p, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d)
        return if (fmt("yyyy").toInt() < 2050) Der.tlv(0x17, fmt("yyMMddHHmmss'Z'").toByteArray())
        else Der.tlv(0x18, fmt("yyyyMMddHHmmss'Z'").toByteArray())
    }

    private fun extension(oid: ByteArray, critical: Boolean, value: ByteArray) =
        if (critical) Der.seq(oid, bool(true), octets(value)) else Der.seq(oid, octets(value))

    /**
     * Key identifier: SHA-1 of the public key's bits (RFC 5280 §4.2.1.2, method 1). A P-256 key's
     * SubjectPublicKeyInfo ends with BIT STRING 03 42 00 and the 65-byte point.
     */
    private fun keyId(pub: PublicKey): ByteArray {
        val spki = pub.encoded
        val at = spki.size - 65
        require(at >= 3 && spki[at - 3] == 0x03.toByte() && spki[at - 2] == 0x42.toByte() && spki[at - 1] == 0.toByte()) { "not a P-256 key" }
        return MessageDigest.getInstance("SHA-1").digest(spki.copyOfRange(at, spki.size))
    }

    /** A CIDR as the 8 or 32 bytes of address and mask that name constraints use. */
    private fun cidr(c: String): ByteArray {
        val (ip, bitsText) = c.split('/')
        val addr = InetAddress.getByName(ip).address
        val prefix = bitsText.toInt()
        val mask = ByteArray(addr.size) { i ->
            val n = (prefix - 8 * i).coerceIn(0, 8)
            ((0xff shl (8 - n)) and 0xff).toByte()
        }
        return addr + mask
    }

    private fun nameConstraints(): ByteArray {
        val subtrees = PERMITTED_DNS.map { Der.seq(Der.tlv(0x82, it.toByteArray())) } +
            (PERMITTED_V4 + PERMITTED_V6).map { Der.seq(Der.tlv(0x87, cidr(it))) }
        return Der.seq(Der.tlv(0xa0, subtrees.reduce(ByteArray::plus)))
    }

    private fun sign(tbs: ByteArray, key: PrivateKey): ByteArray {
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(key); update(tbs); sign() }
        return Der.seq(tbs, EC_SHA256, Der.tlv(0x03, byteArrayOf(0) + sig))
    }

    private fun serial() = BigInteger(1, ByteArray(16).also(SecureRandom()::nextBytes))

    /**
     * The phone's authority: the [root] you install on your devices, and the [intermediate] that
     * signs the server certificates, with its [key]. Both are name-constrained; the root's key is
     * thrown away once it has signed the intermediate, so no one can ever make an unconstrained one.
     * (Some verifiers, Java's and older macOS among them, don't apply constraints written in a
     * trusted root itself, but every one applies them to an intermediate.)
     */
    class Authority(val root: X509Certificate, val intermediate: X509Certificate, val key: PrivateKey)

    /** [label] names it in certificate lists ("Homedroid CA · Pixel 8"). */
    fun newAuthority(label: String, now: Long): Authority {
        val rootKeys = newKeyPair()
        val interKeys = newKeyPair()
        val rootName = name(label.take(64))
        val root = parse(caCertificate(rootKeys.public, rootKeys.private, rootName, rootName, pathLen = 1, issuerKey = null, now = now))
        val inter = parse(caCertificate(interKeys.public, rootKeys.private, rootName, name("${label.take(50)} · issuing"),
            pathLen = 0, issuerKey = rootKeys.public, now = now))
        return Authority(root, inter, interKeys.private) // rootKeys.private goes no further
    }

    private fun caCertificate(subjectKey: PublicKey, signer: PrivateKey, issuer: ByteArray, subject: ByteArray, pathLen: Int, issuerKey: PublicKey?, now: Long): ByteArray {
        val extensions = listOfNotNull(
            extension(Der.oid(2, 5, 29, 19), true, Der.seq(bool(true), integer(pathLen))),
            extension(Der.oid(2, 5, 29, 15), true, bits(1, 0x06)), // keyCertSign, cRLSign
            extension(Der.oid(2, 5, 29, 14), false, octets(keyId(subjectKey))),
            issuerKey?.let { extension(Der.oid(2, 5, 29, 35), false, Der.seq(Der.tlv(0x80, keyId(it)))) },
            extension(Der.oid(2, 5, 29, 30), true, nameConstraints()),
        )
        val tbs = Der.seq(explicit(0, integer(2)), integer(serial()), EC_SHA256, issuer,
            Der.seq(time(now - DAY_MS), time(now + CA_DAYS * DAY_MS)), subject, subjectKey.encoded, explicit(3, Der.seq(*extensions.toTypedArray())))
        return sign(tbs, signer)
    }

    /** The server certificate for [names] (IP addresses and DNS names), signed by the CA. */
    fun issueServer(serverKey: PublicKey, ca: X509Certificate, caKey: PrivateKey, names: List<String>, now: Long): ByteArray {
        require(names.isNotEmpty()) { "no names" }
        val san = names.distinct().map { n ->
            if (isIp(n)) Der.tlv(0x87, InetAddress.getByName(n).address) else Der.tlv(0x82, n.lowercase().toByteArray())
        }
        val extensions = Der.seq(
            extension(Der.oid(2, 5, 29, 19), true, Der.tlv(0x30, ByteArray(0))), // not a CA
            extension(Der.oid(2, 5, 29, 15), true, bits(7, 0x80.toByte())), // digitalSignature
            extension(Der.oid(2, 5, 29, 37), false, Der.seq(Der.oid(1, 3, 6, 1, 5, 5, 7, 3, 1))), // serverAuth
            // Critical, with an empty subject (RFC 5280 §4.2.1.6): no CN that NSS or Java would read as a
            // host name and hold against the name constraints.
            extension(Der.oid(2, 5, 29, 17), true, Der.seq(*san.toTypedArray())),
            extension(Der.oid(2, 5, 29, 14), false, octets(keyId(serverKey))),
            extension(Der.oid(2, 5, 29, 35), false, Der.seq(Der.tlv(0x80, keyId(ca.publicKey)))),
        )
        val tbs = Der.seq(explicit(0, integer(2)), integer(serial()), EC_SHA256, ca.subjectX500Principal.encoded,
            Der.seq(time(now - DAY_MS), time(now + SERVER_DAYS * DAY_MS)), Der.tlv(0x30, ByteArray(0)), serverKey.encoded, explicit(3, extensions))
        return sign(tbs, caKey)
    }

    /** The certificate and key the HTTPS port presents; swapped when renewed, no restart needed. */
    class ServerKeys(@Volatile var chain: Array<X509Certificate>, @Volatile var key: PrivateKey)

    /** TLS for browsers: always the current [keys], no client certificate asked for. */
    fun sslContext(keys: ServerKeys): javax.net.ssl.SSLContext {
        val km = object : javax.net.ssl.X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = null
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) = null
            override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = arrayOf("server")
            override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) = "server"
            override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, engine: javax.net.ssl.SSLEngine?) = "server"
            override fun getCertificateChain(alias: String?) = keys.chain
            override fun getPrivateKey(alias: String?) = keys.key
        }
        return javax.net.ssl.SSLContext.getInstance("TLS").apply { init(arrayOf(km), null, null) }
    }

    fun configureBrowserServer(socket: javax.net.ssl.SSLServerSocket) {
        socket.needClientAuth = false
        socket.wantClientAuth = false
        socket.enabledProtocols = arrayOf("TLSv1.3", "TLSv1.2").filter { it in socket.supportedProtocols }.toTypedArray()
    }

    fun isIp(s: String) = Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(s) || (':' in s && Regex("[0-9a-fA-F:.]+").matches(s))

    /** Whether an address or name is one the CA may vouch for (so it is worth putting in the certificate). */
    fun permitted(n: String): Boolean = if (isIp(n)) {
        val a = InetAddress.getByName(n).address
        (PERMITTED_V4 + PERMITTED_V6).any { c ->
            val b = cidr(c)
            b.size == a.size * 2 && a.indices.all { i -> (a[i].toInt() and b[a.size + i].toInt()) == (b[i].toInt() and b[a.size + i].toInt()) }
        }
    } else PERMITTED_DNS.any { d -> n.equals(d, true) || n.lowercase().endsWith(".$d") }

    /** The names [cert] is for. */
    fun names(cert: X509Certificate): Set<String> = cert.subjectAlternativeNames.orEmpty()
        .mapNotNull { (it[1] as? String)?.let { v -> if (it[0] == 7) InetAddress.getByName(v).hostAddress else v.lowercase() } }.toSet()

    /** A new server certificate is needed: none yet, an address it doesn't cover, or expiring within [RENEW_DAYS]. */
    fun needsNew(cert: X509Certificate?, ca: X509Certificate, names: List<String>, now: Long): Boolean {
        if (cert == null) return true
        if (cert.issuerX500Principal != ca.subjectX500Principal) return true
        if (cert.notAfter.time - now < RENEW_DAYS * DAY_MS) return true
        val have = names(cert)
        return names.map { if (isIp(it)) InetAddress.getByName(it).hostAddress else it.lowercase() }.any { it !in have }
    }
}

/** Small decisions behind the dashboard's "HTTPS only" redirect, kept testable. */
object HttpsCore {
    fun loopback(remote: String) = remote.startsWith("127.") || remote == "::1" || remote == "0:0:0:0:0:0:0:1" || remote.startsWith("::ffff:127.")

    /** Paths whose clients use their own tokens over plain HTTP and can't follow a redirect to HTTPS. */
    fun exempt(path: String) = path.startsWith("/desktop/v1/") || path.startsWith("/hooks/") || path == "/mcp" || path.startsWith("/mcp/") || path == "/ca.crt" || path == "/ca.pem"

    /** The host part of a Host header ("192.168.1.5:8800", "[fe80::1]:8800", "phone.local"), or null if it looks wrong. */
    fun host(header: String?): String? {
        val h = header?.trim() ?: return null
        if (h.startsWith("[")) return Regex("""(\[[0-9a-fA-F:.%]+])(:\d{1,5})?""").matchEntire(h)?.groupValues?.get(1)
        val name = h.substringBefore(':')
        return name.takeIf { Regex("[A-Za-z0-9.-]{1,253}").matches(it) && h.count { it == ':' } <= 1 }
    }

    /** A private IPv4 visitor: the sources RootPorts redirects from 443 to [HttpsGateway.PORT]. */
    fun privateV4(remote: String): Boolean {
        if (remote.startsWith("::ffff:")) return privateV4(remote.removePrefix("::ffff:"))
        val b = remote.split('.').mapNotNull { it.toIntOrNull()?.takeIf { n -> n in 0..255 } }
        if (b.size != 4) return false
        return b[0] == 10 || b[0] == 192 && b[1] == 168 || b[0] == 172 && b[1] in 16..31 || b[0] == 169 && b[1] == 254
    }

    /**
     * The host[:port] to redirect a browser on 8800 to. Use port 443 when RootPorts is redirecting
     * 443 to the HTTPS listener and the visitor is a private IPv4 source (IPv6 NAT is often absent).
     */
    fun httpsTarget(host: String, port: Int, rootRedirect: Boolean, remote: String): String =
        if (rootRedirect && !host.startsWith("[") && privateV4(remote)) host else "$host:$port"
}
