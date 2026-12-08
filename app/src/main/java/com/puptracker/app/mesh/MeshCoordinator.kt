package com.puptracker.app.mesh

import android.content.Context
import com.puptracker.app.core.PupContext
import com.puptracker.app.core.PupState
import com.puptracker.app.crdt.ContentAddressedMedia
import com.puptracker.app.crdt.OpKind
import com.puptracker.app.crdt.OpLogEngine
import com.puptracker.app.crdt.PeerIdentity
import com.puptracker.app.crdt.SignedOp
import com.puptracker.app.data.SyncHub
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Coordinates the decentralized local-first mesh:
 * - Cryptographic [PeerIdentity] + append-only [OpLogEngine] + encrypted [ContentAddressedMedia]
 * - [KademliaDht] routing & provider discovery
 * - [QuicAndNatEngine] UDP framing + DCUtR hole punching + reflexive NAT probes
 * - [CircuitRelayAndStoreForward] optional helper buffering
 * - Interchangeable native [MeshTransportAdapter]s (Wi-Fi Aware, Wi-Fi Direct, mDNS LAN, BLE)
 * - Automatic transport ranking & failover + CRDT safety invariants
 */
class MeshCoordinator private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("pup_mesh_prefs", Context.MODE_PRIVATE)
    private val exec = Executors.newSingleThreadExecutor()

    val identity: PeerIdentity = PeerIdentity.getOrCreate(app)
    val opLog = OpLogEngine(
        identity = identity,
        logFile = File(app.filesDir, "mesh/ops-log.jsonl"),
        ackFile = File(app.filesDir, "mesh/delivery-acks.txt")
    )
    val casMedia = ContentAddressedMedia(File(app.filesDir, "mesh/cas-media"))
    val dht = KademliaDht(identity.peerId)
    val storeForward = CircuitRelayAndStoreForward(identity, File(app.filesDir, "mesh/store-forward")).apply {
        relayHelperEnabled = prefs.getBoolean("relay_helper", false)
        storeForwardEnabled = prefs.getBoolean("store_forward", true)
    }

    private val discovered = ConcurrentHashMap<String, DiscoveredPeer>()
    private val peerPubKeysByDevice = ConcurrentHashMap<String, Pair<String, String>>() // deviceId -> (peerId, pubKeyB64)
    @Volatile
    private var localRecordSeq = prefs.getLong("peer_record_seq", 1L)
    @Volatile
    private var activeTransport: TransportType = TransportType.MDNS_LAN
    @Volatile
    private var lastSyncMs: Long = 0L
    @Volatile
    private var lastError: String = ""

    val quic = QuicAndNatEngine { sender, streamId, payload ->
        handleIncomingQuicFrame(sender, streamId, payload)
    }

    private val mdnsTransport = MdnsLanTransport(app) { name, host, port, transport ->
        val peerId = "mdns-$name"
        registerDiscovered(
            DiscoveredPeer(
                peerId = peerId,
                deviceId = name,
                displayName = name,
                role = "peer",
                pubKeyB64 = "",
                preferredTransport = transport,
                addresses = listOf(PeerAddress("/ip4/$host/udp/$port/quic", transport, host, port, System.currentTimeMillis())),
                lastSeenMs = System.currentTimeMillis(),
                paired = false
            )
        )
        refreshSnapshot()
    }
    private val bleTransport = BleTransportAdapter(app) { tag, rssi ->
        val peerId = "ble-$tag"
        registerDiscovered(
            DiscoveredPeer(
                peerId = peerId,
                deviceId = tag,
                displayName = "Nearby ($tag)",
                role = "peer",
                pubKeyB64 = "",
                preferredTransport = TransportType.BLE,
                addresses = listOf(PeerAddress("/ble/$tag", TransportType.BLE, lastSeenMs = System.currentTimeMillis(), rttMs = -rssi)),
                lastSeenMs = System.currentTimeMillis(),
                lastRttMs = -rssi,
                paired = false
            )
        )
        refreshSnapshot()
    }
    private val wifiDirectTransport = WifiDirectTransportAdapter(app) { _, _ -> refreshSnapshot() }
    private val wifiAwareTransport = WifiAwareTransportAdapter(app)
    private val adapters: List<MeshTransportAdapter> = listOf(
        wifiAwareTransport,
        wifiDirectTransport,
        mdnsTransport,
        bleTransport
    )

    private val _diagnostics = MutableStateFlow(buildSnapshot())
    val diagnostics: StateFlow<MeshDiagnosticsSnapshot> = _diagnostics.asStateFlow()

    init {
        loadSavedPeerKeys()
    }

    fun startMesh(deviceId: String, displayName: String, role: String) {
        exec.execute {
            quic.start(47392)
            val port = quic.localPort.takeIf { it > 0 } ?: 47392
            adapters.forEach { adapter ->
                runCatching { adapter.start(identity.peerId, port) }
            }
            publishSelfRecord(deviceId, displayName, role)
            selectBestTransport()
            refreshSnapshot()
        }
    }

    fun stopTransports() {
        exec.execute {
            adapters.forEach { runCatching { it.stop() } }
            quic.stop()
            refreshSnapshot()
        }
    }

    fun publishSelfRecord(deviceId: String, displayName: String, role: String) {
        localRecordSeq++
        prefs.edit().putLong("peer_record_seq", localRecordSeq).apply()
        val myAddrs = buildLocalMultiaddrs()
        val caps = buildSet {
            add("quic-udp")
            add("crdt-v1")
            add("cas-media")
            if (storeForward.storeForwardEnabled) add("store-forward")
            if (storeForward.relayHelperEnabled) add("circuit-relay")
        }
        val rec = SignedPeerRecord.createSigned(
            identity = identity,
            deviceId = deviceId,
            displayName = displayName,
            role = role,
            addrs = myAddrs,
            capabilities = caps,
            seq = localRecordSeq
        )
        dht.upsertPeerRecord(rec)
    }

    fun setRelayHelperEnabled(enabled: Boolean) {
        storeForward.relayHelperEnabled = enabled
        prefs.edit().putBoolean("relay_helper", enabled).apply()
        refreshSnapshot()
    }

    fun setStoreForwardEnabled(enabled: Boolean) {
        storeForward.storeForwardEnabled = enabled
        prefs.edit().putBoolean("store_forward", enabled).apply()
        refreshSnapshot()
    }

    /**
     * Generates a fresh cryptographically signed QR URI encoding our PeerId, ECDSA key, and multiaddrs.
     */
    fun createSignedQrInvite(state: PupState): String {
        val addrs = buildLocalMultiaddrs()
        return QrKeyExchange.createSignedUri(
            identity = identity,
            deviceId = state.deviceId,
            name = state.profile.name,
            role = state.profile.role,
            addrs = addrs
        )
    }

    data class QrAcceptOutcome(
        val ok: Boolean,
        val error: String = "",
        val sasCode: String = "",
        val peerId: String = "",
        val deviceId: String = "",
        val name: String = "",
        val role: String = "",
        val multiaddrs: List<String> = emptyList()
    )

    fun acceptSignedQrInvite(rawUri: String): QrAcceptOutcome {
        return when (val res = QrKeyExchange.parseAndVerifyUri(rawUri)) {
            is QrKeyExchange.ParseResult.Invalid -> QrAcceptOutcome(ok = false, error = res.reason)
            is QrKeyExchange.ParseResult.Valid -> {
                val inv = res.invite
                if (inv.peerId == identity.peerId) {
                    return QrAcceptOutcome(ok = false, error = "That is your own QR code")
                }
                val shared = identity.deriveSharedSecret(inv.pubKeyB64)
                val sas = identity.deriveSasCode(inv.peerId, shared)
                shared.fill(0)
                savePeerKey(inv.deviceId, inv.peerId, inv.pubKeyB64)
                val rec = SignedPeerRecord(
                    peerId = inv.peerId,
                    pubKeyB64 = inv.pubKeyB64,
                    deviceId = inv.deviceId,
                    displayName = inv.name,
                    role = inv.role,
                    addrs = inv.addrs,
                    capabilities = setOf("quic-udp", "crdt-v1"),
                    seq = 1L,
                    issuedAtMs = System.currentTimeMillis(),
                    ttlMs = 7L * 86_400_000L,
                    signatureB64 = ""
                )
                val addresses = inv.addrs.map { ma -> parseMultiaddrToPeerAddress(ma) }
                registerDiscovered(
                    DiscoveredPeer(
                        peerId = rec.peerId,
                        deviceId = inv.deviceId,
                        displayName = inv.name,
                        role = inv.role,
                        pubKeyB64 = inv.pubKeyB64,
                        preferredTransport = addresses.firstOrNull()?.transport ?: TransportType.QUIC_UDP,
                        addresses = addresses,
                        lastSeenMs = System.currentTimeMillis(),
                        paired = true
                    )
                )
                dht.announceProvider("rel:${inv.deviceId}", inv.peerId)
                refreshSnapshot()
                QrAcceptOutcome(
                    ok = true,
                    sasCode = sas,
                    peerId = inv.peerId,
                    deviceId = inv.deviceId,
                    name = inv.name,
                    role = inv.role,
                    multiaddrs = inv.addrs
                )
            }
        }
    }

    /**
     * Records a local CRDT operation on the signed log and enqueues/attempts delivery to paired peers.
     */
    fun recordStateMutation(
        relId: String,
        authorDeviceId: String,
        kind: OpKind,
        entityId: String,
        payloadCompact: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        exec.execute {
            val res = opLog.recordLocalOp(
                relId = relId,
                authorDeviceId = authorDeviceId,
                kind = kind,
                entityId = entityId,
                payloadCompact = payloadCompact,
                nowMs = nowMs
            )
            if (res is OpLogEngine.AppendResult.Accepted) {
                dispatchOpToPeer(res.op)
            }
            refreshSnapshot()
        }
    }

    fun probeNatAndPunch(peerCandidates: List<String> = emptyList()) {
        exec.execute {
            val addrs = buildList {
                peerCandidates.mapNotNullTo(this) { QuicAndNatEngine.parseHostPort(it) }
                discovered.values.flatMap { it.addresses }
                    .filter { it.host.isNotEmpty() && it.port > 0 }
                    .mapTo(this) { InetSocketAddress(it.host, it.port) }
            }
            if (addrs.isNotEmpty()) {
                quic.probeNatEndpoint(addrs)
                quic.attemptHolePunch(addrs, rounds = 2, delayMs = 80L)
            }
            selectBestTransport()
            refreshSnapshot()
        }
    }

    fun syncMeshNow(deviceId: String, displayName: String, role: String) {
        exec.execute {
            publishSelfRecord(deviceId, displayName, role)
            val ops = opLog.opsSince(afterOpId = null, limit = 100)
            for (op in ops) {
                dispatchOpToPeer(op)
            }
            // Also flush any Store-and-Forward envelopes if a target peer is reachable over QUIC
            val queued = storeForward.allQueued()
            for (env in queued) {
                val peer = discovered[env.recipientPeerId] ?: continue
                val udpAddr = peer.addresses.firstOrNull { it.host.isNotEmpty() && it.port > 0 }
                    ?.let { InetSocketAddress(it.host, it.port) } ?: continue
                val raw = ("ENV|" + CircuitRelayAndStoreForward.encodeEnvelopeLine(env)).toByteArray(StandardCharsets.UTF_8)
                if (raw.size <= QuicAndNatEngine.MAX_DGRAM_PAYLOAD && quic.sendReliable(udpAddr, 2, raw)) {
                    storeForward.markForwarded(env.envelopeId)
                }
            }
            lastSyncMs = System.currentTimeMillis()
            selectBestTransport()
            refreshSnapshot()
        }
    }

    private fun dispatchOpToPeer(op: SignedOp) {
        val targetInfo = peerPubKeysByDevice[op.relId] ?: return
        val targetPeerId = targetInfo.first
        val targetPubB64 = targetInfo.second
        val peer = discovered[targetPeerId]
        val lineBytes = ("OP|" + OpLogEngine.encodeOpLine(op)).toByteArray(StandardCharsets.UTF_8)

        var deliveredVia: TransportType? = null
        if (peer != null) {
            val addr = peer.addresses.firstOrNull { it.host.isNotEmpty() && it.port > 0 }
            if (addr != null && lineBytes.size <= QuicAndNatEngine.MAX_DGRAM_PAYLOAD) {
                val targetSock = InetSocketAddress(addr.host, addr.port)
                if (quic.sendReliable(targetSock, 1, lineBytes)) {
                    deliveredVia = TransportType.QUIC_UDP
                }
            }
        }
        if (deliveredVia != null) {
            opLog.recordDeliveryAck(op.opId, targetPeerId, deliveredVia.label)
            lastSyncMs = System.currentTimeMillis()
        } else if (storeForward.storeForwardEnabled && targetPubB64.isNotBlank()) {
            runCatching {
                val shared = identity.deriveSharedSecret(targetPubB64)
                val env = storeForward.sealForPeer(targetPeerId, op.relId, lineBytes, shared)
                shared.fill(0)
                storeForward.enqueue(env)
            }
        }
    }

    private fun handleIncomingQuicFrame(sender: InetSocketAddress, streamId: Int, payload: ByteArray) {
        val msg = String(payload, StandardCharsets.UTF_8)
        when {
            msg.startsWith("OP|") -> {
                val op = OpLogEngine.decodeOpLine(msg.removePrefix("OP|")) ?: return
                val expected = peerPubKeysByDevice[op.relId]?.second
                val res = opLog.applyRemoteOp(op, expectedPeerPubKeyB64 = expected)
                if (res is OpLogEngine.AppendResult.Accepted) {
                    opLog.recordDeliveryAck(op.opId, op.authorPeerId, TransportType.QUIC_UDP.label)
                    lastSyncMs = System.currentTimeMillis()
                    refreshSnapshot()
                }
            }
            msg.startsWith("ENV|") -> {
                val env = CircuitRelayAndStoreForward.decodeEnvelopeLine(msg.removePrefix("ENV|")) ?: return
                if (env.recipientPeerId == identity.peerId) {
                    val senderPub = env.senderPubKeyB64
                    val shared = runCatching { identity.deriveSharedSecret(senderPub) }.getOrNull() ?: return
                    val inner = storeForward.openEnvelope(env, shared)
                    shared.fill(0)
                    if (inner != null) handleIncomingQuicFrame(sender, streamId, inner)
                } else {
                    storeForward.enqueue(env)
                }
                refreshSnapshot()
            }
        }
    }

    private fun selectBestTransport() {
        val statuses = adapters.map { it.status() }
        val ranked = statuses.filter { it.active || it.available }
            .sortedByDescending { it.type.basePriority }
        activeTransport = when {
            ranked.isNotEmpty() -> ranked.first().type
            quic.natStatus == NatStatus.OPEN_OR_CONE -> TransportType.QUIC_UDP
            storeForward.storeForwardEnabled -> TransportType.STORE_AND_FORWARD
            else -> TransportType.MDNS_LAN
        }
    }

    private fun registerDiscovered(peer: DiscoveredPeer) {
        val cur = discovered[peer.peerId]
        if (cur == null) {
            discovered[peer.peerId] = peer
        } else {
            val mergedAddrs = (cur.addresses + peer.addresses).distinctBy { it.multiaddr }
            discovered[peer.peerId] = cur.copy(
                displayName = peer.displayName.ifEmpty { cur.displayName },
                pubKeyB64 = peer.pubKeyB64.ifEmpty { cur.pubKeyB64 },
                preferredTransport = if (peer.preferredTransport.basePriority >= cur.preferredTransport.basePriority) {
                    peer.preferredTransport
                } else cur.preferredTransport,
                addresses = mergedAddrs,
                lastSeenMs = maxOf(cur.lastSeenMs, peer.lastSeenMs),
                paired = cur.paired || peer.paired
            )
        }
    }

    private fun buildLocalMultiaddrs(): List<String> {
        val port = quic.localPort.takeIf { it > 0 } ?: 47392
        val out = mutableListOf<String>()
        runCatching {
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { ip ->
                            out.add("/ip4/$ip/udp/$port/quic/p2p/${identity.peerId}")
                        }
                    }
                }
            }
        }
        if (quic.externalEndpoint.isNotEmpty()) {
            QuicAndNatEngine.parseHostPort(quic.externalEndpoint)?.let { ep ->
                out.add("/ip4/${ep.address.hostAddress}/udp/${ep.port}/quic/p2p/${identity.peerId}")
            }
        }
        return out.distinct()
    }

    private fun parseMultiaddrToPeerAddress(ma: String): PeerAddress {
        val parts = ma.split('/').filter { it.isNotEmpty() }
        val ipIdx = parts.indexOfFirst { it == "ip4" || it == "ip6" }
        val udpIdx = parts.indexOfFirst { it == "udp" || it == "tcp" }
        val host = if (ipIdx >= 0 && ipIdx + 1 < parts.size) parts[ipIdx + 1] else ""
        val port = if (udpIdx >= 0 && udpIdx + 1 < parts.size) parts[udpIdx + 1].toIntOrNull() ?: 0 else 0
        val tr = when {
            ma.contains("/ble/") -> TransportType.BLE
            ma.contains("/p2p-circuit") -> TransportType.CIRCUIT_RELAY
            host.startsWith("192.168.") || host.startsWith("10.") -> TransportType.MDNS_LAN
            else -> TransportType.QUIC_UDP
        }
        return PeerAddress(ma, tr, host, port, System.currentTimeMillis())
    }

    private fun savePeerKey(deviceId: String, peerId: String, pubB64: String) {
        peerPubKeysByDevice[deviceId] = peerId to pubB64
        prefs.edit().putString("pk_$deviceId", "$peerId|$pubB64").apply()
    }

    private fun loadSavedPeerKeys() {
        prefs.all.forEach { (k, v) ->
            if (k.startsWith("pk_") && v is String) {
                val dev = k.removePrefix("pk_")
                val idx = v.indexOf('|')
                if (idx > 0) {
                    peerPubKeysByDevice[dev] = v.substring(0, idx) to v.substring(idx + 1)
                }
            }
        }
    }

    fun refreshSnapshot() {
        _diagnostics.value = buildSnapshot()
    }

    private fun buildSnapshot(): MeshDiagnosticsSnapshot {
        val adapterStatuses = adapters.map { it.status() }
        val quicStatus = TransportStatus(
            type = TransportType.QUIC_UDP,
            label = TransportType.QUIC_UDP.label,
            supported = true,
            available = true,
            active = quic.localPort > 0,
            peerCount = discovered.values.count { it.preferredTransport == TransportType.QUIC_UDP },
            detail = if (quic.localPort > 0) "Listening UDP :${quic.localPort} (${quic.natStatus.label})" else "Idle"
        )
        val sfStatus = TransportStatus(
            type = TransportType.STORE_AND_FORWARD,
            label = TransportType.STORE_AND_FORWARD.label,
            supported = true,
            available = storeForward.storeForwardEnabled,
            active = storeForward.storeForwardEnabled || storeForward.relayHelperEnabled,
            peerCount = storeForward.queuedCount(),
            detail = "${storeForward.queuedCount()} encrypted envelope(s) queued"
        )
        return MeshDiagnosticsSnapshot(
            localPeerId = identity.peerId,
            localDeviceId = runCatching { SyncHub.lanSync(app).peers().firstOrNull() ?: "" }.getOrDefault(""),
            activeTransport = activeTransport,
            natStatus = quic.natStatus,
            externalEndpoint = quic.externalEndpoint,
            dhtRoutingCount = dht.routingTableCount(),
            dhtRecordsCount = dht.storedRecordCount(),
            relayHelperEnabled = storeForward.relayHelperEnabled,
            storeForwardEnabled = storeForward.storeForwardEnabled,
            storeForwardQueuedCount = storeForward.queuedCount(),
            storeForwardForwardedCount = storeForward.forwardedCount,
            transportStatuses = adapterStatuses + quicStatus + sfStatus,
            discoveredPeers = discovered.values.sortedByDescending { it.lastSeenMs },
            recentAcks = opLog.recentAcks(15),
            ledgerStats = opLog.stats(),
            lastSyncMs = lastSyncMs,
            lastError = lastError
        )
    }

    companion object {
        @Volatile
        private var instance: MeshCoordinator? = null

        fun get(context: Context): MeshCoordinator {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: MeshCoordinator(context).also { instance = it }
            }
        }
    }
}
