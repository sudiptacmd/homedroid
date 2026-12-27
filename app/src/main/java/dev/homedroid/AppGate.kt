package dev.homedroid

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What an app's login gate decides, and how it rewrites what passes through. Kept free of
 * Android and sockets so it can be tested.
 *
 * Some apps' admin pages listened on every address over plain HTTP (Syncthing, AdGuard Home).
 * With a catalog "gate", the app listens on loopback only and Homedroid listens on its usual
 * port instead: a request passes once the browser has a dashboard session (the dashboard's
 * cookie is sent to every port of the phone's address), or when it carries a credential of the
 * app's that [GateAuth] has checked; otherwise the gate shows a login page that takes the dashboard password.
 */
object GateCore {
    /** Gate paths of its own, under a prefix no app uses. */
    const val PREFIX = "/__homedroid/"
    const val LOGIN = PREFIX + "login"

    enum class Action { LOGIN_PAGE, LOGIN_POST, PROXY, REDIRECT_TO_LOGIN, UNAUTHORIZED }

    /**
     * [path] is decoded. A dashboard session passes, and so does a verified credential of the
     * app's ([credentials]), so scripts and integrations keep working.
     */
    fun decide(method: String, path: String, accept: String?, hasSession: Boolean, credentials: Boolean = false): Action = when {
        path == LOGIN && method == "GET" -> Action.LOGIN_PAGE
        path == LOGIN && method == "POST" -> Action.LOGIN_POST
        path.startsWith(PREFIX) -> Action.UNAUTHORIZED
        hasSession || credentials -> Action.PROXY
        // A browser opening a page gets the login form; scripts and the app's own requests get 401.
        method == "GET" && accept.orEmpty().contains("text/html") -> Action.REDIRECT_TO_LOGIN
        else -> Action.UNAUTHORIZED
    }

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

    /** Who the request says it came from: only the gate says that to the app. */
    fun forwardingHeader(name: String) = name.startsWith("x-forwarded") || name in
        setOf("forwarded", "x-real-ip", "cf-connecting-ip", "true-client-ip", "x-client-ip")

    private val HOP_BY_HOP = setOf("connection", "keep-alive", "proxy-connection", "te", "trailer", "transfer-encoding", "upgrade", "host", "cookie")

    /**
     * The request head sent to the app: the original target, the client's headers without
     * hop-by-hop ones and without Homedroid's own cookies, and one request per connection, except
     * a WebSocket [upgrade], which keeps its Upgrade headers. [host] is the Host header to send.
     * Every header a client could use to claim another address is dropped, and X-Forwarded-For
     * names [remote], who connected to the gate: apps that trust loopback proxies believe it.
     */
    fun requestHead(
        method: String, target: String, headers: Map<String, String>, host: String, cookieNames: Collection<String>, remote: String,
        upgrade: Boolean = false, version: String = "HTTP/1.1",
    ): String {
        val sb = StringBuilder("$method $target $version\r\nHost: $host\r\n")
        for ((k, v) in headers) if (k !in HOP_BY_HOP && !forwardingHeader(k)) sb.append(k).append(": ").append(v).append("\r\n")
        // An IPv6 zone id means nothing to the app.
        sb.append("x-forwarded-for: ").append(remote.substringBefore('%')).append("\r\n")
        stripCookie(headers["cookie"], cookieNames + LoopbackTrustCore.PANEL_COOKIE)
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

    /** The login page's words, chosen from the browser's Accept-Language header. */
    class Copy(val lang: String, val lead: String, val password: String, val logIn: String, val wrong: String, val locked: String)
    val COPY = listOf(
        Copy("en", "Log in with the Homedroid dashboard password, shown in the Homedroid app on the phone.", "Password", "Log in",
            "Incorrect password", "Too many password attempts. Try again in %1 seconds."),
        Copy("pt-BR", "Entre com a senha do painel do Homedroid, exibida no app Homedroid do celular.", "Senha", "Entrar",
            "Senha incorreta", "Muitas tentativas de senha. Tente de novo em %1 segundos."),
        Copy("ar", "سجّل الدخول بكلمة مرور لوحة تحكم Homedroid الظاهرة في تطبيق Homedroid على الهاتف.", "كلمة المرور", "تسجيل الدخول",
            "كلمة المرور غير صحيحة", "محاولات كثيرة لكلمة المرور. حاول مجددًا بعد %1 ثانية."),
        Copy("ru", "Войдите с паролем панели Homedroid — он показан в приложении Homedroid на телефоне.", "Пароль", "Войти",
            "Неверный пароль", "Слишком много попыток ввода пароля. Повторите через %1 с."),
        Copy("de", "Melde dich mit dem Homedroid-Dashboard-Passwort an, das in der Homedroid-App auf dem Handy angezeigt wird.", "Passwort", "Anmelden",
            "Falsches Passwort", "Zu viele Passwortversuche. Versuche es in %1 Sekunden erneut."),
        Copy("es", "Inicia sesión con la contraseña del panel de Homedroid, que aparece en la app Homedroid del teléfono.", "Contraseña", "Iniciar sesión",
            "Contraseña incorrecta", "Demasiados intentos de contraseña. Vuelve a intentarlo en %1 segundos."),
        Copy("zh-TW", "請使用 Homedroid 控制台密碼登入，密碼顯示在手機上的 Homedroid 應用程式中。", "密碼", "登入",
            "密碼錯誤", "密碼嘗試次數過多。請在 %1 秒後再試。"),
        Copy("zh-CN", "请使用 Homedroid 控制台密码登录，密码显示在手机上的 Homedroid 应用中。", "密码", "登录",
            "密码错误", "密码尝试次数过多。请在 %1 秒后再试。"),
    )

    /** The first of the browser's languages the page is translated into; English otherwise. */
    fun copy(acceptLanguage: String?): Copy {
        for (tag in acceptLanguage.orEmpty().split(',').map { it.substringBefore(';').trim().lowercase() }) {
            val parts = tag.split('-', '_')
            val lang = when (parts[0]) {
                "pt" -> "pt-BR"
                "zh" -> if (isTraditionalChinese(parts)) "zh-TW" else "zh-CN"
                else -> parts[0]
            }
            return COPY.firstOrNull { it.lang == lang } ?: continue
        }
        return COPY[0]
    }

    /** The script decides when the tag names one; otherwise Taiwan, Hong Kong and Macau write Traditional. */
    private fun isTraditionalChinese(parts: List<String>) =
        "hant" in parts || ("hans" !in parts && parts.any { it == "tw" || it == "hk" || it == "mo" })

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
 * on [GateAuthCore.APP_HOST]:[internalPort] once allowed (see [GateCore]). Proxies the raw bytes,
 * so every method, long polls and WebSockets work, one request per connection. The client's bytes
 * after its first request only reach the app once the app itself has switched to WebSocket (101),
 * so a second request can never ride along unchecked.
 *
 * [session] says whether a request carries a dashboard session; [login] checks a password
 * (with the dashboard's lockout) and returns the Set-Cookie for a new session, or an error.
 * [auth] checks the app's own credentials; without it only a session passes.
 * [enforce] false (the user turned this app's login off) passes everything on.
 */
class AppGate(
    val name: String,
    val port: Int,
    val internalPort: Int,
    private val auth: GateAuth? = null,
    /** Send the app its own loopback address as Host, for apps that refuse other names there. */
    private val rewriteHost: Boolean = false,
    private val cookieNames: Collection<String>,
    private val session: (Request) -> Boolean,
    private val login: (Request, String) -> Result<String>,
    /** The dashboard firewall: a gate login gives a dashboard session, so it applies to logging in. */
    private val allowed: (Request) -> Boolean = { true },
    private val enforce: () -> Boolean = { true },
    bindAddress: InetAddress? = null,
    /** The dashboard's HTTPS certificate: the port then answers https:// too (see [Http.sniffTls]). */
    tls: javax.net.ssl.SSLContext? = null,
    /** The dashboard is HTTPS only: browsers on the network go to https:// here too, and the password is refused over plain HTTP. */
    private val httpsOnly: () -> Boolean = { false },
    /** Clients HTTPS only doesn't apply to: this phone itself and loopback proxies (Tailscale Serve), as on the dashboard. */
    private val httpsExempt: (String) -> Boolean = HttpsCore::loopback,
) {
    private val speaksTls = tls != null

    // Its own pool: long polls and WebSockets each hold a thread, and never the dashboard's.
    private val http = Http(port, threads = 128, bindAddress = bindAddress, sniffTls = tls, perAddress = 32, handler = ::handle)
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

    /**
     * The session cookie goes to every port of the phone's address, so a page served by another
     * app could use it: it only counts for requests from this gate's own pages.
     */
    private fun signedIn(r: Request) = session(r) && AuthSecurity.browserAllowed("GET", r.headers)

    /**
     * HTTPS only, as on the dashboard: a browser opening a page over plain HTTP is sent to https://
     * on this same port, and the login form refuses the password there. Scripts using the app's own
     * credentials keep working over HTTP.
     */
    private fun httpsOnlyAnswer(r: Request): Response? {
        if (!speaksTls || r.secure || !httpsOnly() || httpsExempt(r.remote)) return null
        val host = HttpsCore.host(r.headers["host"])
        val login = r.path == GateCore.LOGIN
        val page = r.method == "GET" && (login || r.headers["accept"].orEmpty().contains("text/html"))
        if (page && host != null) return Response(302, ByteArray(0), "text/plain", mapOf("Location" to "https://$host:$localPort${r.target}"))
        if (login || page) return Response.error(403, "This phone is HTTPS only: open https://${host ?: "<phone>"}:$localPort")
        return null
    }

    private fun handle(r: Request): Response {
        if (r.target.any { it <= ' ' || it.code == 127 }) return Response.error(400, "bad request")
        httpsOnlyAnswer(r)?.let { return it }
        val signedIn = signedIn(r)
        if (!enforce()) return proxied(r, signedIn, null)
        var action = GateCore.decide(r.method, r.path, r.headers["accept"], signedIn)
        var verified: GateAuth.Result? = null
        if (!signedIn && !r.path.startsWith(GateCore.PREFIX)) {
            // By the connecting address: a forwarding header from a loopback peer (a tailnet visitor) is no proof.
            val checked = auth?.check(r.headers, r.remote)
            if (checked != null && checked.retrySeconds > 0 && !checked.accepted) return Response.json(
                org.json.JSONObject().put("error", "Too many wrong keys or passwords. Try again in ${checked.retrySeconds} seconds."),
                429, mapOf("Retry-After" to checked.retrySeconds.toString()))
            if (checked?.accepted == true) {
                verified = checked
                action = GateCore.decide(r.method, r.path, r.headers["accept"], false, credentials = true)
            }
        }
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
            GateCore.Action.PROXY -> proxied(r, signedIn, verified)
        }
    }

    /** Passes [r] on, closing the connection once what allowed it no longer does. */
    private fun proxied(r: Request, signedIn: Boolean, verified: GateAuth.Result?): Response {
        val valid = {
            !enforce() || (signedIn && session(r)) || (verified != null && auth?.stamp() == verified.stamp)
        }
        // Apart from anonymous clients, so their failed logins never block a signed-in browser's.
        val source = auth?.source(if (signedIn) "session:${r.remote}" else r.remote)
        return Response(200, ByteArray(0), raw = { client, input, out -> proxy(r, client, input, out, source, valid) })
    }

    private fun proxy(r: Request, client: Socket, input: InputStream, out: OutputStream, source: InetAddress?, valid: () -> Boolean) {
        val upstream = try {
            GateAuthCore.connect(internalPort, source)
        } catch (_: IOException) {
            val msg = "$name isn't running. Start it from the Homedroid dashboard (Modules)."
            out.write(("HTTP/1.1 502 Bad Gateway\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${msg.toByteArray().size}\r\n" +
                "Connection: close\r\n\r\n$msg").toByteArray())
            out.flush()
            return
        }
        upstream.use { up ->
            // Logging out, a changed key or turning the login back on also ends what is still open.
            val lease = leases.scheduleWithFixedDelay({
                if (!runCatching(valid).getOrDefault(false)) { runCatching { client.close() }; runCatching { up.close() } }
            }, 1, 1, TimeUnit.SECONDS)
            try {
                relay(r, client, input, out, up)
            } finally {
                lease.cancel(false)
            }
        }
    }

    private fun relay(r: Request, client: Socket, input: InputStream, out: OutputStream, up: Socket) {
        up.soTimeout = 15 * 60_000 // long polls answer well within this
        val upOut = up.getOutputStream()
        val upgrade = r.method == "GET" && r.length == 0L && GateCore.isUpgrade(r.headers)
        val host = if (rewriteHost) "${GateAuthCore.APP_HOST}:$internalPort" else r.headers["host"].orEmpty()
        upOut.write(GateCore.requestHead(r.method, r.target, r.headers, host, cookieNames, r.remote, upgrade, r.version).toByteArray())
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
