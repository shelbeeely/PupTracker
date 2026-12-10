package com.puptracker.app

import com.puptracker.app.crdt.PeerIdentity
import com.puptracker.app.mesh.CircuitRelayAndStoreForward
import com.puptracker.app.mesh.CommunityRelayClient
import com.puptracker.app.mesh.NatStatus
import com.puptracker.app.mesh.QuicAndNatEngine
import com.puptracker.app.mesh.Secp256k1Schnorr
import com.puptracker.app.mesh.WssWebSocketClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class CommunityRelayAndSchnorrTest {

    @Test
    fun bip340OfficialVector0SignAndVerifyMatchSpec() {
        // BIP-340 test vector 0
        val priv = Secp256k1Schnorr.fromHex("0000000000000000000000000000000000000000000000000000000000000003")!!
        val expectedPub = Secp256k1Schnorr.fromHex("F9308A019258C31049344F85F89D5229B531C845836F99B08601F113BCE036F9")!!
        val aux = Secp256k1Schnorr.fromHex("0000000000000000000000000000000000000000000000000000000000000000")!!
        val msg = Secp256k1Schnorr.fromHex("0000000000000000000000000000000000000000000000000000000000000000")!!
        val expectedSig = Secp256k1Schnorr.fromHex(
            "E907831F80848D1069A5371B402410364BDF1C5F8307B0084C55F1CE2DCA8215" +
                "25F66A4A85EA8B71E482A74F382D2CE5EBEEE8FDB2172F477DF4900D310536C0"
        )!!

        assertArrayEquals(expectedPub, Secp256k1Schnorr.pubKeyFromPrivate(priv))
        val signed = Secp256k1Schnorr.signBip340(priv, msg, aux)
        assertArrayEquals(expectedSig, signed)
        assertTrue(Secp256k1Schnorr.verifyBip340(expectedPub, msg, signed))

        // Tampering message or signature must fail verification
        val badMsg = msg.copyOf().also { it[0] = 0x01 }
        assertFalse(Secp256k1Schnorr.verifyBip340(expectedPub, badMsg, signed))
        val badSig = signed.copyOf().also { it[63] = (it[63].toInt() xor 0xFF).toByte() }
        assertFalse(Secp256k1Schnorr.verifyBip340(expectedPub, msg, badSig))
    }

    @Test
    fun canonicalNostrEventPreservesSlashesAndVerifiesEndToEnd() {
        val kp = Secp256k1Schnorr.generateKeyPair(SecureRandom())
        val content = "pupenv1:abc/def+ghi=="
        val tags = listOf(listOf("t", "deadbeef01234567"), listOf("expiration", "1800000000"))
        val (idHex, json) = Secp256k1Schnorr.buildSignedNostrEventJson(
            kind = 1,
            tags = tags,
            content = content,
            createdAtSec = 1_750_000_000L,
            keyPair = kp
        )
        assertFalse("Slash must not be escaped in canonical Nostr content", json.contains("\\/"))
        val ev = JSONObject(json)
        assertEquals(idHex, ev.getString("id"))

        val recomputed = Secp256k1Schnorr.computeEventIdBytes(
            pubHex = ev.getString("pubkey"),
            createdAtSec = ev.getLong("created_at"),
            kind = ev.getInt("kind"),
            tags = tags,
            content = ev.getString("content")
        )
        assertArrayEquals(Secp256k1Schnorr.fromHex(idHex), recomputed)
        assertTrue(
            Secp256k1Schnorr.verifyBip340(
                Secp256k1Schnorr.fromHex(ev.getString("pubkey"))!!,
                recomputed,
                Secp256k1Schnorr.fromHex(ev.getString("sig"))!!
            )
        )
    }

    @Test
    fun wssRelayValidationAndPublicAddressGuardRejectUnsafeInputs() {
        // Must enforce wss:// in production mode
        assertNull(WssWebSocketClient.validateRelayUrl("ws://relay.damus.io"))
        assertNull(WssWebSocketClient.validateRelayUrl("https://relay.damus.io"))
        assertNull(WssWebSocketClient.validateRelayUrl("wss://user:pass@relay.damus.io"))
        assertNull(WssWebSocketClient.validateRelayUrl("wss://"))

        val ok = WssWebSocketClient.validateRelayUrl("  WSS://Relay.Damus.io:443/ ")
        assertNotNull(ok)
        assertEquals("wss://relay.damus.io", ok!!.normalizedUrl)

        val customPort = WssWebSocketClient.validateRelayUrl("wss://nos.lol:8443/nostr")
        assertNotNull(customPort)
        assertEquals(8443, customPort!!.port)
        assertEquals("wss://nos.lol:8443/nostr", customPort.normalizedUrl)

        // Private, loopback, and carrier CGNAT 100.64.0.0/10 ranges must be blocked
        assertFalse(WssWebSocketClient.isPublicRelayAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(WssWebSocketClient.isPublicRelayAddress(InetAddress.getByName("10.0.0.1")))
        assertFalse(WssWebSocketClient.isPublicRelayAddress(InetAddress.getByName("172.16.0.5")))
        assertFalse(WssWebSocketClient.isPublicRelayAddress(InetAddress.getByName("192.168.1.1")))
        assertFalse(WssWebSocketClient.isPublicRelayAddress(InetAddress.getByName("100.64.0.1")))
        assertFalse(WssWebSocketClient.isPublicRelayAddress(InetAddress.getByName("100.127.255.254")))
        assertFalse(WssWebSocketClient.isPublicRelayAddress(InetAddress.getByName("169.254.169.254")))

        assertTrue(WssWebSocketClient.isPublicRelayAddress(InetAddress.getByName("1.1.1.1")))
        assertTrue(WssWebSocketClient.isPublicRelayAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun blindedDailyTagsAreDeterministicAndUnlinkableAcrossPeers() {
        val secret = ByteArray(32) { (it + 1).toByte() }
        val otherSecret = ByteArray(32) { (it + 2).toByte() }
        val day = 20_500L

        val tagA1 = CommunityRelayClient.deriveBlindedTag(secret, "mesh", "peer-bob", day)
        val tagA2 = CommunityRelayClient.deriveBlindedTag(secret, "mesh", "peer-bob", day)
        val nextDay = CommunityRelayClient.deriveBlindedTag(secret, "mesh", "peer-bob", day + 1)
        val otherScope = CommunityRelayClient.deriveBlindedTag(secret, "mbox", "peer-bob", day)
        val otherKey = CommunityRelayClient.deriveBlindedTag(otherSecret, "mesh", "peer-bob", day)

        assertEquals(32, tagA1.length)
        assertEquals(tagA1, tagA2)
        assertNotEquals(tagA1, nextDay)
        assertNotEquals(tagA1, otherScope)
        assertNotEquals(tagA1, otherKey)

        val recent = CommunityRelayClient.recentDayTags(secret, "mesh", "peer-bob", nowMs = (day * 86_400_000L) + 1234L)
        assertEquals(2, recent.size)
        assertEquals(nextDay.let { CommunityRelayClient.deriveBlindedTag(secret, "mesh", "peer-bob", day - 1) }, recent[0])
        assertEquals(tagA1, recent[1])
    }

    @Test
    fun communityRelayClientEndToEndThroughLoopbackWebSocketWithNip42Auth() {
        val alice = PeerIdentity.createEphemeral()
        val bob = PeerIdentity.createEphemeral()
        val shared = alice.deriveSharedSecret(bob.publicKeyB64)
        val aliceSf = CircuitRelayAndStoreForward(alice)
        val bobSf = CircuitRelayAndStoreForward(bob)

        val secretPayload = "OP|task-42|done=true".toByteArray(StandardCharsets.UTF_8)
        val env = aliceSf.sealForPeer(bob.peerId, "rel-cg-nat", secretPayload, shared, nowMs = 1_750_000_000_000L)
        val wireBytes = ("ENV|" + CircuitRelayAndStoreForward.encodeEnvelopeLine(env)).toByteArray(StandardCharsets.UTF_8)
        val bobTag = CommunityRelayClient.deriveBlindedTag(shared, "mesh", bob.peerId)

        val storedEvents = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
        val authVerifiedCount = java.util.concurrent.atomic.AtomicInteger(0)
        val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        val serverExec = Executors.newCachedThreadPool()
        val running = AtomicBoolean(true)

        serverExec.submit {
            while (running.get()) {
                val sock = try { server.accept() } catch (_: Exception) { break }
                serverExec.submit {
                    sock.use { client ->
                        runMockNostrRelayConnection(
                            client.getInputStream(),
                            client.getOutputStream(),
                            storedEvents,
                            authVerifiedCount
                        )
                    }
                }
            }
        }

        val relayClient = CommunityRelayClient(allowLoopback = true)
        try {
            val url = "ws://127.0.0.1:${server.localPort}"
            val (_, err) = relayClient.updateRelays(listOf(url))
            assertEquals("", err)

            val pubRes = relayClient.publishEncryptedPayload(bobTag, wireBytes, CommunityRelayClient.PAYLOAD_PREFIX_ENV)
            assertEquals(1, pubRes.ackedRelays)
            assertEquals(1, storedEvents.size)
            assertTrue("Expected NIP-42 AUTH event verified", authVerifiedCount.get() >= 1)

            // Verify blinded relay storage: relay does not see plaintext deviceId or task title
            val storedText = storedEvents[0].toString()
            assertFalse(storedText.contains("rel-cg-nat"))
            assertFalse(storedText.contains("task-42"))
            assertTrue(storedText.contains(bobTag))

            val tags = CommunityRelayClient.recentDayTags(shared, "mesh", bob.peerId)
            val fetchRes = relayClient.fetchByBlindedTags(
                blindedTagsHex = tags,
                sinceSec = 0L,
                expectedPrefix = CommunityRelayClient.PAYLOAD_PREFIX_ENV
            )
            assertEquals(1, fetchRes.items.size)
            val receivedStr = String(fetchRes.items[0].payloadBytes, StandardCharsets.UTF_8)
            val parsedEnv = CircuitRelayAndStoreForward.decodeEnvelopeLine(receivedStr.removePrefix("ENV|"))!!
            val opened = bobSf.openEnvelope(parsedEnv, bob.deriveSharedSecret(alice.publicKeyB64), nowMs = 1_750_000_005_000L)
            assertArrayEquals(secretPayload, opened)

            // Polling again deduplicates already-seen event IDs
            val duplicatePoll = relayClient.fetchByBlindedTags(
                blindedTagsHex = tags,
                sinceSec = 0L,
                expectedPrefix = CommunityRelayClient.PAYLOAD_PREFIX_ENV
            )
            assertEquals(0, duplicatePoll.items.size)

            val probes = relayClient.probeRelays()
            assertEquals(1, probes.size)
            assertTrue(probes[0].ok)
        } finally {
            running.set(false)
            runCatching { server.close() }
            relayClient.shutdown()
            serverExec.shutdownNow()
        }
    }

    @Test
    fun multiPortSymmetricPunchSucceedsOverLoopback() {
        val receiver = QuicAndNatEngine { _, _, _ -> }
        val sender = QuicAndNatEngine { _, _, _ -> }
        assertTrue(receiver.start(0))
        assertTrue(sender.start(0))
        try {
            val hit = sender.attemptMultiPortPunch(
                InetAddress.getLoopbackAddress(),
                receiver.localPort,
                burstSocketCount = 4,
                windowSpread = 1
            )
            assertNotNull("Expected punch hit against listening loopback receiver", hit)
            assertEquals(receiver.localPort, hit!!.port)
        } finally {
            sender.shutdown()
            receiver.shutdown()
        }
    }

    private fun runMockNostrRelayConnection(
        rawIn: InputStream,
        rawOut: OutputStream,
        stored: MutableList<JSONObject>,
        authVerifiedCount: java.util.concurrent.atomic.AtomicInteger
    ) {
        val input = BufferedInputStream(rawIn)
        var wsKey = ""
        while (true) {
            val line = readAsciiLine(input) ?: return
            if (line.isEmpty()) break
            if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) {
                wsKey = line.substringAfter(':').trim()
            }
        }
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1")
                .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.US_ASCII))
        )
        val upgradeResp = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
        rawOut.write(upgradeResp.toByteArray(StandardCharsets.US_ASCII))
        rawOut.flush()

        var authed = false
        while (true) {
            val text = readClientWsTextFrame(input) ?: break
            val arr = runCatching { JSONArray(text) }.getOrNull() ?: continue
            when (arr.optString(0)) {
                "EVENT" -> {
                    val ev = arr.optJSONObject(1) ?: continue
                    val id = ev.optString("id")
                    if (!authed) {
                        sendServerWsTextFrame(rawOut, "[\"OK\",\"$id\",false,\"auth-required: sign NIP-42\"]")
                        sendServerWsTextFrame(rawOut, "[\"AUTH\",\"challenge-99\"]")
                    } else {
                        stored.add(ev)
                        sendServerWsTextFrame(rawOut, "[\"OK\",\"$id\",true,\"\"]")
                    }
                }
                "AUTH" -> {
                    val authEv = arr.optJSONObject(1) ?: continue
                    if (authEv.optInt("kind") == 22242) {
                        authed = true
                        authVerifiedCount.incrementAndGet()
                    }
                }
                "REQ" -> {
                    val subId = arr.optString(1)
                    val filter = arr.optJSONObject(2) ?: JSONObject()
                    val wantTags = filter.optJSONArray("#t")
                    val wanted = HashSet<String>()
                    if (wantTags != null) {
                        for (i in 0 until wantTags.length()) wanted.add(wantTags.optString(i))
                    }
                    synchronized(stored) {
                        for (ev in stored) {
                            val tags = ev.optJSONArray("tags") ?: continue
                            val match = (0 until tags.length()).any { idx ->
                                val row = tags.optJSONArray(idx)
                                row != null && row.optString(0) == "t" && row.optString(1) in wanted
                            }
                            if (match) {
                                sendServerWsTextFrame(rawOut, "[\"EVENT\",\"$subId\",$ev]")
                            }
                        }
                    }
                    sendServerWsTextFrame(rawOut, "[\"EOSE\",\"$subId\"]")
                }
                "CLOSE" -> break
            }
        }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else String(buf.toByteArray(), StandardCharsets.US_ASCII)
            if (b == '\n'.code) {
                val arr = buf.toByteArray()
                val end = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                return String(arr, 0, end, StandardCharsets.US_ASCII)
            }
            buf.write(b)
            prev = b
        }
    }

    private fun readClientWsTextFrame(input: InputStream): String? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) return null
        val opcode = b0 and 0x0F
        if (opcode == 0x8) return null
        var len = (b1 and 0x7F)
        if (len == 126) {
            val hi = input.read()
            val lo = input.read()
            len = (hi shl 8) or lo
        }
        val mask = ByteArray(4)
        for (i in 0 until 4) mask[i] = input.read().toByte()
        val payload = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(payload, off, len - off)
            if (n <= 0) return null
            off += n
        }
        for (i in payload.indices) {
            payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        }
        return String(payload, StandardCharsets.UTF_8)
    }

    private fun sendServerWsTextFrame(out: OutputStream, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        out.write(0x81)
        when {
            bytes.size <= 125 -> out.write(bytes.size)
            else -> {
                out.write(126)
                out.write((bytes.size ushr 8) and 0xFF)
                out.write(bytes.size and 0xFF)
            }
        }
        out.write(bytes)
        out.flush()
    }
}
