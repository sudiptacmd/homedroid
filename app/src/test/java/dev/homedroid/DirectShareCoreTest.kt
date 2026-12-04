package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors

class DirectShareCoreTest {
    private val core = DirectShareCore()
    private val sdp = listOf(
        "v=0", "o=- 7 2 IN IP4 127.0.0.1", "s=-", "t=0 0",
        "m=application 9 UDP/DTLS/SCTP webrtc-datachannel", "c=IN IP4 0.0.0.0",
        "a=candidate:3243 1 udp 2122260223 example.local 53721 typ host generation 0",
        "a=fingerprint:sha-256 ${List(32) { "A9" }.joinToString(":")}", "a=sctp-port:5000", "",
    ).joinToString("\r\n")

    @Test fun oneUseInviteExchangesOnlyOtherPeersDescription() {
        val room = core.handle("create", JSONObject())
        val host = credentials(room)
        val invite = credentials(room, "invite")
        assertTrue(room.getString("room").matches(Regex("[0-9a-f]{32}")))
        assertTrue(host.getString("token").matches(Regex("[0-9a-f]{64}")))
        assertNotEquals(host.getString("token"), invite.getString("token"))
        assertFalse(core.handle("poll", host).getBoolean("joined"))
        assertTrue(core.handle("poll", host).isNull("description"))
        problem(404) { core.handle("poll", invite) }
        problem(404) { core.handle("join", host) }
        val guest = credentials(room).put("token", core.handle("join", invite).getString("token"))
        assertNotEquals(guest.getString("token"), invite.getString("token"))
        assertNotEquals(guest.getString("token"), host.getString("token"))
        problem(404) { core.handle("join", invite) }
        assertTrue(core.handle("poll", host).getBoolean("joined"))
        problem(409) { core.handle("signal", signal(guest, "answer")) }
        problem(409) { core.handle("signal", signal(host, "answer")) }
        assertTrue(core.handle("signal", signal(host, "offer")).getBoolean("ok"))
        assertTrue(core.handle("signal", signal(host, "offer")).getBoolean("ok"))
        problem(409) { core.handle("signal", signal(host, "offer", sdp.replace("o=- 7", "o=- 8"))) }
        assertTrue(core.handle("poll", host).isNull("description"))
        assertEquals(sdp, core.handle("poll", guest).getJSONObject("description").getString("sdp"))
        val answer = sdp.replace("o=- 7", "o=- 9").replace("UDP/DTLS/SCTP", "TCP/DTLS/SCTP")
        assertTrue(core.handle("signal", signal(guest, "answer", answer)).getBoolean("ok"))
        assertEquals(answer, core.handle("poll", host).getJSONObject("description").getString("sdp"))
    }

    @Test fun malformedAndOversizedMessagesNeverBecomeSignals() {
        val room = core.handle("create", JSONObject())
        val host = credentials(room)
        listOf(
            sdp.replace("m=application", "m=audio"),
            sdp.replace("typ host", "typ relay"),
            sdp.replace("a=fingerprint:", "a=unknown:"),
            sdp + "m=audio 9 UDP/TLS/RTP/SAVPF 111\r\n",
            sdp + "x=" + "a".repeat(DirectShareCore.MAX_SDP),
            "file payload",
        ).forEach { malformed -> problem(400) { core.handle("signal", signal(host, "offer", malformed)) } }
        problem(400) { core.handle("signal", signal(host, "offer").put("file", "unexpected")) }
        problem(400) { core.handle("signal", signal(host, "rollback")) }
        problem(400) { core.handle("poll", credentials(room).put("token", 42)) }
        problem(404) { core.handle("poll", credentials(room).put("token", "0".repeat(64))) }
        val guest = credentials(room).put("token", core.handle("join", credentials(room, "invite")).getString("token"))
        assertTrue(core.handle("poll", guest).isNull("description"))
    }

    @Test fun closeRevokesTheInviteAndPurgesDescriptionsBeforeTheTombstoneExpires() {
        var now = 0L
        val rooms = DirectShareCore(clock = { now })
        val first = rooms.handle("create", JSONObject())
        val host = credentials(first)
        val invite = credentials(first, "invite")
        rooms.handle("leave", host)
        problem(404) { rooms.handle("join", invite) }
        val second = rooms.handle("create", JSONObject())
        val secondHost = credentials(second)
        val guest = credentials(second).put("token", rooms.handle("join", credentials(second, "invite")).getString("token"))
        rooms.handle("signal", signal(secondHost, "offer"))
        rooms.handle("leave", secondHost)
        now += DirectShareCore.CLOSED_MS - 1
        rooms.handle("leave", secondHost)
        val poll = rooms.handle("poll", guest)
        assertTrue(poll.getBoolean("closed"))
        assertTrue(poll.isNull("description"))
        problem(409) { rooms.handle("signal", signal(guest, "answer")) }
        now++
        problem(404) { rooms.handle("poll", guest) }
    }

    @Test fun roomCapacityAndExpiryAreFixedDespitePolling() {
        var now = 10L
        val rooms = DirectShareCore(clock = { now })
        val created = List(DirectShareCore.MAX_ROOMS) { rooms.handle("create", JSONObject()) }
        problem(429) { rooms.handle("create", JSONObject()) }
        now += DirectShareCore.ROOM_MS - 1
        assertFalse(rooms.handle("poll", credentials(created.first())).getBoolean("closed"))
        now++
        problem(404) { rooms.handle("join", credentials(created.first(), "invite")) }
        assertNotEquals(created.first().getString("room"), rooms.handle("create", JSONObject()).getString("room"))
    }

    @Test fun concurrentJoinsConsumeTheInviteExactlyOnce() {
        val invite = credentials(core.handle("create", JSONObject()), "invite").toString()
        val threads = Executors.newFixedThreadPool(4)
        try {
            val attempts = List(12) { threads.submit<Int> {
                try {
                    core.handle("join", JSONObject(invite))
                    200
                } catch (e: DirectShareCore.Problem) { e.status }
            } }
            assertEquals(listOf(200) + List(11) { 404 }, attempts.map { it.get() }.sorted())
        } finally { threads.shutdownNow() }
    }

    @Test fun httpBoundaryChecksOriginsAuthenticationContentTypeAndRequestSize() {
        val share = DirectShare()
        fun request(action: String, body: String = "{}", headers: Map<String, String> = emptyMap(),
                    length: Long = body.toByteArray().size.toLong(), query: Map<String, String> = emptyMap()): Request {
            return Request("POST", "${DirectShare.API}/$action", query, mapOf(
                "content-type" to "application/json", "x-homedroid-request" to "1", "host" to "phone.test",
            ) + headers, ByteArrayInputStream(body.toByteArray()), length, "127.0.0.1")
        }
        val denied = share.handle(request("create")) { Response.error(401, "sign in") }
        assertEquals(401, denied.status)
        assertEquals("no-store", denied.headers["Cache-Control"])
        assertEquals(403, share.handle(request("create", headers = mapOf("origin" to "https://other.test"))) { fail("Cross-origin request reached authorization"); null }.status)
        assertEquals(403, share.handle(request("create", headers = mapOf("x-homedroid-request" to ""))) { null }.status)
        assertEquals(400, share.handle(request("create", headers = mapOf("content-type" to "text/plain"))) { null }.status)
        assertEquals(400, share.handle(request("create", length = 65_537)) { null }.status)
        assertEquals(400, share.handle(request("create", query = mapOf("token" to "value"))) { null }.status)
        assertEquals(400, share.handle(request("create", body = "[null]")) { null }.status)
        val created = share.handle(request("create", headers = mapOf("origin" to "https://phone.test"))) { null }
        assertEquals(200, created.status)
        val invite = credentials(JSONObject(String(created.body)), "invite")
        val joined = share.handle(request("join", body = invite.toString())) { fail("Guests do not need dashboard authorization"); null }
        assertEquals(200, joined.status)
        assertEquals("no-referrer", joined.headers["Referrer-Policy"])
    }

    private fun credentials(room: JSONObject, field: String = "token") = JSONObject()
        .put("room", room.getString("room")).put("token", room.getString(field))

    private fun signal(credentials: JSONObject, type: String, description: String = sdp) = JSONObject(credentials.toString())
        .put("description", JSONObject().put("type", type).put("sdp", description))

    private fun problem(status: Int, action: () -> Unit) {
        assertEquals(status, assertThrows(DirectShareCore.Problem::class.java) { action() }.status)
    }
}
