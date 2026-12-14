package dev.homedroid

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** Public pairing endpoints, kept outside the dashboard's general and cluster APIs. */
class DirectShare(
    private val core: DirectShareCore = DirectShareCore(),
    private val lanNetworks: () -> List<Cidr> = { emptyList() },
) {
    fun handle(r: Request, authorize: () -> Response?): Response {
        val action = r.path.removePrefix("$API/")
        if (r.method != "POST" || action !in ACTIONS) return error(404, "No such share endpoint")
        if (!AuthSecurity.browserAllowed(r.method, r.headers)) return error(403, "Use the share page from its own address")
        if (r.query.isNotEmpty() || r.length !in 2..MAX_REQUEST.toLong() ||
            r.headers["content-type"]?.substringBefore(';')?.trim()?.equals("application/json", ignoreCase = true) != true) {
            return error(400, "Expected a small JSON share request")
        }
        val scope = if (action in DirectShareCore.LOBBY_ACTIONS) {
            DirectShareNetworkCore.scope(r.remote, r.headers, lanNetworks())
                ?: return error(403, "The device list is available on the local network")
        } else null
        if (action == "create") authorize()?.let { return Response(it.status, it.body, it.contentType, it.headers + NO_STORE) }
        return try {
            Response.json(core.handle(action, r.json(64 * 1024), scope), headers = NO_STORE)
        } catch (e: DirectShareCore.Problem) {
            error(e.status, e.message.orEmpty())
        } catch (_: JSONException) {
            error(400, "Invalid share JSON")
        } catch (_: IOException) {
            error(400, "Invalid share body")
        }
    }

    private fun error(status: Int, message: String) = Response.json(JSONObject().put("error", message), status, NO_STORE)

    companion object {
        const val API = "/api/direct-share"
        private const val MAX_REQUEST = 64 * 1024
        private val ACTIONS = setOf("create", "join", "signal", "poll", "leave") + DirectShareCore.LOBBY_ACTIONS
        private val NO_STORE = mapOf("Cache-Control" to "no-store", "Referrer-Policy" to "no-referrer")
        val PAGE_HEADERS = NO_STORE + mapOf(
            "Content-Security-Policy" to "default-src 'none'; script-src 'self'; worker-src 'self'; style-src 'unsafe-inline'; connect-src 'self'; img-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'",
            "X-Frame-Options" to "DENY",
        )
    }
}
