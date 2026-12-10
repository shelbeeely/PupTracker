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

    val communityRelays = CommunityRelayClient()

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
    @Volatile
    private var ipv6Count: Int = 0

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
        communityRelays.updateEnabled(prefs.getBoolean("auto_community_fallback", true))
        val savedRelays = prefs.getString("community_relays", "")?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (savedRelays.isNotEmpty()) {
            communityRelays.updateRelays(savedRelays)
        }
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
            if (ipv6Count > 0) add("quic-ip6")
            add("crdt-v1")
            add("cas-media")
            if (storeForward.storeForwardEnabled) add("store-forward")
            if (storeForward.relayHelperEnabled) add("circuit-relay")
            if (communityRelays.enabled) add("community-wss-fallback")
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

    fun setAutoCommunityFallbackEnabled(enabled: Boolean) {
        communityRelays.updateEnabled(enabled)
        prefs.edit().putBoolean("auto_community_fallback", enabled).apply()
        selectBestTransport()
        refreshSnapshot()
    }

    fun setCommunityRelays(rawText: String): String {
        val list = rawText.split(Regex("[\\s,]+")).map { it.trim() }.filter { it.isNotEmpty() }
        val (saved, err) = communityRelays.updateRelays(list)
        if (err.isNotEmpty()) return err
        prefs.edit().putString("community_relays", saved.joinToString("\n")).apply()
        refreshSnapshot()
        return ""
    }

    fun resetCommunityRelays() {
        communityRelays.updateRelays(CommunityRelayClient.DEFAULT_RELAYS)
        prefs.edit().remove("community_relays").apply()
        refreshSnapshot()
    }

    fun probeCommunityRelays(): List<CommunityRelayClient.RelayProbeItem> {
        val res = communityRelays.probeRelays()
        refreshSnapshot()
        return res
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

    fun deriveSharedSecretForDevice(deviceId: String): ByteArray? {
        val pubB64 = peerPubKeysByDevice[deviceId]?.second ?: return null
        return runCatching { identity.deriveSharedSecret(pubB64) }.getOrNull()
    }

    fun removePeerKey(deviceId: String) {
        val removed = peerPubKeysByDevice.remove(deviceId)
        prefs.edit().remove("pk_$deviceId").apply()
        if (removed != null) {
            discovered.remove(removed.first)
        }
        refreshSnapshot()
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
                    .sortedByDescending { it.host.contains(':') } // prioritize IPv6 direct
                    .mapTo(this) { InetSocketAddress(it.host, it.port) }
            }
            if (addrs.isNotEmpty()) {
                quic.probeNatEndpoint(addrs)
                val direct = quic.attemptHolePunch(addrs, rounds = 2, delayMs = 80L)
                if (direct == null && quic.natStatus == NatStatus.SYMMETRIC_OR_RESTRICTED) {
                    val wanTarget = addrs.firstOrNull { !it.address.isSiteLocalAddress && !it.address.isLoopbackAddress }
                    if (wanTarget != null) {
                        val hit = quic.attemptMultiPortPunch(wanTarget.address, wanTarget.port)
                        if (hit != null) {
                            lastSyncMs = System.currentTimeMillis()
                        }
                    }
                }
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
            // Flush Store-and-Forward envelopes over QUIC or automatic community relay fallback
            val queued = storeForward.allQueued()
            for (env in queued) {
                val peer = discovered[env.recipientPeerId]
                val udpAddr = peer?.addresses?.firstOrNull { it.host.isNotEmpty() && it.port > 0 }
                    ?.let { InetSocketAddress(it.host, it.port) }
                val raw = ("ENV|" + CircuitRelayAndStoreForward.encodeEnvelopeLine(env)).toByteArray(StandardCharsets.UTF_8)
                if (udpAddr != null && raw.size <= QuicAndNatEngine.MAX_DGRAM_PAYLOAD && quic.sendReliable(udpAddr, 2, raw)) {
                    storeForward.markForwarded(env.envelopeId)
                } else if (communityRelays.enabled && env.senderPeerId == identity.peerId) {
                    val pubB64 = peerPubKeysByDevice[env.relId]?.second
                        ?: peerPubKeysByDevice.values.firstOrNull { it.first == env.recipientPeerId }?.second
                    if (!pubB64.isNullOrBlank()) {
                        runCatching {
                            val shared = identity.deriveSharedSecret(pubB64)
                            val tag = CommunityRelayClient.deriveBlindedTag(shared, "mesh", env.recipientPeerId)
                            shared.fill(0)
                            val pubRes = communityRelays.publishEncryptedPayload(tag, raw, CommunityRelayClient.PAYLOAD_PREFIX_ENV)
                            if (pubRes.ackedRelays > 0) {
                                storeForward.markForwarded(env.envelopeId)
                            }
                        }
                    }
                }
            }
            pollCommunityMeshEnvelopes()
            lastSyncMs = System.currentTimeMillis()
            selectBestTransport()
            refreshSnapshot()
        }
    }

    fun pollCommunityMeshEnvelopes(): Int {
        if (!communityRelays.enabled || peerPubKeysByDevice.isEmpty()) return 0
        val tagsToPeers = LinkedHashMap<String, Pair<String, String>>()
        val allTags = mutableListOf<String>()
        peerPubKeysByDevice.values.distinctBy { it.first }.forEach { (peerId, pubB64) ->
            runCatching {
                val shared = identity.deriveSharedSecret(pubB64)
                val tags = CommunityRelayClient.recentDayTags(shared, "mesh", identity.peerId)
                shared.fill(0)
                tags.forEach { t ->
                    tagsToPeers[t] = peerId to pubB64
                    allTags.add(t)
                }
            }
        }
        if (allTags.isEmpty()) return 0
        val sinceSec = (System.currentTimeMillis() / 1000L) - (2L * 86_400L)
        val res = communityRelays.fetchByBlindedTags(
            blindedTagsHex = allTags,
            sinceSec = sinceSec,
            expectedPrefix = CommunityRelayClient.PAYLOAD_PREFIX_ENV
        )
        var applied = 0
        for (item in res.items) {
            if (processIncomingFramePayload(identity, opLog, storeForward, peerPubKeysByDevice, item.payloadBytes)) {
                applied++
            }
        }
        if (applied > 0) {
            lastSyncMs = System.currentTimeMillis()
            refreshSnapshot()
        }
        return applied
    }

    private fun dispatchOpToPeer(op: SignedOp) {
        val targetInfo = peerPubKeysByDevice[op.relId] ?: return
        val targetPeerId = targetInfo.first
        val targetPubB64 = targetInfo.second
        val peer = discovered[targetPeerId]
        val lineBytes = ("OP|" + OpLogEngine.encodeOpLine(op)).toByteArray(StandardCharsets.UTF_8)

        var deliveredVia: TransportType? = null
        if (peer != null) {
            val orderedAddrs = peer.addresses.filter { it.host.isNotEmpty() && it.port > 0 }
                .sortedByDescending { it.host.contains(':') }
            for (addr in orderedAddrs.take(3)) {
                if (lineBytes.size <= QuicAndNatEngine.MAX_DGRAM_PAYLOAD) {
                    val targetSock = InetSocketAddress(addr.host, addr.port)
                    if (quic.sendReliable(targetSock, 1, lineBytes)) {
                        deliveredVia = TransportType.QUIC_UDP
                        break
                    }
                }
            }
        }
        if (deliveredVia != null) {
            opLog.recordDeliveryAck(op.opId, targetPeerId, deliveredVia.label)
            lastSyncMs = System.currentTimeMillis()
        } else if (targetPubB64.isNotBlank()) {
            runCatching {
                val shared = identity.deriveSharedSecret(targetPubB64)
                val env = storeForward.sealForPeer(targetPeerId, op.relId, lineBytes, shared)
                val tag = CommunityRelayClient.deriveBlindedTag(shared, "mesh", targetPeerId)
                shared.fill(0)
                if (communityRelays.enabled) {
                    val raw = ("ENV|" + CircuitRelayAndStoreForward.encodeEnvelopeLine(env)).toByteArray(StandardCharsets.UTF_8)
                    val pub = communityRelays.publishEncryptedPayload(tag, raw, CommunityRelayClient.PAYLOAD_PREFIX_ENV)
                    if (pub.ackedRelays > 0) {
                        opLog.recordDeliveryAck(op.opId, targetPeerId, TransportType.COMMUNITY_RELAY.label)
                        lastSyncMs = System.currentTimeMillis()
                        return
                    }
                }
                if (storeForward.storeForwardEnabled) {
                    storeForward.enqueue(env)
                }
            }
        }
    }

    private fun handleIncomingQuicFrame(sender: InetSocketAddress, streamId: Int, payload: ByteArray) {
        val processed = processIncomingFramePayload(
            identity = identity,
            opLog = opLog,
            storeForward = storeForward,
            peerPubKeysByDevice = peerPubKeysByDevice,
            payload = payload
        )
        if (processed) {
            lastSyncMs = System.currentTimeMillis()
            refreshSnapshot()
        }
    }

    private fun selectBestTransport() {
        val statuses = adapters.map { it.status() }
        val ranked = statuses.filter { it.active || it.available }
            .sortedByDescending { it.type.basePriority }
        activeTransport = when {
            ranked.isNotEmpty() -> ranked.first().type
            quic.natStatus == NatStatus.OPEN_OR_CONE || ipv6Count > 0 -> TransportType.QUIC_UDP
            communityRelays.enabled -> TransportType.COMMUNITY_RELAY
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
        val v6Out = mutableListOf<String>()
        val v4Out = mutableListOf<String>()
        runCatching {
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) continue
                    when (addr) {
                        is java.net.Inet6Address -> {
                            val raw = addr.hostAddress?.substringBefore('%') ?: continue
                            val firstByte = addr.address[0].toInt() and 0xFF
                            val isUniqueLocal = (firstByte and 0xFE) == 0xFC
                            if (!isUniqueLocal) {
                                v6Out.add("/ip6/$raw/udp/$port/quic/p2p/${identity.peerId}")
                            }
                        }
                        is java.net.Inet4Address -> {
                            addr.hostAddress?.let { ip ->
                                v4Out.add("/ip4/$ip/udp/$port/quic/p2p/${identity.peerId}")
                            }
                        }
                    }
                }
            }
        }
        ipv6Count = v6Out.distinct().size
        val out = mutableListOf<String>()
        out.addAll(v6Out)
        if (quic.externalEndpoint.isNotEmpty()) {
            QuicAndNatEngine.parseHostPort(quic.externalEndpoint)?.let { ep ->
                val raw = ep.address.hostAddress?.substringBefore('%') ?: ""
                if (raw.isNotEmpty()) {
                    val proto = if (ep.address is java.net.Inet6Address) "ip6" else "ip4"
                    out.add("/$proto/$raw/udp/${ep.port}/quic/p2p/${identity.peerId}")
                }
            }
        }
        out.addAll(v4Out)
        return out.distinct()
    }

    private fun parseMultiaddrToPeerAddress(ma: String): PeerAddress {
        val parts = ma.split('/').filter { it.isNotEmpty() }
        val ipIdx = parts.indexOfFirst { it == "ip4" || it == "ip6" }
        val udpIdx = parts.indexOfFirst { it == "udp" || it == "tcp" }
        val host = if (ipIdx >= 0 && ipIdx + 1 < parts.size) parts[ipIdx + 1].substringBefore('%') else ""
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
        val pool = communityRelays.telemetry
        val communityStatus = TransportStatus(
            type = TransportType.COMMUNITY_RELAY,
            label = TransportType.COMMUNITY_RELAY.label,
            supported = true,
            available = communityRelays.enabled,
            active = communityRelays.enabled && pool.reachableCount > 0,
            peerCount = pool.reachableCount,
            detail = when {
                !communityRelays.enabled -> "Disabled (local/P2P only)"
                pool.lastLatencyMs > 0L -> "${pool.reachableCount}/${pool.relayCount} relays • ${pool.lastLatencyMs} ms"
                else -> "${pool.relayCount} outbound wss:// relays ready"
            }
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
            autoCommunityFallbackEnabled = communityRelays.enabled,
            communityRelays = communityRelays.relays,
            communityReachableCount = pool.reachableCount,
            communityLatencyMs = pool.lastLatencyMs,
            communityLastPollMs = pool.lastPollMs,
            communityLastError = pool.lastError,
            ipv6AddressesCount = ipv6Count,
            transportStatuses = adapterStatuses + quicStatus + communityStatus + sfStatus,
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

        internal fun processIncomingFramePayload(
            identity: PeerIdentity,
            opLog: OpLogEngine,
            storeForward: CircuitRelayAndStoreForward,
            peerPubKeysByDevice: Map<String, Pair<String, String>>,
            payload: ByteArray,
            depth: Int = 0
        ): Boolean {
            if (depth > 1 || payload.isEmpty()) return false
            val msg = String(payload, StandardCharsets.UTF_8)
            return when {
                msg.startsWith("OP|") -> {
                    val op = OpLogEngine.decodeOpLine(msg.removePrefix("OP|")) ?: return false
                    val paired = peerPubKeysByDevice[op.authorDeviceId]
                        ?: peerPubKeysByDevice[op.relId]
                        ?: peerPubKeysByDevice.values.firstOrNull { it.first == op.authorPeerId }
                        ?: return false
                    if (op.authorPeerId != paired.first || op.authorPubKeyB64 != paired.second) return false
                    val res = opLog.applyRemoteOp(op, expectedPeerPubKeyB64 = paired.second)
                    if (res is OpLogEngine.AppendResult.Accepted) {
                        opLog.recordDeliveryAck(op.opId, op.authorPeerId, TransportType.QUIC_UDP.label)
                        true
                    } else {
                        false
                    }
                }
                msg.startsWith("ENV|") -> {
                    if (depth > 0) return false
                    val env = CircuitRelayAndStoreForward.decodeEnvelopeLine(msg.removePrefix("ENV|")) ?: return false
                    if (env.recipientPeerId == identity.peerId) {
                        val paired = peerPubKeysByDevice[env.relId]
                            ?: peerPubKeysByDevice.values.firstOrNull { it.first == env.senderPeerId }
                            ?: return false
                        if (env.senderPeerId != paired.first || env.senderPubKeyB64 != paired.second) return false
                        val shared = runCatching { identity.deriveSharedSecret(paired.second) }.getOrNull() ?: return false
                        val inner = storeForward.openEnvelope(env, shared)
                        shared.fill(0)
                        if (inner != null && String(inner, StandardCharsets.UTF_8).startsWith("OP|")) {
                            processIncomingFramePayload(
                                identity = identity,
                                opLog = opLog,
                                storeForward = storeForward,
                                peerPubKeysByDevice = peerPubKeysByDevice,
                                payload = inner,
                                depth = depth + 1
                            )
                        } else {
                            false
                        }
                    } else if (storeForward.relayHelperEnabled && env.hopsRemaining > 0 && env.senderPeerId != identity.peerId) {
                        storeForward.enqueue(env)
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
    }
}
