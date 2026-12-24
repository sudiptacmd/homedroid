package dev.homedroid

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What an app's login gate decides, and how it rewrites what passes through. Kept free of
 * Android and sockets so it can be tested.
 *
 * Some apps' admin pages listened on every address over plain HTTP (Syncthing, AdGuard Home,
 * and Home Assistant's first-account setup). With a catalog "gate", the app listens on loopback only and Homedroid listens on
 * its usual port instead: a request passes once the browser has a dashboard session (the
 * dashboard's cookie is sent to every port of the phone's address), or when its path is one the
 * app must serve to anyone; otherwise the gate shows a login
 * page that takes the dashboard password.
 */
object GateCore {
    /** Gate paths of its own, under a prefix no app uses. */
    const val PREFIX = "/__homedroid/"
    const val LOGIN = PREFIX + "login"

    enum class Action { LOGIN_PAGE, LOGIN_POST, PROXY, REDIRECT_TO_LOGIN, UNAUTHORIZED }

    /**
     * [path] is decoded; [open] are prefixes that pass without a session. With [appAuth] (the app
     * checks every request with its own login, like Home Assistant) everything passes except
     * [closed]: what the app serves without its own login (it creates the first admin account for
     * anyone until someone has). [credentials]: the request carries the app's own API key or
     * login, which the app checks itself, so scripts and integrations keep working.
     */
    fun decide(
        method: String, path: String, accept: String?, hasSession: Boolean, open: List<String>,
        appAuth: Boolean = false, credentials: Boolean = false, closed: List<String> = emptyList(),
    ): Action = when {
        path == LOGIN && method == "GET" -> Action.LOGIN_PAGE
        path == LOGIN && method == "POST" -> Action.LOGIN_POST
        path.startsWith(PREFIX) -> Action.UNAUTHORIZED
        hasSession -> Action.PROXY
        plainPath(path) && under(path, open) -> Action.PROXY
        appAuth && plainPath(path) && !under(path, closed) -> Action.PROXY
        credentials && plainPath(path) && !under(path, closed) -> Action.PROXY
        // A browser opening a page gets the login form; scripts and the app's own requests get 401.
        method == "GET" && accept.orEmpty().contains("text/html") -> Action.REDIRECT_TO_LOGIN
        else -> Action.UNAUTHORIZED
    }

    /** The request sends one of [names] (the app's own login headers) with a value. */
    fun hasCredentials(headers: Map<String, String>, names: List<String>) = names.any { n ->
        val v = headers[n].orEmpty().trim()
        // "Authorization" needs more than a scheme: "Bearer " alone is no credential.
        if (n == "authorization") v.substringAfter(' ', "").isNotBlank() else v.isNotEmpty()
    }

    /** [path] is one of [prefixes] or below one: "/jmap" covers "/jmap/session", never "/jmapx". */
    private fun under(path: String, prefixes: List<String>) =
        prefixes.any { o -> path == o.trimEnd('/') || path.startsWith(if (o.endsWith('/')) o else "$o/") }

    /**
     * A path the app will read as written, so an open prefix can be trusted: no "." or ".."
     * segments ("/jmap/../api" is the admin API to the app), no empty segments ("//api"), "#" or
     * backslashes (some servers take them as "/"), and nothing still percent-encoded after decoding (the app might decode again).
     */
    fun plainPath(path: String): Boolean =
        '\\' !in path && '%' !in path && '#' !in path && "//" !in path && path.split('/').none { it == "." || it == ".." } && path.none { it.isISOControl() }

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

    /** The Cookie header without [name] (the dashboard session is Homedroid's, not the app's); null if nothing is left. */
    fun stripCookie(cookie: String?, name: String): String? = cookie?.split(';')?.map { it.trim() }
        ?.filter { it.isNotEmpty() && it.substringBefore('=') != name }?.joinToString("; ")?.ifEmpty { null }

    private val HOP_BY_HOP = setOf("connection", "keep-alive", "proxy-connection", "te", "trailer", "transfer-encoding", "upgrade", "host", "cookie")

    /**
     * The request head sent to the app: the original target, the client's headers without
     * hop-by-hop ones and without Homedroid's own cookies, and one request per connection, except
     * a WebSocket [upgrade], which keeps its Upgrade headers. [host] is the Host header to send.
     * [remote] (who connected to the gate) is added to X-Forwarded-For, as a reverse proxy does:
     * an app that trusts only the gate then sees the real visitor, or the last proxy before the
     * gate (a NAS, say), and a visitor can't pass as another address.
     */
    fun requestHead(
        method: String, target: String, headers: Map<String, String>, host: String, cookieName: String, remote: String,
        upgrade: Boolean = false, version: String = "HTTP/1.1",
    ): String {
        val sb = StringBuilder("$method $target $version\r\nHost: $host\r\n")
        for ((k, v) in headers) if (k !in HOP_BY_HOP && k != "x-forwarded-for") sb.append(k).append(": ").append(v).append("\r\n")
        val from = remote.substringBefore('%') // an IPv6 zone id means nothing to the app
        val forwarded = headers["x-forwarded-for"]?.trim()?.takeIf { it.isNotEmpty() }
        sb.append("x-forwarded-for: ").append(if (forwarded != null) "$forwarded, $from" else from).append("\r\n")
        stripCookie(stripCookie(headers["cookie"], cookieName), LoopbackTrustCore.PANEL_COOKIE)
            ?.let { sb.append("cookie: ").append(it).append("\r\n") }
        if (upgrade) sb.append("connection: Upgrade\r\nupgrade: ").append(headers["upgrade"]).append("\r\n")
        else sb.append("connection: close\r\n")
        return sb.append("\r\n").toString()
    }

    /** The app's response head, up to and including the empty line; null if it hung up or sent too much. */
    fun readHead(input: InputStream, max: Int = 64 * 1024): String? {
        val sb = StringBuilder()
        while (sb.length < max) {
            val c = input.read()
            if (c < 0) return null
            sb.append(c.toChar())
            if (c == '\n'.code && sb.endsWith("\r\n\r\n")) return sb.toString()
        }
        return null
    }

    fun statusOf(head: String): Int = head.substringBefore("\r\n").split(' ').getOrNull(1)?.toIntOrNull() ?: 0

    fun isUpgrade(headers: Map<String, String>) =
        headers["upgrade"]?.equals("websocket", ignoreCase = true) == true &&
            headers["connection"]?.split(',')?.any { it.trim().equals("upgrade", ignoreCase = true) } == true

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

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

    /** A self-contained page (no scripts, no outside resources) with the login form. */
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
 * method, long polls and WebSockets work, one request per connection. The client's bytes after
 * its first request only reach the app once the app itself has switched to WebSocket (101),
 * so a second request can never ride along unchecked.
 *
 * [session] says whether a request carries a dashboard session; [login] checks a password
 * (with the dashboard's lockout) and returns the Set-Cookie for a new session, or an error.
 * [enforce] false (the user turned this app's login off) passes everything on, as before.
 */
class AppGate(
    val name: String,
    val port: Int,
    val internalPort: Int,
    private val open: List<String>,
    /** The app checks every request itself (see [GateSpec.appAuth]), except under [closed]. */
    private val appAuth: Boolean = false,
    private val closed: List<String> = emptyList(),
    /** Headers carrying the app's own key or login (see [GateSpec.credentials]). */
    private val credentials: List<String> = emptyList(),
    /** Send the app "127.0.0.1:port" as Host, for apps that refuse other names on loopback. */
    private val rewriteHost: Boolean = false,
    private val cookieName: String,
    private val session: (Request) -> Boolean,
    private val login: (Request, String) -> Result<String>,
    /** The dashboard firewall: a gate login gives a dashboard session, so it applies to logging in. */
    private val allowed: (Request) -> Boolean = { true },
    private val enforce: () -> Boolean = { true },
    bindAddress: InetAddress? = null,
) {
    // Its own pool: long polls and WebSockets each hold a thread, and never the dashboard's.
    private val http = Http(port, threads = 128, bindAddress = bindAddress, handler = ::handle)
    private val leases = Executors.newSingleThreadScheduledExecutor { Thread(it, "gate-$port").apply { isDaemon = true } }
    val localPort get() = http.localPort

    fun start() = http.start()
    fun stop() {
        http.stop()
        leases.shutdownNow()
    }

    private fun html(status: Int, page: String, headers: Map<String, String> = emptyMap()) = Response(
        status, page.toByteArray(), "text/html; charset=utf-8",
        headers + mapOf("Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'",
            // Not "no-referrer": browsers then send "Origin: null" with the login form.
            "X-Frame-Options" to "DENY", "Referrer-Policy" to "same-origin"),
    )

    private fun handle(r: Request): Response {
        if (r.target.any { it <= ' ' || it.code == 127 }) return Response.error(400, "bad request")
        if (!enforce()) return Response(200, ByteArray(0), raw = { client, input, out -> proxy(r, client, input, out, false) })
        val signedIn = session(r)
        val action = GateCore.decide(r.method, r.path, r.headers["accept"], signedIn, open, appAuth,
            GateCore.hasCredentials(r.headers, credentials), closed)
        if ((action == GateCore.Action.LOGIN_PAGE || action == GateCore.Action.LOGIN_POST) && !allowed(r))
            return Response.error(403, "This address is blocked by the dashboard firewall")
        return when (action) {
            GateCore.Action.LOGIN_PAGE -> html(200, GateCore.loginPage(name, GateCore.safeNext(r.query["next"]), null, GateCore.copy(r.headers["accept-language"])))
            GateCore.Action.LOGIN_POST -> {
                // A form on another site, or on another port of this phone, can't log anyone in here.
                if (!AuthSecurity.browserAllowed("GET", r.headers)) Response.error(403, "Log in from this page")
                else {
                    val form = GateCore.parseForm(if (r.length in 1..8192) String(r.bodyUpTo(8192)) else "")
                    val next = GateCore.safeNext(form["next"])
                    login(r, form["password"].orEmpty()).fold(
                        { cookie -> Response(303, ByteArray(0), "text/plain", mapOf("Location" to next, "Set-Cookie" to cookie)) },
                        { e -> html(401, GateCore.loginPage(name, next, e.message ?: "Incorrect password", GateCore.copy(r.headers["accept-language"]))) },
                    )
                }
            }
            GateCore.Action.REDIRECT_TO_LOGIN -> Response(302, ByteArray(0), "text/plain", mapOf("Location" to GateCore.loginUrl(r.target)))
            GateCore.Action.UNAUTHORIZED -> Response.error(401, "Log in to the Homedroid dashboard first")
            GateCore.Action.PROXY -> Response(200, ByteArray(0), raw = { client, input, out -> proxy(r, client, input, out, signedIn) })
        }
    }

    private fun proxy(r: Request, client: Socket, input: InputStream, out: OutputStream, bySession: Boolean) {
        val upstream = Socket()
        try {
            upstream.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), internalPort), 3000)
        } catch (_: IOException) {
            upstream.close()
            val msg = "$name isn't running. Start it from the Homedroid dashboard (Modules)."
            out.write(("HTTP/1.1 502 Bad Gateway\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${msg.toByteArray().size}\r\n" +
                "Connection: close\r\n\r\n$msg").toByteArray())
            out.flush()
            return
        }
        upstream.use { up ->
            // Logging out or changing the password also ends what this session still has open.
            val lease = if (!bySession) null else leases.scheduleWithFixedDelay({
                if (!runCatching { session(r) }.getOrDefault(false)) { runCatching { client.close() }; runCatching { up.close() } }
            }, 1, 1, TimeUnit.SECONDS)
            try {
                relay(r, client, input, out, up)
            } finally {
                lease?.cancel(false)
            }
        }
    }

    private fun relay(r: Request, client: Socket, input: InputStream, out: OutputStream, up: Socket) {
        up.soTimeout = 15 * 60_000 // long polls answer well within this
        val upOut = up.getOutputStream()
        val upgrade = r.method == "GET" && r.length == 0L && GateCore.isUpgrade(r.headers)
        val host = if (rewriteHost) "127.0.0.1:$internalPort" else r.headers["host"].orEmpty()
        upOut.write(GateCore.requestHead(r.method, r.target, r.headers, host, cookieName, r.remote, upgrade, r.version).toByteArray())
        client.soTimeout = 60_000 // a stalled upload doesn't hold a thread for ever
        if (r.length > 0 && !r.bodyTo(upOut)) return
        upOut.flush()
        val upIn = BufferedInputStream(up.getInputStream())
        try {
            if (upgrade) {
                val head = GateCore.readHead(upIn) ?: return
                if (GateCore.statusOf(head) != 101) {
                    // No WebSocket after all: pass the answer on and close, without reading more from the client.
                    up.soTimeout = 10_000
                    out.write(head.replaceFirst("\r\n", "\r\nConnection: close\r\n").toByteArray())
                    var left = Regex("(?im)^content-length: *(\\d+)").find(head)?.groupValues?.get(1)?.toLongOrNull() ?: Long.MAX_VALUE
                    val buf = ByteArray(8192)
                    while (left > 0) {
                        val n = upIn.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                        if (n < 0) break
                        out.write(buf, 0, n)
                        left -= n
                    }
                    out.flush()
                    return
                }
                out.write(head.toByteArray())
                out.flush()
                client.soTimeout = 0 // WebSockets sit idle for long
                up.soTimeout = 0
                val toApp = Thread({ try { input.copyTo(upOut) } catch (_: IOException) {} finally { runCatching { up.shutdownOutput() } } }, "gate-ws")
                toApp.isDaemon = true
                toApp.start()
            }
            upIn.copyTo(out)
        } catch (_: IOException) {}
        out.flush()
    }
}
