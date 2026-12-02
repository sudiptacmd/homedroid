package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * The pure parts of the Cloudflare solver module: reading FlareSolverr-style requests, deciding
 * whether a page is still a Cloudflare check, and building the answer Prowlarr expects. The
 * browser itself is Android's own WebView, driven by [Solver].
 *
 * Prowlarr's FlareSolverr proxy only uses the cookies and the User-Agent in the answer: it sends
 * the request again itself with them.
 */
object SolverCore {
    const val PORT = 8191
    const val VERSION = "homedroid-webview"

    const val DEFAULT_TIMEOUT_MS = 60_000L
    const val MIN_TIMEOUT_MS = 5_000L
    const val MAX_TIMEOUT_MS = 120_000L

    /** The page text sent back is capped: Prowlarr doesn't read it, and a phone has little memory to spare. */
    const val MAX_HTML = 200_000

    class Job(val method: String, val url: String, val postData: String?, val timeoutMs: Long)

    class Parsed(val job: Job? = null, val error: String? = null)

    /** Reads the body of a `POST /v1` request. Only `request.get` and `request.post` are supported. */
    fun parse(body: String): Parsed {
        val o = try { JSONObject(body) } catch (_: Exception) { return Parsed(error = "The request must be a JSON object") }
        val cmd = o.optString("cmd")
        val method = when (cmd) {
            "request.get" -> "GET"
            "request.post" -> "POST"
            "" -> return Parsed(error = "Missing cmd")
            else -> return Parsed(error = "Unsupported command: $cmd")
        }
        val url = o.optString("url")
        checkUrl(url)?.let { return Parsed(error = it) }
        val post = if (method == "POST") o.optString("postData").takeIf { it.isNotEmpty() } else null
        if (method == "POST" && post == null) return Parsed(error = "request.post needs postData")
        if (post != null && post.length > 64 * 1024) return Parsed(error = "postData is too large")
        val timeout = o.optLong("maxTimeout", DEFAULT_TIMEOUT_MS).coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        return Parsed(Job(method, url, post, timeout))
    }

    /**
     * Why [url] can't be fetched, or null. Only public web addresses are allowed: the solver is
     * reachable by every app on the phone, so it must not become a way into the home network.
     */
    fun checkUrl(url: String): String? {
        if (url.isBlank() || url.length > 4096) return "A url is required"
        val uri = try { URI(url) } catch (_: Exception) { return "The url is not valid" }
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return "Only http and https addresses are supported"
        if (uri.userInfo != null) return "Addresses with a login are not supported"
        val host = uri.host?.lowercase()?.trim('[', ']') ?: return "The url has no host"
        if (isPrivateHost(host)) return "Addresses on this phone or your home network are not allowed"
        return null
    }

    /**
     * Names and literal addresses that point at this phone or the local network. A browser reads
     * many spellings of one address (`[::ffff:7f00:1]`, `0x7f.1`, `localhost.`), so anything that is
     * an address but not plainly a public one is refused.
     */
    fun isPrivateHost(rawHost: String): Boolean {
        val host = rawHost.lowercase().trim('[', ']').trimEnd('.')
        if (host.isEmpty()) return true
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") ||
            host.endsWith(".lan") || host.endsWith(".home.arpa")) return true
        if (host.contains(':')) { // an IPv6 literal
            if (!host.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' || it == '%' }) return true
            return try { isPrivateAddress(java.net.InetAddress.getByName(host.substringBefore('%'))) } catch (_: Exception) { true }
        }
        // A name whose last part is a number is an IPv4 address to a browser, in decimal, octal or hex and in short forms.
        if (Regex("(0x[0-9a-f]*|[0-9]+)").matches(host.substringAfterLast('.'))) {
            val parts = host.split('.')
            if (parts.size != 4 || parts.any { it.length > 3 || !it.all(Char::isDigit) || it.toInt() > 255 || (it.length > 1 && it[0] == '0') }) return true
            return isPrivateAddress(java.net.InetAddress.getByAddress(ByteArray(4) { parts[it].toInt().toByte() }))
        }
        return false
    }

    /** Whether [a] is this phone, the local network or another address that is not a public one. */
    fun isPrivateAddress(a: java.net.InetAddress): Boolean {
        if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return true
        val b = a.address.map { it.toInt() and 0xff }
        if (b.size == 4) return b[0] == 0 || (b[0] == 100 && b[1] in 64..127) || (b[0] == 192 && b[1] == 0 && b[2] == 0) ||
            (b[0] == 198 && b[1] in 18..19) || b[0] >= 224
        if (b.size != 16) return true
        if ((b[0] and 0xfe) == 0xfc) return true // fc00::/7, unique local
        if (b.take(10).all { it == 0 } && b[10] == 0xff && b[11] == 0xff) return isPrivateAddress(java.net.InetAddress.getByAddress(b.drop(12).map { it.toByte() }.toByteArray()))
        if (b.take(12).all { it == 0 }) return true // ::, ::1 and IPv4-compatible forms
        if (b[0] == 0x00 && b[1] == 0x64 && b[2] == 0xff && b[3] == 0x9b) return true // 64:ff9b::/96, NAT64 reaches IPv4
        if (b[0] == 0x20 && (b[1] == 0x02 || (b[1] == 0x01 && b[2] == 0 && b[3] == 0))) return true // 6to4 and Teredo
        return false
    }

    enum class Page { CLEAR, CHALLENGE, BLOCKED }

    private val CHALLENGE_TITLES = listOf("just a moment", "checking your browser", "one more step", "ddos-guard", "please wait")
    private val CHALLENGE_TEXT = listOf(
        "checking if the site connection is secure",
        "enable javascript and cookies to continue",
        "verify you are human",
        "checking your browser before accessing",
        "needs to review the security of your connection",
    )

    /**
     * What the page in the browser is. [title] and [bodyText] are the document's title and the
     * start of its visible text; [challengeDom] is true when the page has Cloudflare's challenge
     * elements, which a solved page no longer has.
     */
    fun classify(title: String?, bodyText: String?, challengeDom: Boolean): Page {
        val t = title.orEmpty().trim().lowercase()
        val text = bodyText.orEmpty().lowercase()
        if (t.startsWith("attention required") && (t.contains("cloudflare") || "sorry, you have been blocked" in text)) return Page.BLOCKED
        if ("sorry, you have been blocked" in text && "cloudflare" in text) return Page.BLOCKED
        if (challengeDom) return Page.CHALLENGE
        if (CHALLENGE_TITLES.any { t.startsWith(it) }) return Page.CHALLENGE
        if (CHALLENGE_TEXT.any { it in text }) return Page.CHALLENGE
        return Page.CLEAR
    }

    /** A WebView's User-Agent without the markers that say it is an embedded browser. */
    fun cleanUserAgent(ua: String): String = ua.replace("; wv)", ")").replace(" Version/4.0", "").trim()

    class Cookie(val name: String, val value: String, val domain: String)

    /** The `name=value; name=value` string a cookie jar gives for a page, as cookies for [host]. */
    fun parseCookies(header: String?, host: String): List<Cookie> =
        header.orEmpty().split(';').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) return@mapNotNull null
            val name = part.substring(0, i).trim()
            if (name.isEmpty()) null else Cookie(name, part.substring(i + 1).trim(), host)
        }

    /** Several cookie sets merged by name; later sets win. */
    fun mergeCookies(vararg sets: List<Cookie>): List<Cookie> {
        val byName = LinkedHashMap<String, Cookie>()
        for (set in sets) for (c in set) byName[c.name] = c
        return byName.values.toList()
    }

    fun ok(url: String, html: String, cookies: List<Cookie>, userAgent: String, start: Long, end: Long): String {
        val list = JSONArray()
        for (c in cookies) {
            list.put(JSONObject().put("name", c.name).put("value", c.value).put("domain", c.domain).put("path", "/")
                .put("expires", -1).put("size", c.name.length + c.value.length).put("httpOnly", false)
                .put("secure", true).put("session", true).put("sameSite", "None"))
        }
        val solution = JSONObject().put("url", url).put("status", 200).put("headers", JSONObject())
            .put("response", html.take(MAX_HTML)).put("cookies", list).put("userAgent", userAgent)
        return JSONObject().put("status", "ok").put("message", "Challenge solved!").put("solution", solution)
            .put("startTimestamp", start).put("endTimestamp", end).put("version", VERSION).toString()
    }

    fun error(message: String, start: Long, end: Long): String =
        JSONObject().put("status", "error").put("message", message).put("startTimestamp", start)
            .put("endTimestamp", end).put("version", VERSION).toString()

    fun health(): String = JSONObject().put("status", "ok").put("msg", "FlareSolverr is ready!").put("version", VERSION).toString()
}
