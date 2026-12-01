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

    /** Names and literal addresses that point at this phone or the local network. */
    fun isPrivateHost(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")) return true
        val v4 = host.split('.').takeIf { it.size == 4 }?.map { it.toIntOrNull() }
        if (v4 != null && v4.all { it != null && it in 0..255 }) {
            val (a, b) = v4[0]!! to v4[1]!!
            return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) || (a == 100 && b in 64..127) || a >= 224
        }
        if (host.contains(':')) { // an IPv6 literal
            val h = host.substringBefore('%')
            if (h == "::" || h == "::1") return true
            if (h.startsWith("::ffff:")) return isPrivateHost(h.removePrefix("::ffff:"))
            val first = h.substringBefore(':').toIntOrNull(16) ?: return false
            return (first and 0xfe00) == 0xfc00 || (first and 0xffc0) == 0xfe80
        }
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
