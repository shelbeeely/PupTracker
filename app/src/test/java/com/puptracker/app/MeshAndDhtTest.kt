package com.puptracker.app

import com.puptracker.app.crdt.PeerIdentity
import com.puptracker.app.mesh.CircuitRelayAndStoreForward
import com.puptracker.app.mesh.KademliaDht
import com.puptracker.app.mesh.QrKeyExchange
import com.puptracker.app.mesh.QuicAndNatEngine
import com.puptracker.app.mesh.SignedPeerRecord
import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.StandardCharsets

class MeshAndDhtTest {

    @Test
    fun kademliaDhtRoutesClosestAndRejectsForgedOrExpiredRecords() {
        val local = PeerIdentity.createEphemeral()
        val p1 = PeerIdentity.createEphemeral()
        val p2 = PeerIdentity.createEphemeral()
        val dht = KademliaDht(local.peerId)
        val now = 1_700_000_000_000L

        val rec1 = SignedPeerRecord.createSigned(p1, "d1", "Pup1", "participant", listOf("/ip4/192.168.1.10/udp/47392/quic"), setOf("crdt-v1"), 1L, now)
        val rec2 = SignedPeerRecord.createSigned(p2, "d2", "Owner2", "organizer", listOf("/ip4/192.168.1.11/udp/47392/quic"), setOf("crdt-v1"), 1L, now)
        assertTrue(dht.upsertPeerRecord(rec1, now))
        assertTrue(dht.upsertPeerRecord(rec2, now))
        assertEquals(2, dht.routingTableCount())

        // Tampered record signature rejected
        assertFalse(dht.upsertPeerRecord(rec1.copy(displayName = "Imposter", seq = 2L), now))
        // Expired record rejected
        assertFalse(dht.upsertPeerRecord(SignedPeerRecord.createSigned(p1, "d1", "Old", "solo", emptyList(), emptySet(), 5L, now - 10_000L, ttlMs = 100L), now))

        dht.announceProvider("rel:d1", p1.peerId)
        val providers = dht.findProviders("rel:d1", now)
        assertEquals(1, providers.size)
        assertEquals(p1.peerId, providers[0].peerId)
        assertEquals(2, dht.findClosestPeers(p1.peerId, 5, now).size)
    }

    @Test
    fun storeForwardEnvelopeEncryptsAuthenticatesAndPreventsTampering() {
        val sender = PeerIdentity.createEphemeral()
        val relay = PeerIdentity.createEphemeral()
        val receiver = PeerIdentity.createEphemeral()

        val sfSender = CircuitRelayAndStoreForward(sender)
        val sfRelay = CircuitRelayAndStoreForward(relay).apply { storeForwardEnabled = true }
        val sfReceiver = CircuitRelayAndStoreForward(receiver)

        val sharedKey = sender.deriveSharedSecret(receiver.publicKeyB64)
        val msg = "OP|hello-world".toByteArray(StandardCharsets.UTF_8)
        val env = sfSender.sealForPeer(receiver.peerId, "rel-99", msg, sharedKey, nowMs = 1000L)

        // Helper relay buffers envelope without knowing sharedKey
        assertTrue(sfRelay.enqueue(env, nowMs = 1500L))
        // Duplicate envelope rejected
        assertFalse(sfRelay.enqueue(env, nowMs = 1500L))
        // Tampered envelope rejected
        assertFalse(sfRelay.enqueue(env.copy(envelopeId = "env-tampered", recipientPeerId = sender.peerId), nowMs = 1500L))

        val opened = sfReceiver.openEnvelope(env, receiver.deriveSharedSecret(sender.publicKeyB64), nowMs = 2000L)
        assertArrayEquals(msg, opened)
        // Wrong recipient cannot open
        assertNull(sfRelay.openEnvelope(env, sharedKey, nowMs = 2000L))
    }

    @Test
    fun signedQrKeyExchangeVerifiesAndBlocksTamperingAndReplay() {
        val alice = PeerIdentity.createEphemeral()
        val now = 1_700_000_000_000L
        val uri = QrKeyExchange.createSignedUri(
            identity = alice,
            deviceId = "d-alice1",
            name = "Milo",
            role = "participant",
            addrs = listOf("/ip4/192.168.1.44/udp/47392/quic"),
            ttlMs = 60_000L,
            nowMs = now
        )
        assertTrue(uri.startsWith("pupqr1://pair?"))

        val ok = QrKeyExchange.parseAndVerifyUri(uri, nowMs = now + 1000L, enforceReplayProtection = true)
        assertTrue(ok is QrKeyExchange.ParseResult.Valid)
        val inv = (ok as QrKeyExchange.ParseResult.Valid).invite
        assertEquals(alice.peerId, inv.peerId)
        assertEquals("Milo", inv.name)

        // Replay blocked
        val replay = QrKeyExchange.parseAndVerifyUri(uri, nowMs = now + 2000L, enforceReplayProtection = true)
        assertTrue(replay is QrKeyExchange.ParseResult.Invalid)

        // Tampered URI blocked
        val tampered = uri.replace("name=Milo", "name=Evil")
        val badSig = QrKeyExchange.parseAndVerifyUri(tampered, nowMs = now + 2000L, enforceReplayProtection = false)
        assertTrue(badSig is QrKeyExchange.ParseResult.Invalid)

        // Expired blocked
        val expired = QrKeyExchange.parseAndVerifyUri(uri, nowMs = now + 120_000L, enforceReplayProtection = false)
        assertTrue(expired is QrKeyExchange.ParseResult.Invalid)
    }

    @Test
    fun quicFrameEncodeDecodeRoundTrip() {
        val payload = "crdt-sync-frame".toByteArray(StandardCharsets.UTF_8)
        val encoded = QuicAndNatEngine.encodeFrame(7, 42, QuicAndNatEngine.TYPE_DATA, payload)
        val decoded = QuicAndNatEngine.decodeFrame(encoded)
        assertNotNull(decoded)
        assertEquals(7, decoded!!.streamId)
        assertEquals(42, decoded.seq)
        assertEquals(QuicAndNatEngine.TYPE_DATA, decoded.type)
        assertArrayEquals(payload, decoded.payload)

        // Truncated packet fails
        assertNull(QuicAndNatEngine.decodeFrame(encoded.copyOf(encoded.size - 2)))
    }
}
