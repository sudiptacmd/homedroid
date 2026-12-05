package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** A phone holds only the setup messages for one browser-to-browser data channel per room. */
class DirectShareCore(private val clock: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) }) {
    class Problem(val status: Int, message: String) : RuntimeException(message)

    private data class Description(val type: String, val sdp: String) {
        fun json() = JSONObject().put("type", type).put("sdp", sdp)
    }

    private class Room(val host: String, var invite: String?, var until: Long) {
        var guest: String? = null
        var offer: Description? = null
        var answer: Description? = null
        var closed = false
    }

    private data class Seat(val room: String, val token: String, val host: Boolean, val peerId: String, val peerKind: String) {
        fun json() = JSONObject().put("room", room).put("token", token).put("host", host)
            .put("peer", JSONObject().put("id", peerId).put("kind", peerKind))
    }

    private class Visitor(val scope: String, val kind: String, val token: String, var until: Long) {
        var seat: Seat? = null
    }

    private val random = SecureRandom()
    private val rooms = mutableMapOf<String, Room>()
    private val visitors = mutableMapOf<String, Visitor>()

    @Synchronized fun handle(action: String, body: JSONObject, scope: String? = null): JSONObject {
        val now = clock()
        rooms.values.removeAll { it.until <= now }
        visitors.values.removeAll { it.until <= now }
        if (action in LOBBY_ACTIONS) return lobby(action, body, scope ?: throw Problem(403, "LAN required"), now)
        if (action == "create") return create(body, now)

        val fields = if (action == "signal") setOf("room", "token", "description") else setOf("room", "token")
        val id = body.opt("room") as? String
        val token = body.opt("token") as? String
        if (body.keys().asSequence().toSet() != fields || id == null || !ROOM_ID.matches(id) ||
            token == null || !TOKEN.matches(token)) invalid()

        val room = rooms[id]
        if (room == null) {
            // The SDP can expire while the browsers are still transferring directly.
            if (action == "leave" && visitors.values.any { it.seat?.room == id && matches(it.seat?.token, token) }) {
                close(id, now)
                return ok()
            }
            missing()
        }
        if (action == "join") {
            if (!matches(room.invite, token)) missing()
            val guest = secret(TOKEN_BYTES)
            room.guest = guest
            room.invite = null
            return JSONObject().put("token", guest)
        }

        val host = matches(room.host, token)
        if (!host && !matches(room.guest, token)) missing()
        return when (action) {
            "poll" -> JSONObject().put("joined", room.guest != null).put("closed", room.closed)
                .put("description", (if (host) room.answer else room.offer)?.json() ?: JSONObject.NULL)
            "signal" -> signal(room, host, body.optJSONObject("description"))
            "leave" -> { close(id, now); ok() }
            else -> missing()
        }
    }

    private fun create(body: JSONObject, now: Long): JSONObject {
        if (body.length() != 0) invalid()
        val (id, room) = newRoom(now, secret(TOKEN_BYTES))
        return JSONObject().put("room", id).put("token", room.host).put("invite", room.invite)
    }

    private fun newRoom(now: Long, invite: String?): Pair<String, Room> {
        if (rooms.size >= MAX_ROOMS) throw Problem(429, "Too many share rooms")
        val id = newId(rooms)
        val room = Room(secret(TOKEN_BYTES), invite, now + ROOM_MS)
        rooms[id] = room
        return id to room
    }

    private fun lobby(action: String, body: JSONObject, scope: String, now: Long): JSONObject {
        if (action == "enter") {
            val kind = body.opt("kind") as? String ?: invalid()
            if (body.length() != 1 || kind !in DEVICE_KINDS) invalid()
            if (visitors.size >= MAX_VISITORS) throw Problem(429, "Too many devices")
            val id = newId(visitors)
            val visitor = Visitor(scope, kind, secret(TOKEN_BYTES), now + PRESENCE_MS)
            visitors[id] = visitor
            return JSONObject().put("device", id).put("key", visitor.token)
        }

        val fields = if (action == "connect") setOf("device", "key", "peer") else setOf("device", "key")
        val id = body.opt("device") as? String ?: invalid()
        val key = body.opt("key") as? String ?: invalid()
        if (body.keys().asSequence().toSet() != fields || !ROOM_ID.matches(id) || !TOKEN.matches(key)) invalid()
        val visitor = visitors[id]?.takeIf { it.scope == scope && matches(it.token, key) } ?: missing()
        visitor.until = now + PRESENCE_MS
        return when (action) {
            "devices" -> JSONObject()
                .put("peers", JSONArray(visitors.filter { (peerId, peer) -> peerId != id && peer.scope == scope }
                    .map { (peerId, peer) -> JSONObject().put("id", peerId).put("kind", peer.kind).put("busy", peer.seat != null) }))
                .put("connection", visitor.seat?.json() ?: JSONObject.NULL)
            "connect" -> connect(id, visitor, body.opt("peer") as? String ?: invalid(), now)
            "depart" -> {
                visitor.seat?.let { close(it.room, now) }
                visitors.remove(id)
                ok()
            }
            else -> missing()
        }
    }

    private fun connect(id: String, visitor: Visitor, peerId: String, now: Long): JSONObject {
        if (!ROOM_ID.matches(peerId) || id == peerId) invalid()
        visitor.seat?.let { if (it.peerId == peerId) return it.json() else conflict() }
        val peer = visitors[peerId]?.takeIf { it.scope == visitor.scope } ?: missing()
        if (peer.seat != null) conflict()

        val (roomId, room) = newRoom(now, null)
        val guest = secret(TOKEN_BYTES)
        room.guest = guest
        peer.seat = Seat(roomId, guest, false, id, visitor.kind)
        val seat = Seat(roomId, room.host, true, peerId, peer.kind)
        visitor.seat = seat
        return seat.json()
    }

    private fun close(id: String, now: Long) {
        visitors.values.forEach { if (it.seat?.room == id) it.seat = null }
        rooms[id]?.takeUnless { it.closed }?.let { room ->
            room.closed = true
            room.until = minOf(room.until, now + CLOSED_MS)
            room.invite = null
            room.offer = null
            room.answer = null
        }
    }

    private fun newId(entries: Map<String, *>): String {
        var id = secret(ROOM_BYTES)
        while (id in entries) id = secret(ROOM_BYTES)
        return id
    }

    private fun signal(room: Room, host: Boolean, data: JSONObject?): JSONObject {
        if (data == null || data.keys().asSequence().toSet() != setOf("type", "sdp")) invalid()
        val type = data.opt("type") as? String ?: invalid()
        val sdp = data.opt("sdp") as? String ?: invalid()
        if (type !in setOf("offer", "answer") || !validSdp(sdp)) invalid()
        if (room.closed || type != (if (host) "offer" else "answer") || !host && room.offer == null) conflict()
        val previous = if (host) room.offer else room.answer
        val description = Description(type, sdp)
        if (previous != null && previous != description) conflict()
        if (host) room.offer = description else room.answer = description
        return ok()
    }

    private fun secret(bytes: Int) = ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    private fun matches(expected: String?, given: String) = expected != null &&
        MessageDigest.isEqual(expected.toByteArray(), given.toByteArray())

    companion object {
        val LOBBY_ACTIONS = setOf("enter", "devices", "connect", "depart")
        private val DEVICE_KINDS = setOf("computer", "phone", "tablet", "browser")
        const val MAX_VISITORS = 48
        const val PRESENCE_MS = 30_000L
        const val MAX_ROOMS = 32
        const val ROOM_MS = 5 * 60_000L
        const val CLOSED_MS = 15_000L
        const val MAX_SDP = 32 * 1024
        private const val ROOM_BYTES = 16
        private const val TOKEN_BYTES = 32
        private val ROOM_ID = Regex("[0-9a-f]{${ROOM_BYTES * 2}}")
        private val TOKEN = Regex("[0-9a-f]{${TOKEN_BYTES * 2}}")
        private val SDP_LINE = Regex("[a-z]=[ -~]*")
        private val DATA_MEDIA = Regex("m=application [0-9]+ (?:UDP|TCP)/DTLS/SCTP webrtc-datachannel")
        private val FINGERPRINT = Regex("a=fingerprint:sha-256 ([0-9a-f]{2}:){31}[0-9a-f]{2}", RegexOption.IGNORE_CASE)

        private fun validSdp(sdp: String): Boolean {
            if (sdp.length > MAX_SDP) return false
            val lines = sdp.split("\r\n", "\n").dropLastWhile { it.isEmpty() }
            if (lines.firstOrNull() != "v=0" || !lines.all(SDP_LINE::matches)) return false
            val media = lines.filter { it.startsWith("m=") }.singleOrNull() ?: return false
            return DATA_MEDIA.matches(media) && lines.any(FINGERPRINT::matches) &&
                lines.filter { it.startsWith("a=candidate:") }.all { line ->
                    val fields = line.split(' ', limit = 9)
                    fields.getOrNull(6) == "typ" && fields.getOrNull(7) == "host"
                }
        }

        private fun invalid(): Nothing = throw Problem(400, "Invalid share request")
        private fun missing(): Nothing = throw Problem(404, "Share room unavailable")
        private fun conflict(): Nothing = throw Problem(409, "Share room state changed")
        private fun ok() = JSONObject().put("ok", true)
    }
}
