package com.puptracker.app.mesh

import com.puptracker.app.crdt.DeliveryAck
import com.puptracker.app.crdt.LedgerStats
import com.puptracker.app.crdt.PeerIdentity
import java.nio.charset.StandardCharsets

enum class TransportType(val label: String, val basePriority: Int) {
    WIFI_AWARE("Wi-Fi Aware", 100),
    WIFI_DIRECT("Wi-Fi Direct", 90),
    MDNS_LAN("mDNS LAN", 85),
    QUIC_UDP("QUIC / NAT UDP", 75),
    BLE("Bluetooth LE", 60),
    CIRCUIT_RELAY("Circuit Relay", 45),
    COMMUNITY_RELAY("Community Relay Pool", 30),
    STORE_AND_FORWARD("Store & Forward", 25)
}

enum class NatStatus(val label: String) {
    UNKNOWN("Unprobed"),
    OPEN_OR_CONE("Direct UDP reachable"),
    SYMMETRIC_OR_RESTRICTED("NAT restricted (relay/punch)"),
    OFFLINE("Offline")
}

data class PeerAddress(
    val multiaddr: String,
    val transport: TransportType,
    val host: String = "",
    val port: Int = 0,
    val lastSeenMs: Long = 0L,
    val rttMs: Int = -1
)

/**
 * Cryptographically signed Kademlia DHT peer advertisement.
 */
data class SignedPeerRecord(
    val peerId: String,
    val pubKeyB64: String,
    val deviceId: String,
    val displayName: String,
    val role: String,
    val addrs: List<String>,
    val capabilities: Set<String>,
    val seq: Long,
    val issuedAtMs: Long,
    val ttlMs: Long = 24L * 3600_000L,
    val signatureB64: String = ""
) {
    fun signableBytes(): ByteArray {
        val canonical = buildString {
            append(peerId).append('\n')
            append(pubKeyB64).append('\n')
            append(deviceId).append('\n')
            append(displayName).append('\n')
            append(role).append('\n')
            append(addrs.sorted().joinToString(",")).append('\n')
            append(capabilities.sorted().joinToString(",")).append('\n')
            append(seq).append('\n')
            append(issuedAtMs).append('\n')
            append(ttlMs)
        }
        return canonical.toByteArray(StandardCharsets.UTF_8)
    }

    fun isValid(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (nowMs > issuedAtMs + ttlMs) return false
        val derived = PeerIdentity.derivePeerIdFromB64(pubKeyB64) ?: return false
        if (derived != peerId) return false
        return PeerIdentity.verify(pubKeyB64, signableBytes(), signatureB64)
    }

    companion object {
        fun createSigned(
            identity: PeerIdentity,
            deviceId: String,
            displayName: String,
            role: String,
            addrs: List<String>,
            capabilities: Set<String>,
            seq: Long,
            nowMs: Long = System.currentTimeMillis(),
            ttlMs: Long = 24L * 3600_000L
        ): SignedPeerRecord {
            val unsigned = SignedPeerRecord(
                peerId = identity.peerId,
                pubKeyB64 = identity.publicKeyB64,
                deviceId = deviceId,
                displayName = displayName,
                role = role,
                addrs = addrs.distinct(),
                capabilities = capabilities,
                seq = seq,
                issuedAtMs = nowMs,
                ttlMs = ttlMs
            )
            return unsigned.copy(signatureB64 = identity.sign(unsigned.signableBytes()))
        }
    }
}

data class DiscoveredPeer(
    val peerId: String,
    val deviceId: String,
    val displayName: String,
    val role: String,
    val pubKeyB64: String,
    val preferredTransport: TransportType,
    val addresses: List<PeerAddress>,
    val lastSeenMs: Long,
    val lastRttMs: Int = -1,
    val paired: Boolean = false
)

data class TransportStatus(
    val type: TransportType,
    val label: String,
    val supported: Boolean,
    val available: Boolean,
    val active: Boolean,
    val permissionMissing: String? = null,
    val peerCount: Int = 0,
    val detail: String = ""
)

/**
 * Zero-knowledge encrypted envelope queued for opportunistic Store-and-Forward peers or Circuit Relays.
 */
data class ForwardEnvelope(
    val envelopeId: String,
    val recipientPeerId: String,
    val senderPeerId: String,
    val senderPubKeyB64: String,
    val relId: String,
    val createdAtMs: Long,
    val ttlExpiresAtMs: Long,
    val hopsRemaining: Int,
    val encryptedPayloadB64: String,
    val signatureB64: String = ""
) {
    fun signableBytes(): ByteArray {
        val canonical = buildString {
            append(envelopeId).append('\n')
            append(recipientPeerId).append('\n')
            append(senderPeerId).append('\n')
            append(relId).append('\n')
            append(createdAtMs).append('\n')
            append(ttlExpiresAtMs).append('\n')
            append(hopsRemaining).append('\n')
            append(encryptedPayloadB64)
        }
        return canonical.toByteArray(StandardCharsets.UTF_8)
    }

    fun isAuthentic(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (nowMs > ttlExpiresAtMs || hopsRemaining < 0) return false
        val derived = PeerIdentity.derivePeerIdFromB64(senderPubKeyB64) ?: return false
        if (derived != senderPeerId) return false
        return PeerIdentity.verify(senderPubKeyB64, signableBytes(), signatureB64)
    }
}

data class MeshDiagnosticsSnapshot(
    val localPeerId: String = "",
    val localDeviceId: String = "",
    val activeTransport: TransportType = TransportType.MDNS_LAN,
    val natStatus: NatStatus = NatStatus.UNKNOWN,
    val externalEndpoint: String = "",
    val dhtRoutingCount: Int = 0,
    val dhtRecordsCount: Int = 0,
    val relayHelperEnabled: Boolean = false,
    val storeForwardEnabled: Boolean = false,
    val storeForwardQueuedCount: Int = 0,
    val storeForwardForwardedCount: Int = 0,
    val autoCommunityFallbackEnabled: Boolean = true,
    val communityRelays: List<String> = emptyList(),
    val communityReachableCount: Int = 0,
    val communityLatencyMs: Long = 0L,
    val communityLastPollMs: Long = 0L,
    val communityLastError: String = "",
    val ipv6AddressesCount: Int = 0,
    val transportStatuses: List<TransportStatus> = emptyList(),
    val discoveredPeers: List<DiscoveredPeer> = emptyList(),
    val recentAcks: List<DeliveryAck> = emptyList(),
    val ledgerStats: LedgerStats = LedgerStats(),
    val lastSyncMs: Long = 0L,
    val lastError: String = ""
)
