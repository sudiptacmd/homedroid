package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClusterTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun identity(name: String) = ClusterIdentity.load(tmp.newFolder(name))

    @Test fun identityIsSelfSignedAndStable() {
        val dir = tmp.newFolder("id")
        val a = ClusterIdentity.load(dir)
        a.cert.verify(a.cert.publicKey)
        a.cert.checkValidity()
        assertTrue(Peer.FP.matches(a.fingerprint))
        assertEquals(a.fingerprint, ClusterIdentity.load(dir).fingerprint)
        assertNotEquals(a.fingerprint, identity("other").fingerprint)
    }

    @Test fun pairingCodeIsSymmetricAndTenDigits() {
        val a = "a".repeat(64); val b = "b".repeat(64); val c = "c".repeat(64)
        assertEquals(ClusterState.code(a, b), ClusterState.code(b, a))
        assertTrue(Regex("[0-9]{10}").matches(ClusterState.code(a, b)))
        assertNotEquals(ClusterState.code(a, b), ClusterState.code(a, c))
    }

    @Test fun mutualTlsCarriesTheClientIdentityAndPinsTheServer() {
        val server = identity("server"); val client = identity("client"); val stranger = identity("stranger")
        val http = Http(0, ClusterTls.server(server)) { r ->
            if (r.method == "POST") Response.json(JSONObject().put("peer", r.peer).put("body", String(r.body)))
            else Response.json(JSONObject().put("peer", r.peer))
        }
        http.start()
        try {
            val port = http.localPort
            val (status, o) = PeerHttp.json(client, "127.0.0.1", port, server.fingerprint, "GET", "/hello")
            assertEquals(200, status)
            assertEquals(client.fingerprint, o.getString("peer"))
            // Unpinned, for a first pairing request: the server's certificate is reported back.
            PeerHttp.request(client, "127.0.0.1", port, null, "GET", "/hello").use { assertEquals(server.fingerprint, it.fingerprint) }
            // Pinned to another phone: refused before anything is sent.
            assertThrows(java.io.IOException::class.java) {
                PeerHttp.json(client, "127.0.0.1", port, stranger.fingerprint, "GET", "/hello")
            }
            val (_, echo) = PeerHttp.json(client, "127.0.0.1", port, server.fingerprint, "POST", "/x", JSONObject().put("a", 1))
            assertEquals("{\"a\":1}", echo.getString("body"))
        } finally { http.stop() }
    }

    @Test fun pinnedClientContextIsReusedAcrossRequestsAndSupportsGzipOverMutualTls() {
        val server = identity("server-reuse"); val client = identity("client-reuse"); val wrong = identity("wrong-reuse")
        val payload = JSONObject().put("items", JSONArray((1..40).map { "module-$it-running" })).toString()
        val http = Http(0, ClusterTls.server(server)) { Response(200, payload.toByteArray(), "application/json") }
        http.start()
        try {
            val ctx1 = ClusterTls.clientContextFor(client, server.fingerprint)
            val ctx2 = ClusterTls.clientContextFor(client, server.fingerprint)
            assertSame(ctx1, ctx2)
            assertNotSame(ctx1, ClusterTls.clientContextFor(client, wrong.fingerprint))

            repeat(5) {
                PeerHttp.request(
                    client, "127.0.0.1", http.localPort, server.fingerprint, "GET", "/api/overview",
                    headers = mapOf("accept-encoding" to "gzip"),
                ).use { res ->
                    assertEquals(200, res.status)
                    assertEquals("gzip", res.headers["content-encoding"])
                    val raw = res.body.use { it.readBytes() }
                    assertTrue(raw.size < payload.length)
                    val decoded = java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(raw)).use { it.readBytes().toString(Charsets.UTF_8) }
                    assertEquals(payload, decoded)
                }
            }
            assertThrows(java.io.IOException::class.java) {
                PeerHttp.json(client, "127.0.0.1", http.localPort, wrong.fingerprint, "GET", "/api/overview")
            }
        } finally { http.stop() }
    }

    @Test fun plainHttpClientsCannotTalkToTheClusterPort() {
        val server = identity("server")
        val http = Http(0, ClusterTls.server(server)) { Response.ok() }
        http.start()
        try {
            java.net.Socket("127.0.0.1", http.localPort).use { s ->
                s.soTimeout = 4000
                s.getOutputStream().write("GET / HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
                val reply = s.getInputStream().readBytes()
                assertFalse(String(reply).contains("200 OK"))
            }
        } finally { http.stop() }
    }

    private fun peer(id: Char, fp: Char = id, address: String = "10.0.0.${id.code % 200}") =
        Peer.from(JSONObject().put("id", id.toString().repeat(16)).put("name", "Phone $id").put("model", "Model")
            .put("fingerprint", fp.toString().repeat(64)).put("address", address))!!

    @Test fun approvedRequestBecomesAMemberAndSurvivesARestart() {
        var saved = "{}"
        val state = ClusterState("{}", "f".repeat(64), persist = { saved = it })
        val code = state.request(peer('a'), "10.0.0.5").getOrThrow()
        assertEquals(ClusterState.code("f".repeat(64), "a".repeat(64)), code)
        assertEquals("pending", state.requestState("a".repeat(64)))
        assertEquals(1, state.pending().size)
        assertNotNull(state.approve("a".repeat(16)))
        assertEquals("approved", state.requestState("a".repeat(64)))
        assertEquals("a".repeat(64), state.byFingerprint("a".repeat(64))?.fingerprint)
        val again = ClusterState(saved, "f".repeat(64))
        assertEquals(state.id, again.id)
        assertEquals(listOf("a".repeat(16)), again.peers().map { it.id })
    }

    @Test fun rejectedAndExpiredRequestsDoNotJoin() {
        var now = 0L
        val state = ClusterState("{}", "f".repeat(64), clock = { now })
        state.request(peer('a'), "10.0.0.5").getOrThrow()
        assertTrue(state.reject("a".repeat(16)))
        assertEquals("rejected", state.requestState("a".repeat(64)))
        assertNull(state.approve("a".repeat(16)))
        state.request(peer('b'), "10.0.0.6").getOrThrow()
        now += ClusterState.PAIR_TIMEOUT + 1
        assertEquals("expired", state.requestState("b".repeat(64)))
        assertNull(state.approve("b".repeat(16)))
        assertTrue(state.peers().isEmpty())
    }

    @Test fun pairingRequestsAreRateLimitedPerAddressAndNeverWithSelf() {
        val state = ClusterState("{}", "f".repeat(64))
        assertTrue(state.request(peer('a', fp = 'f'), "10.0.0.5").isFailure)
        for (c in listOf('1', '2', '3', '4', '5')) assertTrue(state.request(peer(c), "10.0.0.9").isSuccess)
        assertTrue(state.request(peer('6'), "10.0.0.9").isFailure)
        assertTrue(state.request(peer('6'), "10.0.0.10").isSuccess)
        assertTrue(state.pending().size <= 4)
    }

    @Test fun membersFromAPeerSkipSelfAndConflictingIdentities() {
        val self = "f".repeat(64)
        val state = ClusterState("{}", self)
        state.add(peer('a'))
        val list = JSONArray()
            .put(peer('b').toJson())
            .put(peer('c', fp = 'f').toJson()) // claims this phone's certificate
            .put(JSONObject(peer('a', fp = 'd').toJson().toString())) // a known id with another certificate
            .put(JSONObject().put("id", state.id).put("fingerprint", "e".repeat(64)))
            .put(JSONObject().put("id", "../etc").put("fingerprint", "x"))
        val added = state.addMembers(list)
        assertEquals(listOf("b".repeat(16)), added.map { it.id })
        assertEquals("a".repeat(64), state.peer("a".repeat(16))!!.fingerprint)
        assertEquals(2, state.peers().size)
    }

    @Test fun tailscaleAddressIsKeptWhileItAnswers() {
        var saves = 0
        val state = ClusterState("{}", "f".repeat(64), persist = { saves++ })
        val p = peer('a', address = "100.101.102.103")
        state.add(p)
        val before = saves
        state.seen(p, "192.168.0.20") // mDNS or a request over Wi-Fi
        assertEquals("100.101.102.103", p.address)
        assertEquals(before, saves)
        state.seen(p, "100.64.0.9") // a new Tailscale address is still followed
        assertEquals("100.64.0.9", p.address)
    }

    @Test fun lanAddressReplacesATailscaleAddressThatStoppedAnswering() {
        val state = ClusterState("{}", "f".repeat(64))
        val p = peer('a', address = "100.101.102.103")
        state.add(p)
        p.failing = true
        state.seen(p, p.address) // it answers again
        state.seen(p, "192.168.0.20")
        assertEquals("100.101.102.103", p.address)
        p.failing = true
        state.seen(p, "192.168.0.20")
        assertEquals("192.168.0.20", p.address)
        assertFalse(p.failing)
        state.seen(p, "192.168.0.21") // LAN addresses change freely, as before
        assertEquals("192.168.0.21", p.address)
    }

    @Test fun peerAddressesCannotCarryPathsOrHeaders() {
        assertTrue(Peer.validHost("192.168.1.20"))
        assertTrue(Peer.validHost("fe80::1%wlan0"))
        assertFalse(Peer.validHost("evil.com/x"))
        assertFalse(Peer.validHost("a b"))
        assertFalse(Peer.validHost("a\r\nHost: x"))
        assertEquals("", Peer.from(peer('a').toJson().put("address", "x/y"))!!.address)
    }

    @Test fun requestsThroughALocalForwardKeepTheMembersRealAddress() {
        for (local in listOf("127.0.0.1", "127.1.2.3", "::1", "0:0:0:0:0:0:0:1", "::ffff:127.0.0.1", "0.0.0.0", "::", "localhost")) {
            assertTrue(local, Peer.isLocal(local))
        }
        for (remote in listOf("192.168.1.20", "10.0.2.2", "1::", "fe80::1%wlan0", "phone.lan", "cafe", "100")) {
            assertFalse(remote, Peer.isLocal(remote))
        }
        var saves = 0
        val state = ClusterState("{}", "f".repeat(64), persist = { saves++ })
        val p = peer('a').apply { address = "192.168.1.20" }
        state.add(p)
        saves = 0
        state.seen(p, "127.0.0.1")
        assertEquals("192.168.1.20", p.address)
        assertEquals(0, saves)
        state.seen(p, "192.168.1.30")
        assertEquals("192.168.1.30", p.address)
        assertEquals(1, saves)
    }

    @Test fun durableWritesReplaceTheFileAndLeaveNoTemporary() {
        val dir = tmp.newFolder("durable")
        val f = java.io.File(dir, "state.json")
        assertTrue(writeDurably(f, "one".toByteArray()))
        assertTrue(writeDurably(f, "two".toByteArray()))
        assertEquals("two", f.readText())
        assertEquals(listOf("state.json"), dir.list()!!.toList())
    }

    @Test fun removalIsRetriedUntilEveryMemberConfirmsAndSurvivesARestart() {
        var saved = "{}"
        val state = ClusterState(saved, "f".repeat(64), persist = { saved = it })
        val (a, b, x) = listOf(peer('a'), peer('b'), peer('c'))
        listOf(a, b, x).forEach { state.add(it) }
        state.remove(x.id)
        val again = ClusterState(saved, "f".repeat(64), persist = { saved = it })
        val aNotice = again.removalsFor(a.id).single()
        assertEquals(x.id, aNotice.id)
        again.removalConfirmed(aNotice, again.peer(a.id)!!)
        assertTrue(again.removalsFor(a.id).isEmpty())
        assertEquals(listOf(x.id), again.removalsFor(b.id).map { it.id })
        // A member that is removed itself no longer needs telling.
        again.remove(b.id)
        assertTrue(again.removalsFor(b.id).isEmpty())
        assertEquals(listOf(b.id), again.removalsFor(a.id).map { it.id })
    }

    @Test fun aMemberThatMissedARemovalCannotBringThePhoneBack() {
        val state = ClusterState("{}", "f".repeat(64))
        val (a, b, x) = listOf(peer('a'), peer('b'), peer('c'))
        listOf(a, b, x).forEach { state.add(it) }
        state.remove(x.id)
        val list = JSONArray().put(x.toJson())
        assertTrue(state.addMembers(list, from = a.id).isEmpty())
        assertTrue(state.addMembers(list, from = a.id, paired = b.id).isEmpty())
        // Once confirmed, an older version's announcement is believed again.
        state.removalConfirmed(state.removalsFor(a.id).single(), a)
        assertEquals(1, state.addMembers(list, from = a.id).size)
        assertTrue(state.removalsFor(b.id).isEmpty())
    }

    @Test fun pairingARemovedPhoneAgainCancelsItsRemoval() {
        val state = ClusterState("{}", "f".repeat(64))
        val (a, x) = listOf(peer('a'), peer('c'))
        listOf(a, x).forEach { state.add(it) }
        state.remove(x.id)
        assertEquals(1, state.addMembers(JSONArray().put(x.toJson()), from = a.id, paired = x.id).size)
        assertTrue(state.removalsFor(a.id).isEmpty())
        state.remove(x.id)
        assertTrue(state.add(x))
        assertTrue(state.removalsFor(a.id).isEmpty())
    }

    @Test fun aRemovalHeardFromAnotherPhoneBlocksButIsNotRelayed() {
        val state = ClusterState("{}", "f".repeat(64))
        val (a, b, x) = listOf(peer('a'), peer('b'), peer('c'))
        listOf(a, b, x).forEach { state.add(it) }
        state.remove(x.id, by = a.id)
        assertTrue(state.removalsFor(b.id).isEmpty())
        assertTrue(state.addMembers(JSONArray().put(x.toJson()), from = b.id).isEmpty())
    }

    @Test fun anOldConfirmationCannotAcknowledgeASecondRemoval() {
        val state = ClusterState("{}", "f".repeat(64))
        val (a, x) = listOf(peer('a'), peer('c'))
        listOf(a, x).forEach { state.add(it) }
        state.remove(x.id)
        val first = state.removalsFor(a.id).single()
        state.add(x)
        assertFalse(state.removalPending(first, a))
        state.remove(x.id)
        state.removalConfirmed(first, a)
        assertEquals(x.id, state.removalsFor(a.id).single().id)
    }

    @Test fun removingAnApprovedPeerRequiresApprovalAgain() {
        val state = ClusterState("{}", "f".repeat(64))
        val x = peer('c')
        state.request(x, x.address).getOrThrow()
        assertNotNull(state.approve(x.id))
        assertTrue(state.remove(x.id))
        assertEquals("expired", state.requestState(x.fingerprint))
        state.request(x, x.address).getOrThrow()
        assertEquals("pending", state.requestState(x.fingerprint))
        assertNotNull(state.approve(x.id))
        assertFalse(state.removed(x))
    }

    @Test fun aDelayedNoticeForAnotherCertificateKeepsTheCurrentMember() {
        val state = ClusterState("{}", "f".repeat(64))
        val a = peer('a')
        val x = peer('c', fp = 'd')
        state.add(a)
        state.add(x)
        assertFalse(state.remove(x.id, by = a.id, fingerprint = "c".repeat(64)))
        assertSame(x, state.peer(x.id))
        assertTrue(state.remove(x.id, by = a.id)) // older senders only include the id
    }

    @Test fun receivedRemovalCanBeRetriedWhenWritingItFails() {
        var saved = "{}"
        var diskFull = true
        val state = ClusterState(saved, "f".repeat(64), persist = { saved = it }, persistRemoval = {
            if (diskFull) throw java.io.IOException()
            saved = it
        })
        val (a, x) = listOf(peer('a'), peer('c'))
        state.add(a)
        state.add(x)
        assertThrows(java.io.IOException::class.java) { state.remove(x.id, by = a.id) }
        assertNotNull(ClusterState(saved, "f".repeat(64)).peer(x.id))
        // Memory must say the same as the file: a refused write can't leave the phone half removed.
        assertNotNull(state.peer(x.id))
        diskFull = false
        state.remove(x.id, by = a.id)
        assertNull(ClusterState(saved, "f".repeat(64)).peer(x.id))
        assertNull(state.peer(x.id))
    }

    @Test fun clearingTheClusterKeepsItsMembersWhenTheWriteFails() {
        var saved = "{}"
        var diskFull = true
        val state = ClusterState(saved, "f".repeat(64), persist = { saved = it }, persistRemoval = {
            if (diskFull) throw java.io.IOException()
            saved = it
        })
        val a = peer('a')
        state.add(a)
        assertThrows(java.io.IOException::class.java) { state.clear() }
        assertSame(a, state.peer(a.id))
        assertEquals(listOf(a.id), ClusterState(saved, "f".repeat(64)).peers().map { it.id })
        diskFull = false
        state.clear()
        assertNull(state.peer(a.id))
        assertTrue(ClusterState(saved, "f".repeat(64)).peers().isEmpty())
    }
}
