package dev.homedroid

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLDecoder

/**
 * What an app's login gate decides, and how it rewrites what passes through. Kept free of
 * Android and sockets so it can be tested.
 *
 * Some apps' admin pages listened on every address over plain HTTP (Syncthing, AdGuard Home,
 * Stalwart). With a catalog "gate", the app listens on loopback only and Homedroid listens on
 * its usual port instead: a request passes once the browser has a dashboard session (the
 * dashboard's cookie is sent to every port of the phone's address), or when its path is one the
 * app must serve to anyone (mail apps setting themselves up); otherwise the gate shows a login
 * page that takes the dashboard password.
 */
object GateCore {
    /** Gate paths of its own, under a prefix no app uses. */
    const val PREFIX = "/__homedroid/"
    const val LOGIN = PREFIX + "login"

    enum class Action { LOGIN_PAGE, LOGIN_POST, PROXY, REDIRECT_TO_LOGIN, UNAUTHORIZED }

    /**
     * [path] is decoded; [open] are prefixes that pass without a session. With [appAuth] (the app
     * checks every request with its own login) a page a browser opens passes too, being the same
     * empty shell for everyone until the app's login, and so does a request carrying the app's
     * token ([bearer]: an `Authorization: Bearer` header), which the app checks itself.
     * [closed] are prefixes that always need a session, even then: what the app serves without its
     * own login (Home Assistant creates its first admin account for anyone until someone has).
     */
    fun decide(
        method: String, path: String, accept: String?, hasSession: Boolean, open: List<String>,
        appAuth: Boolean = false, bearer: Boolean = false, closed: List<String> = emptyList(),
    ): Action = when {
        path == LOGIN && method == "GET" -> Action.LOGIN_PAGE
        path == LOGIN && method == "POST" -> Action.LOGIN_POST
        path.startsWith(PREFIX) -> Action.UNAUTHORIZED
        hasSession -> Action.PROXY
        plainPath(path) && under(path, open) -> Action.PROXY
        appAuth && plainPath(path) && !under(path, closed) && (method == "GET" || method == "HEAD") && accept.orEmpty().contains("text/html") -> Action.PROXY
        appAuth && bearer && plainPath(path) && !under(path, closed) -> Action.PROXY
        // A browser opening a page gets the login form; scripts and the app's own requests get 401.
        method == "GET" && accept.orEmpty().contains("text/html") -> Action.REDIRECT_TO_LOGIN
        else -> Action.UNAUTHORIZED
    }

    /** [path] is one of [prefixes] or below one: "/jmap" covers "/jmap/session", never "/jmapx". */
    private fun under(path: String, prefixes: List<String>) =
        prefixes.any { o -> path == o.trimEnd('/') || path.startsWith(if (o.endsWith('/')) o else "$o/") }

    /**
     * A path the app will read as written, so an open prefix can be trusted: no "." or ".."
     * segments ("/jmap/../api" is the admin API to the app), no backslashes (some servers take
     * them as "/"), and nothing still percent-encoded after decoding (the app might decode again).
     */
    fun plainPath(path: String): Boolean =
        '\\' !in path && '%' !in path && path.split('/').none { it == "." || it == ".." } && path.none { it.isISOControl() }

    /** Where to go after logging in: a path on this gate only, never another site. */
    fun safeNext(next: String?): String {
        val n = next?.trim().orEmpty()
        val ok = n.startsWith("/") && !n.startsWith("//") && !n.startsWith("/\\") && !n.startsWith(PREFIX) &&
            n.length <= 2048 && n.none { it.isISOControl() || it == '\\' }
        return if (ok) n else "/"
    }

    fun loginUrl(target: String) = "$LOGIN?next=" + java.net.URLEncoder.encode(target, "UTF-8")

    /** The form's fields: password and next. */
    fun parseForm(body: String): Map<String, String> = body.split('&').filter { it.isNotEmpty() }.associate {
        val k = it.substringBefore('='); val v = it.substringAfter('=', "")
        URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
    }

    /** The Cookie header without [names] (the dashboard session is Homedroid's, not the app's); null if nothing is left. */
    fun stripCookie(cookie: String?, names: Collection<String>): String? = cookie?.split(';')?.map { it.trim() }
        ?.filter { it.isNotEmpty() && it.substringBefore('=') !in names }?.joinToString("; ")?.ifEmpty { null }

    private val HOP_BY_HOP = setOf("connection", "keep-alive", "proxy-connection", "te", "trailer", "transfer-encoding", "upgrade", "host", "cookie")

    /**
     * The request head sent to the app on 127.0.0.1:[port]: the original target, the client's
     * headers without hop-by-hop ones and without the dashboard cookie, and one request per
     * connection, except a WebSocket upgrade, which keeps its Upgrade headers. [remote] (who
     * connected to the gate) is added to X-Forwarded-For, as a reverse proxy does: an app that
     * trusts only the gate then sees the real visitor, or the last proxy before the gate (a NAS,
     * say), and a visitor can't pass as another address.
     */
    fun requestHead(method: String, target: String, headers: Map<String, String>, port: Int, cookieNames: Collection<String>, remote: String): String {
        val sb = StringBuilder("$method $target HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n")
        for ((k, v) in headers) if (k !in HOP_BY_HOP && k != "x-forwarded-for") sb.append(k).append(": ").append(v).append("\r\n")
        val forwarded = headers["x-forwarded-for"]?.trim()?.takeIf { it.isNotEmpty() }
        sb.append("x-forwarded-for: ").append(if (forwarded != null) "$forwarded, $remote" else remote).append("\r\n")
        stripCookie(headers["cookie"], cookieNames)?.let { sb.append("cookie: ").append(it).append("\r\n") }
        if (isUpgrade(headers)) sb.append("connection: Upgrade\r\nupgrade: ").append(headers["upgrade"]).append("\r\n")
        else sb.append("connection: close\r\n")
        return sb.append("\r\n").toString()
    }

    fun isUpgrade(headers: Map<String, String>) =
        headers["upgrade"]?.equals("websocket", ignoreCase = true) == true &&
            headers["connection"]?.split(',')?.any { it.trim().equals("upgrade", ignoreCase = true) } == true

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

    /** A self-contained page (no scripts, no outside resources) with the login form. */
    /** The login page's words in the dashboard's languages, chosen like the dashboard (Accept-Language). */
    class Copy(val lang: String, val lead: String, val password: String, val logIn: String, val wrong: String, val locked: String)
    private val COPY = listOf(
        Copy("en", "Log in with the Homedroid dashboard password, shown in the Homedroid app on the phone.", "Password", "Log in",
            "Incorrect password", "Too many password attempts. Try again in %1 seconds."),
        Copy("pt-BR", "Entre com a senha do painel do Homedroid, exibida no app Homedroid do celular.", "Senha", "Entrar",
            "Senha incorreta", "Muitas tentativas de senha. Tente de novo em %1 segundos."),
        Copy("ar", "سجّل الدخول بكلمة مرور لوحة تحكم Homedroid الظاهرة في تطبيق Homedroid على الهاتف.", "كلمة المرور", "تسجيل الدخول",
            "كلمة المرور غير صحيحة", "محاولات كثيرة لكلمة المرور. حاول مجددًا بعد %1 ثانية."),
        Copy("ru", "Войдите с паролем панели Homedroid — он показан в приложении Homedroid на телефоне.", "Пароль", "Войти",
            "Неверный пароль", "Слишком много попыток ввода пароля. Повторите через %1 с."),
    )

    /** The first of the browser's languages the page is translated into; English otherwise. */
    fun copy(acceptLanguage: String?): Copy {
        for (tag in acceptLanguage.orEmpty().split(',').map { it.substringBefore(';').trim().lowercase() }) {
            val lang = when {
                tag.startsWith("pt") -> "pt-BR"; tag.startsWith("ar") -> "ar"; tag.startsWith("ru") -> "ru"; tag.startsWith("en") -> "en"
                else -> continue
            }
            return COPY.first { it.lang == lang }
        }
        return COPY[0]
    }

    /** The login error in [c]'s language: the dashboard's English messages are known; anything else stays as it is. */
    fun error(c: Copy, message: String): String = when {
        message == "Incorrect password" -> c.wrong
        else -> Regex("Try again in (\\d+) seconds").find(message)?.let { c.locked.replace("%1", it.groupValues[1]) } ?: message
    }

    fun loginPage(app: String, next: String, error: String?, c: Copy = COPY[0]): String = """<!doctype html>
<html lang="${c.lang}" dir="${if (c.lang == "ar") "rtl" else "ltr"}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="light dark"><title>${esc(app)} · Homedroid</title>
<style>body{font:15px/1.5 system-ui,sans-serif;margin:0;min-height:100vh;display:grid;place-items:center;background:Canvas;color:CanvasText}
form{width:min(340px,90vw);display:flex;flex-direction:column;gap:12px}h1{font-size:20px;margin:0}p{margin:0;opacity:.8}
input,button{font:inherit;padding:10px 12px;border-radius:8px;border:1px solid #8888}button{cursor:pointer}.bad{color:#c62828}</style></head>
<body><form method="post" action="$LOGIN"><h1>${esc(app)}</h1>
<p>${esc(c.lead)}</p>
${if (error != null) "<p class=\"bad\" role=\"alert\">${esc(error(c, error))}</p>" else ""}
<input type="hidden" name="next" value="${esc(next)}">
<label>${esc(c.password)} <input type="password" name="password" autocomplete="current-password" required autofocus style="width:100%;box-sizing:border-box"></label>
<button type="submit">${esc(c.logIn)}</button></form></body></html>"""
}

/**
 * The login gate for one app: listens on [port] on every address and passes requests to the app
 * on 127.0.0.1:[internalPort] once allowed (see [GateCore]). Proxies the raw bytes, so every
 * method, long polls and WebSockets work, one request per connection.
 *
 * [session] says whether a request carries a dashboard session; [login] checks a password
 * (with the dashboard's lockout) and returns the Set-Cookie for a new session, or an error.
 */
class AppGate(
    val name: String,
    val port: Int,
    val internalPort: Int,
    private val open: List<String>,
    /** The app checks every request itself (see [GateSpec.appAuth]), except under [closed]. */
    private val appAuth: Boolean = false,
    private val closed: List<String> = emptyList(),
    private val cookieNames: Collection<String>,
    private val session: (Request) -> Boolean,
    private val login: (Request, String) -> Result<String>,
    /** The dashboard firewall: a gate login gives a dashboard session, so its rules apply here too. */
    private val allowed: (Request) -> Boolean = { true },
    bindAddress: InetAddress? = null,
    /** The dashboard's HTTPS certificate: the port then answers https:// too (see [Http.sniffTls]). */
    tls: javax.net.ssl.SSLContext? = null,
) {
    private val http = Http(port, threads = 24, bindAddress = bindAddress, sniffTls = tls, handler = ::handle)
    val localPort get() = http.localPort

    fun start() = http.start()
    fun stop() = http.stop()

    private fun html(status: Int, page: String, headers: Map<String, String> = emptyMap()) = Response(
        status, page.toByteArray(), "text/html; charset=utf-8",
        headers + mapOf("Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'",
            "X-Frame-Options" to "DENY", "Referrer-Policy" to "no-referrer"),
    )

    private fun handle(r: Request): Response = if (!allowed(r)) Response.error(403, "This address is blocked by the dashboard firewall")
    else when (GateCore.decide(r.method, r.path, r.headers["accept"], session(r), open, appAuth,
        bearer = r.headers["authorization"].orEmpty().trim().let { it.length > 7 && it.startsWith("Bearer ", ignoreCase = true) }, closed = closed)) {
        GateCore.Action.LOGIN_PAGE -> html(200, GateCore.loginPage(name, GateCore.safeNext(r.query["next"]), null, GateCore.copy(r.headers["accept-language"])))
        GateCore.Action.LOGIN_POST -> {
            // A form on another site can't log anyone in here.
            if (r.headers["sec-fetch-site"] == "cross-site") Response.error(403, "Log in from this page")
            else {
                val form = GateCore.parseForm(if (r.length in 1..8192) String(r.body) else "")
                val next = GateCore.safeNext(form["next"])
                login(r, form["password"].orEmpty()).fold(
                    { cookie -> Response(303, ByteArray(0), "text/plain", mapOf("Location" to next, "Set-Cookie" to cookie)) },
                    { e -> html(401, GateCore.loginPage(name, next, e.message ?: "Incorrect password", GateCore.copy(r.headers["accept-language"]))) },
                )
            }
        }
        GateCore.Action.REDIRECT_TO_LOGIN -> Response(302, ByteArray(0), "text/plain", mapOf("Location" to GateCore.loginUrl(r.target)))
        GateCore.Action.UNAUTHORIZED -> Response.error(401, "Log in to the Homedroid dashboard first")
        GateCore.Action.PROXY -> Response(200, ByteArray(0), raw = { input, out -> proxy(r, input, out) })
    }

    private fun proxy(r: Request, input: InputStream, out: OutputStream) {
        val upstream = Socket()
        try {
            upstream.connect(InetSocketAddress(NetworkCore.LOOPBACK_V4, internalPort), 3000)
        } catch (_: IOException) {
            upstream.close()
            val msg = "$name isn't running. Start it from the Homedroid dashboard (Modules)."
            out.write(("HTTP/1.1 502 Bad Gateway\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${msg.toByteArray().size}\r\n" +
                "Connection: close\r\n\r\n$msg").toByteArray())
            out.flush()
            return
        }
        upstream.use { up ->
            up.soTimeout = 15 * 60_000 // long polls answer well within this
            val upOut = up.getOutputStream()
            upOut.write(GateCore.requestHead(r.method, r.target, r.headers, internalPort, cookieNames, r.remote).toByteArray())
            if (r.length > 0) r.bodyTo(upOut)
            upOut.flush()
            if (GateCore.isUpgrade(r.headers)) {
                // Both directions until either side closes.
                val toApp = Thread({ try { input.copyTo(upOut) } catch (_: IOException) {} finally { runCatching { up.shutdownOutput() } } }, "gate-ws")
                toApp.isDaemon = true
                toApp.start()
            }
            try { up.getInputStream().copyTo(out) } catch (_: IOException) {}
            out.flush()
        }
    }
}
