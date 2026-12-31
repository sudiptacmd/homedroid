package dev.homedroid

import org.w3c.dom.Element
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Lets a request without a dashboard session through a login gate only when its credential has
 * been checked here, never because a header merely looks like one. Free of Android, for tests.
 */
object GateAuthCore {
    /** Its API key, as X-API-Key or a Bearer token, compared with the one in its config.xml. */
    const val SYNCTHING = "syncthing"
    /** A Basic login the app itself accepts, while it refuses the same request without one. */
    const val ADGUARD = "adguard"
    /** The app has no separate login: only a Homedroid dashboard session may open its gate. */
    const val DASHBOARD = "dashboard"
    val KINDS = setOf(SYNCTHING, ADGUARD, DASHBOARD)

    /**
     * Where gated apps listen. Loopback, but not 127.0.0.1: userspace Tailscale forwards
     * connections for the phone's tailnet address to 127.0.0.1 on any port, which would reach
     * the app without passing the gate.
     */
    const val APP_HOST = "127.0.0.2"

    /** The `<apikey>` of the `<gui>` element in Syncthing's config.xml; null for anything unexpected. */
    fun syncthingApiKey(xml: String): String? = try {
        if ("<!DOCTYPE" in xml || "<!ENTITY" in xml) null else {
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream()).documentElement
            fun Element.children(name: String) = (0 until childNodes.length).map { childNodes.item(it) }
                .filterIsInstance<Element>().filter { it.tagName == name }
            root.takeIf { it.tagName == "configuration" }?.children("gui")?.singleOrNull()
                ?.children("apikey")?.singleOrNull()?.textContent?.takeIf { it.isNotBlank() && it == it.trim() }
        }
    } catch (_: Exception) {
        null
    }

    /** The values Syncthing would take as its API key. */
    fun presentedKeys(headers: Map<String, String>): List<String> {
        val auth = headers["authorization"].orEmpty()
        return listOfNotNull(
            headers["x-api-key"]?.takeIf { it.isNotEmpty() },
            auth.takeIf { it.startsWith("bearer ", ignoreCase = true) }?.substring(7)?.takeIf { it.isNotEmpty() },
        )
    }

    /** The Authorization header, if it is a well-formed Basic login. */
    fun basic(headers: Map<String, String>): String? = headers["authorization"]?.takeIf { v ->
        v.startsWith("basic ", ignoreCase = true) && v.length <= 1024 &&
            runCatching { ':' in String(java.util.Base64.getDecoder().decode(v.substring(6).trim())) }.getOrDefault(false)
    }

    /** Constant time for equal lengths. */
    fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    /**
     * A loopback address of its own for each [client], never in 127.0.0.0/16. An app that limits
     * failed logins by address (AdGuard Home ignores forwarding headers for that) then counts
     * each client apart, instead of locking everyone out together.
     */
    fun sourceAddress(salt: ByteArray, client: String): InetAddress {
        val h = MessageDigest.getInstance("SHA-256").apply { update(salt); update(client.toByteArray()) }.digest()
        fun b(i: Int) = h[i].toInt() and 0xff
        return InetAddress.getByAddress(byteArrayOf(127, (1 + b(0) % 254).toByte(), b(1).toByte(), (1 + b(2) % 254).toByte()))
    }

    /** A socket to the app on [APP_HOST]:[port], coming from [source] where the system allows it. */
    fun connect(port: Int, source: InetAddress?, timeoutMs: Int = 3000): Socket {
        fun open(from: InetAddress?) = Socket().also { s ->
            try {
                if (from != null) s.bind(InetSocketAddress(from, 0))
                s.connect(InetSocketAddress(InetAddress.getByName(APP_HOST), port), timeoutMs)
            } catch (e: IOException) {
                s.close()
                throw e
            }
        }
        return try { open(source) } catch (e: IOException) { if (source == null) throw e else open(null) }
    }
}

/**
 * Checks one app's own credentials for its gate. Wrong ones are counted like dashboard
 * passwords, in a budget of their own, so they can never lock anyone out of the dashboard or a
 * logged-in browser. Kept by the dashboard, so a restarted gate doesn't forget them.
 */
class GateAuth(
    private val kind: String,
    /** The app's configuration file, or null when it can't be read safely. */
    private val config: () -> File?,
    private val port: Int,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    class Result(val accepted: Boolean, val retrySeconds: Long = 0, val stamp: String = "")

    private val limiter = AuthSecurity(clock = clock)
    private val salt = ByteArray(16).also(SecureRandom()::nextBytes)
    /** Credentials already verified, by client: they keep working while others use up the budget. */
    private val verified = HashMap<String, Long>()

    fun source(client: String) = GateAuthCore.sourceAddress(salt, client)

    private fun text(): String? = try {
        config()?.takeIf { it.isFile && it.length() in 1..MAX_CONFIG }?.readText()
    } catch (_: IOException) { null }

    private var keyStamp = ""
    private var key: String? = null

    @Synchronized private fun apiKey(): String? {
        val f = config()
        val stamp = if (f == null) "" else "${f.lastModified()}:${f.length()}"
        if (stamp != keyStamp || key == null) {
            key = text()?.let(GateAuthCore::syncthingApiKey)
            keyStamp = stamp
        }
        return key
    }

    /**
     * Changes when what was accepted may no longer be: connections opened with it are then closed.
     * Only for Syncthing's key: AdGuard rewrites its file on every settings change, which would cut
     * off the answer to the very request that made it.
     */
    fun stamp(): String = if (kind == GateAuthCore.SYNCTHING) digest(apiKey().orEmpty()) else ""

    /** One check at a time per client, so parallel guesses can't outrun its limit. */
    private val locks = Array(16) { Any() }

    /** Null when the request presents no credential of this app's kind. */
    fun check(headers: Map<String, String>, client: String): Result? = when (kind) {
        GateAuthCore.SYNCTHING -> GateAuthCore.presentedKeys(headers).takeIf { it.isNotEmpty() }?.let { keys ->
            val real = apiKey()
            if (real == null) Result(false)
            else attempt(client, digest("$real\n${keys.joinToString("\n")}"), SYNCTHING_TTL) { keys.any { GateAuthCore.same(it, real) } }
        }
        GateAuthCore.ADGUARD -> GateAuthCore.basic(headers)?.let { login ->
            // Asked every time: with no user, or during first-run setup, the app answers anyone.
            if (status(client, null) != 401) Result(false)
            else attempt(client, digest("${config()?.let { "${it.lastModified()}:${it.length()}" }}\n$login"), ADGUARD_TTL) { status(client, login) == 200 }
        }
        else -> null
    }

    private fun attempt(client: String, credential: String, ttl: Long, verify: () -> Boolean): Result {
        val known = "$client\n$credential"
        val now = clock()
        synchronized(verified) {
            verified.values.removeAll { it <= now }
            if (known in verified.keys) return Result(true, stamp = stamp())
        }
        // Asking the app can take seconds: never while holding the limiter every client shares.
        val r = synchronized(locks[Math.floorMod(client.hashCode(), locks.size)]) {
            val blocked = limiter.blockedSeconds(client)
            if (blocked > 0) return Result(false, blocked)
            val ok = verify()
            limiter.password(client) { ok }
        }
        if (r.accepted) synchronized(verified) {
            if (verified.size >= 100) verified.clear()
            verified[known] = now + ttl
        }
        return Result(r.accepted, r.retrySeconds, if (r.accepted) stamp() else "")
    }

    /** The app's answer to GET /control/status with [authorization]; 0 if it can't be asked. */
    private fun status(client: String, authorization: String?): Int = try {
        GateAuthCore.connect(port, source(client)).use { s ->
            s.soTimeout = 5000
            val auth = authorization?.let { "Authorization: $it\r\n" }.orEmpty()
            s.getOutputStream().write("GET /control/status HTTP/1.1\r\nHost: ${GateAuthCore.APP_HOST}:$port\r\n${auth}Connection: close\r\n\r\n".toByteArray())
            s.getOutputStream().flush()
            val line = StringBuilder()
            val input = s.getInputStream()
            while (line.length < 200) {
                val c = input.read()
                if (c < 0 || c == '\n'.code) break
                line.append(c.toChar())
            }
            line.toString().split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        }
    } catch (_: IOException) { 0 }

    private fun digest(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_CONFIG = 8L * 1024 * 1024
        const val SYNCTHING_TTL = 10 * 60_000L
        const val ADGUARD_TTL = 60_000L
    }
}
