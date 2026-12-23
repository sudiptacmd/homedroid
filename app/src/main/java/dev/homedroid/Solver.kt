package dev.homedroid

import android.os.Build
import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A FlareSolverr-compatible service that passes Cloudflare's browser checks with the phone's own
 * WebView, so no second browser has to run inside Alpine (where Chromium can't start on some
 * kernels). Prowlarr's FlareSolverr proxy talks to it on 127.0.0.1:[SolverCore.PORT].
 *
 * It listens on the loopback interface only and answers only requests from this phone. The
 * request and answer handling is in [SolverCore]; this class runs the WebView.
 */
class Solver(private val ctx: Context, private val cfg: Config) {
    private class Answer(val ok: Boolean, val json: String)

    private val main = Handler(Looper.getMainLooper())

    /** One check at a time: each needs the WebView to itself, and more would only slow each other down. */
    private val one = Any()

    @Volatile private var http: Http? = null

    /** One line per request and what the page did, for the Logs button on the module's card. */
    val log = LogRing(200)

    private fun note(line: String) {
        Log.i(TAG, line)
        log.add("${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())} $line")
    }

    /** Why the last check failed, for the Modules page; null after a check that worked. */
    @Volatile var lastError: String? = null
        private set

    val running get() = http != null

    @Synchronized fun start() {
        if (!cfg.solverEnabled || http != null) return
        val server = Http(SolverCore.PORT, threads = 4, handler = ::handle, bindAddress = NetworkCore.LOOPBACK_V4)
        try {
            server.start()
            http = server
            note("Listening on 127.0.0.1:${SolverCore.PORT}")
        } catch (e: IOException) {
            Jobs.line("Cloudflare solver: port ${SolverCore.PORT} could not open: ${e.message}")
        }
    }

    @Synchronized fun stop() {
        http?.stop()
        http = null
    }

    private fun handle(r: Request): Response {
        // The tunnel also arrives from loopback; it names the real visitor in this header.
        // A web page open in a browser on this phone sends Origin; Prowlarr and other local programs don't.
        if (!isLoopback(r.remote) || r.headers["cf-connecting-ip"] != null || r.headers["origin"] != null) return Response.error(403, "Only apps on this phone can use the solver")
        return when {
            r.method == "GET" && (r.path == "/" || r.path == "/health") -> Response.json(SolverCore.health())
            r.method == "POST" && r.path == "/v1" -> v1(r)
            else -> Response.error(404, "Not found")
        }
    }

    private fun isLoopback(remote: String) =
        remote == "127.0.0.1" || remote == "::1" || remote == "0:0:0:0:0:0:0:1" || remote.startsWith("::ffff:127.")

    private fun v1(r: Request): Response {
        val start = System.currentTimeMillis()
        val parsed = SolverCore.parse(String(r.body, Charsets.UTF_8))
        val job = parsed.job ?: run {
            note("Refused a request: ${parsed.error}")
            return Response.json(SolverCore.error(parsed.error ?: "Bad request", start, System.currentTimeMillis()), 500)
        }
        // A name that points at this phone or the home network is refused too. Redirects are only checked by their
        // address (the browser does its own lookups), so this covers the address Prowlarr asked for.
        if (resolvesToPrivate(hostOf(job.url))) {
            note("Refused ${hostOf(job.url)}: it points at this phone or your home network")
            return Response.json(SolverCore.error("Addresses on this phone or your home network are not allowed", start, System.currentTimeMillis()), 500)
        }
        note("${job.method} ${hostOf(job.url)} (up to ${job.timeoutMs / 1000}s)")
        val answer = synchronized(one) { solve(job, start) }
        note("${hostOf(job.url)}: " + if (answer.ok) "answered in ${System.currentTimeMillis() - start} ms" else "failed")
        // Prowlarr reads the body of a 500 too, as FlareSolverr itself answers errors with one.
        return Response.json(answer.json, if (answer.ok) 200 else 500)
    }

    private fun resolvesToPrivate(host: String) = try {
        InetAddress.getAllByName(host).any(SolverCore::isPrivateAddress)
    } catch (_: Exception) {
        false // a name that doesn't resolve fails in the browser
    }

    private fun hostOf(url: String) = try { URI(url).host.orEmpty() } catch (_: Exception) { "?" }

    private fun fail(message: String, start: Long): Answer {
        Log.w(TAG, message)
        note("  $message")
        lastError = message
        return Answer(false, SolverCore.error(message, start, System.currentTimeMillis()))
    }

    private fun solve(job: SolverCore.Job, start: Long): Answer {
        val latch = CountDownLatch(1)
        val box = arrayOfNulls<Answer>(1)
        main.post {
            try {
                drive(job, start) { box[0] = it; latch.countDown() }
            } catch (e: Throwable) {
                box[0] = fail("The solver failed: ${e.message ?: e.javaClass.simpleName}", start)
                latch.countDown()
            }
        }
        val answered = latch.await(job.timeoutMs + 20_000, TimeUnit.MILLISECONDS)
        return box[0] ?: fail(if (answered) "No answer" else "Timed out", start)
    }

    /** Loads the page in a WebView and waits, on the main thread, until Cloudflare's check is passed or time runs out. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun drive(job: SolverCore.Job, start: Long, done: (Answer) -> Unit) {
        val web = try {
            WebView(ctx.applicationContext)
        } catch (e: Throwable) {
            done(fail("This phone's WebView can't start: ${e.message ?: e.javaClass.simpleName}", start))
            return
        }
        val token = Any()
        var finished = false
        var loaded = false
        var loadError: String? = null
        var clearPolls = 0
        var last: SolverCore.Page? = null
        val host = URI(job.url).host.orEmpty()
        val deadline = SystemClock.elapsedRealtime() + job.timeoutMs - 2_000
        val cm = CookieManager.getInstance()

        fun finish(a: Answer) {
            if (finished) return
            finished = true
            main.removeCallbacksAndMessages(token)
            try { web.stopLoading(); web.destroy() } catch (_: Throwable) {}
            done(a)
        }

        val ua = SolverCore.cleanUserAgent(web.settings.userAgentString)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
            userAgentString = ua
        }
        // Some checks read the window size; a WebView that was never shown has none unless it is given one.
        web.layout(0, 0, 1080, 1920)
        web.onResume()
        web.resumeTimers()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(web, true)
        // Start without this site's old cookies, but leave every other site's (and the dashboard's) alone.
        for (c in SolverCore.parseCookies(cm.getCookie(job.url), host)) cm.setCookie(job.url, "${c.name}=; Max-Age=0; Path=/")

        web.webViewClient = object : WebViewClient() {
            // Redirects may only lead to public web addresses.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = SolverCore.checkUrl(request.url.toString()) != null
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) { loaded = false }
            override fun onPageFinished(view: WebView, url: String?) { loaded = true }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && android.os.Build.VERSION.SDK_INT >= 23) loadError = error.description?.toString()
            }
        }

        fun collect() {
            web.evaluateJavascript("document.documentElement.outerHTML") { rawHtml ->
                if (finished) return@evaluateJavascript
                val finalUrl = web.url ?: job.url
                val finalHost = try { URI(finalUrl).host.orEmpty() } catch (_: Exception) { host }
                val cookies = SolverCore.mergeCookies(
                    SolverCore.parseCookies(cm.getCookie(job.url), host),
                    SolverCore.parseCookies(cm.getCookie(finalUrl), finalHost),
                )
                cm.flush()
                // A page that loads without a check sets no cookies, and that is a good answer: Prowlarr's own
                // test asks for such a page, and it decides by itself whether it still needs cookies.
                lastError = null
                note("  page ready, ${cookies.size} cookie${if (cookies.size == 1) "" else "s"}" + if (cookies.any { it.name == "cf_clearance" }) " (cf_clearance included)" else "")
                finish(Answer(true, SolverCore.ok(finalUrl, unquote(rawHtml), cookies, ua, start, System.currentTimeMillis())))
            }
        }

        val poll = object : Runnable {
            override fun run() {
                if (finished) return
                if (SystemClock.elapsedRealtime() > deadline) { finish(fail(loadError ?: "Timed out waiting for Cloudflare's check to pass", start)); return }
                web.evaluateJavascript(PROBE) { raw ->
                    if (finished) return@evaluateJavascript
                    val page = probe(raw, loaded && web.url?.startsWith("http") == true)
                    if (page != last) { last = page; note("  page: ${page?.name?.lowercase() ?: "unknown"}") }
                    when (page) {
                        SolverCore.Page.BLOCKED -> finish(fail("Cloudflare blocked this request: it is not a check that can be passed", start))
                        SolverCore.Page.CLEAR -> if (++clearPolls >= 2) collect() else postLater(main, this, token, POLL_MS)
                        else -> { clearPolls = 0; postLater(main, this, token, POLL_MS) }
                    }
                }
            }
        }

        if (job.method == "POST") web.postUrl(job.url, (job.postData ?: "").toByteArray()) else web.loadUrl(job.url)
        postLater(main, poll, token, POLL_MS)
    }

    /** What the page is now; a page that hasn't finished loading counts as still being a check. */
    private fun probe(raw: String?, ready: Boolean): SolverCore.Page? {
        if (!ready) return SolverCore.Page.CHALLENGE
        return try {
            val o = JSONObject(unquote(raw))
            SolverCore.classify(o.optString("t"), o.optString("x"), o.optBoolean("d"))
        } catch (_: Exception) {
            SolverCore.Page.CHALLENGE
        }
    }

    /** evaluateJavascript answers a string as a JSON string literal. */
    private fun unquote(raw: String?): String = try {
        (JSONTokener(raw ?: "null").nextValue() as? String).orEmpty()
    } catch (_: Exception) {
        ""
    }

    companion object {
        private const val TAG = "Solver"
        private const val POLL_MS = 700L

        // Title, the start of the visible text, and whether Cloudflare's challenge elements are still on the page.
        private const val PROBE = "(function(){var b=document.body;return JSON.stringify({t:document.title||'',x:b?b.innerText.slice(0,800):''," +
            "d:!!document.querySelector('#challenge-form,#challenge-running,#challenge-stage,#cf-challenge-running,.cf-browser-verification,#cf-please-wait')})})()"
    }
}

/** [Handler.postDelayed] with a token for removeCallbacksAndMessages, which Android 8 lacks as a call. */
private fun postLater(h: android.os.Handler, r: Runnable, token: Any, ms: Long) {
    if (Build.VERSION.SDK_INT >= 28) h.postDelayed(r, token, ms)
    else h.sendMessageDelayed(android.os.Message.obtain(h, r).apply { obj = token }, ms)
}
