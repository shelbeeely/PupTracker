package com.puptracker.app.crdt

import com.puptracker.app.core.Consent
import com.puptracker.app.core.PupContext
import com.puptracker.app.core.PupCore
import com.puptracker.app.core.PupCoreFeatures
import com.puptracker.app.core.PupState
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.LinkedHashMap

/**
 * Append-only, cryptographically signed transaction ledger & CRDT reconciler.
 *
 * Works identically on Android (with atomic file journaling in `filesDir`) and on the plain JVM
 * (in-memory mode for unit tests). Enforces:
 * - ECDSA signature & author PeerId binding on every remote operation
 * - Duplicate transaction prevention by `opId` and `txId`
 * - Relationship authorization (only valid paired/local members may mutate shared state)
 * - Strict priority for participation pauses (`PAUSE_SET(true)`) & consent withdrawal (`CONSENT_VOTE(false)`)
 * - Multi-peer delivery acknowledgements
 */
class OpLogEngine(
    private val identity: PeerIdentity,
    private val logFile: File? = null,
    private val ackFile: File? = null
) {
    sealed interface AppendResult {
        data class Accepted(val op: SignedOp, val deduplicated: Boolean = false) : AppendResult
        data class Rejected(val reason: String) : AppendResult
    }

    private val lock = Any()
    private val random = SecureRandom()
    private var clock = HlcTimestamp(System.currentTimeMillis(), 0, identity.peerId)
    private var headHash: String = LedgerStats.GENESIS_HASH

    private val ops = mutableListOf<SignedOp>()
    private val seenOpIds = linkedSetOf<String>()
    private val seenTxIds = linkedSetOf<String>()
    private val consentStates = linkedMapOf<String, VersionedConsent>() // key = "$relId:$agreementId:$memberId"
    private val pauseStates = linkedMapOf<String, PausePriorityState>() // key = "$relId:$memberId"
    private val acks = linkedMapOf<String, DeliveryAck>() // key = "$opId->$recipientPeerId"

    init {
        loadFromDisk()
    }

    fun recordLocalOp(
        relId: String,
        authorDeviceId: String,
        kind: OpKind,
        entityId: String,
        payloadCompact: String,
        txId: String = newTxId(kind, entityId),
        nowMs: Long = System.currentTimeMillis()
    ): AppendResult {
        synchronized(lock) {
            if (seenTxIds.contains(txId)) {
                val existing = ops.firstOrNull { it.txId == txId }
                if (existing != null) return AppendResult.Accepted(existing, deduplicated = true)
            }
            clock = clock.nextLocal(nowMs)
            val opId = "op-${clock.wallMs}-${clock.counter}-${randomHex(6)}"
            val unsigned = SignedOp(
                opId = opId,
                txId = txId,
                relId = relId,
                authorDeviceId = authorDeviceId,
                authorPeerId = identity.peerId,
                authorPubKeyB64 = identity.publicKeyB64,
                kind = kind,
                entityId = entityId,
                hlc = clock,
                wallAt = nowMs,
                prevHash = headHash,
                payloadCompact = payloadCompact
            )
            val signed = unsigned.copy(signatureB64 = identity.sign(unsigned.signableBytes()))
            acceptVerifiedOpLocked(signed)
            return AppendResult.Accepted(signed, deduplicated = false)
        }
    }

    /**
     * Validates signature, author PeerId binding, duplicate transaction IDs, and relationship permission.
     */
    fun applyRemoteOp(
        op: SignedOp,
        expectedPeerPubKeyB64: String? = null,
        allowedDeviceIds: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): AppendResult {
        synchronized(lock) {
            if (seenOpIds.contains(op.opId) || seenTxIds.contains(op.txId)) {
                return AppendResult.Accepted(op, deduplicated = true)
            }
            val derivedPeer = PeerIdentity.derivePeerIdFromB64(op.authorPubKeyB64)
                ?: return AppendResult.Rejected("invalid author public key")
            if (derivedPeer != op.authorPeerId) {
                return AppendResult.Rejected("author peerId mismatch")
            }
            if (expectedPeerPubKeyB64 != null && expectedPeerPubKeyB64.isNotBlank() &&
                op.authorPubKeyB64 != expectedPeerPubKeyB64
            ) {
                return AppendResult.Rejected("unexpected signer for relationship")
            }
            if (!PeerIdentity.verify(op.authorPubKeyB64, op.signableBytes(), op.signatureB64)) {
                return AppendResult.Rejected("bad signature")
            }
            if (allowedDeviceIds.isNotEmpty() && op.authorDeviceId !in allowedDeviceIds) {
                return AppendResult.Rejected("unauthorized member for relationship")
            }
            clock = clock.mergeRemote(op.hlc, nowMs)
            acceptVerifiedOpLocked(op)
            return AppendResult.Accepted(op, deduplicated = false)
        }
    }

    /**
     * Reconciles all CRDT consent and pause guarantees into [state] so offline priority invariants
     * (participation pauses and consent withdrawal) hold after every merge or local edit.
     */
    fun enforcePriorityInvariants(state: PupState, relId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        var changed = false
        synchronized(lock) {
            // 1. Pause priority invariant for this device & partner members
            val selfPause = pauseStates["$relId:${state.deviceId}"]
            if (selfPause != null && selfPause.paused && !state.settings.paused) {
                state.settings.paused = true
                state.settings.pausedAt = if (selfPause.pausedAt > 0L) selfPause.pausedAt else nowMs
                PupCore.touchMember(state, nowMs)
                changed = true
            }
            state.members.forEach { (mid, member) ->
                val mp = pauseStates["$relId:$mid"]
                if (mp != null && mp.paused && !member.paused) {
                    member.paused = true
                    member.updatedAt = maxOf(member.updatedAt, mp.pausedAt)
                    changed = true
                }
            }
            // 2. Agreement consent withdrawal priority invariant
            state.agreements.forEach { agr ->
                if (agr.deleted) return@forEach
                val prefix = "$relId:${agr.id}:"
                consentStates.entries
                    .filter { it.key.startsWith(prefix) }
                    .forEach { (_, vc) ->
                        val cur = agr.consents[vc.memberDeviceId]
                        if (cur == null ||
                            vc.version > cur.v ||
                            (vc.version == cur.v && !vc.yes && cur.yes)
                        ) {
                            agr.consents[vc.memberDeviceId] = Consent(
                                v = vc.version,
                                yes = vc.yes,
                                at = vc.at
                            )
                            agr.updatedAt = maxOf(agr.updatedAt, vc.at)
                            changed = true
                        }
                    }
            }
        }
        return changed
    }

    /**
     * Records a local or incoming pause transition inside the CRDT priority register.
     */
    fun recordPauseState(relId: String, memberDeviceId: String, paused: Boolean, atMs: Long): SignedOp {
        val payload = "paused=$paused;at=$atMs"
        val res = recordLocalOp(
            relId = relId,
            authorDeviceId = memberDeviceId,
            kind = OpKind.PAUSE_SET,
            entityId = memberDeviceId,
            payloadCompact = payload,
            nowMs = atMs
        )
        return (res as AppendResult.Accepted).op
    }

    /**
     * Records a versioned consent vote (`yes == false` for withdrawal always takes precedence concurrently).
     */
    fun recordConsentVote(
        relId: String,
        agreementId: String,
        memberDeviceId: String,
        version: Long,
        yes: Boolean,
        atMs: Long
    ): SignedOp {
        val payload = "agr=$agreementId;v=$version;yes=$yes;at=$atMs"
        val txId = "consent:$relId:$agreementId:$memberDeviceId:$version:$yes:$atMs"
        val res = recordLocalOp(
            relId = relId,
            authorDeviceId = memberDeviceId,
            kind = OpKind.CONSENT_VOTE,
            entityId = agreementId,
            payloadCompact = payload,
            txId = txId,
            nowMs = atMs
        )
        return (res as AppendResult.Accepted).op
    }

    fun recordDeliveryAck(opId: String, recipientPeerId: String, transport: String, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val opHash = ops.firstOrNull { it.opId == opId }?.opHash() ?: headHash
            val ack = DeliveryAck(opId, recipientPeerId, transport, nowMs, opHash)
            acks["$opId->$recipientPeerId"] = ack
            persistAcksLocked()
        }
    }

    fun opsSince(afterOpId: String?, relId: String? = null, limit: Int = 250): List<SignedOp> = synchronized(lock) {
        val filtered = if (relId.isNullOrEmpty()) ops else ops.filter { it.relId == relId }
        val startIdx = if (afterOpId.isNullOrEmpty()) 0 else {
            val found = filtered.indexOfFirst { it.opId == afterOpId }
            if (found >= 0) found + 1 else 0
        }
        filtered.drop(startIdx).take(limit)
    }

    fun recentAcks(limit: Int = 25): List<DeliveryAck> = synchronized(lock) {
        acks.values.toList().takeLast(limit).reversed()
    }

    fun verifyChainIntegrity(): Boolean = synchronized(lock) {
        var expectedPrev = LedgerStats.GENESIS_HASH
        for (op in ops) {
            if (op.authorPeerId == identity.peerId && op.prevHash != expectedPrev) {
                return@synchronized false
            }
            if (!PeerIdentity.verify(op.authorPubKeyB64, op.signableBytes(), op.signatureB64)) {
                return@synchronized false
            }
            if (op.authorPeerId == identity.peerId) {
                expectedPrev = op.opHash()
            }
        }
        true
    }

    fun stats(): LedgerStats = synchronized(lock) {
        val pausedCount = pauseStates.values.count { it.paused }
        val withdrawnCount = consentStates.values.count { !it.yes }
        val localOps = ops.count { it.authorPeerId == identity.peerId }
        val ackedOps = acks.values.map { it.opId }.toSet().size
        LedgerStats(
            totalOps = ops.size,
            uniqueTxCount = seenTxIds.size,
            headHash = headHash,
            activePauseCount = pausedCount,
            withdrawnConsentCount = withdrawnCount,
            pendingAckCount = (localOps - ackedOps).coerceAtLeast(0),
            confirmedAckCount = acks.size
        )
    }

    fun currentHlc(): HlcTimestamp = synchronized(lock) { clock }

    private fun acceptVerifiedOpLocked(op: SignedOp) {
        ops.add(op)
        seenOpIds.add(op.opId)
        seenTxIds.add(op.txId)
        if (op.authorPeerId == identity.peerId) {
            headHash = op.opHash()
        }
        updatePriorityMapsLocked(op)
        appendOpToDiskLocked(op)
        trimInMemoryIfNeededLocked()
    }

    private fun updatePriorityMapsLocked(op: SignedOp) {
        when (op.kind) {
            OpKind.PAUSE_SET -> {
                val kv = parseKv(op.payloadCompact)
                val paused = kv["paused"] == "true"
                val at = kv["at"]?.toLongOrNull() ?: op.wallAt
                val key = "${op.relId}:${op.authorDeviceId}"
                val candidate = PausePriorityState(op.authorDeviceId, paused, at, op.hlc)
                pauseStates[key] = pauseStates[key]?.mergeWith(candidate) ?: candidate
            }
            OpKind.CHECKIN_ADD -> {
                val kv = parseKv(op.payloadCompact)
                if (kv["color"] == "red") {
                    val key = "${op.relId}:${op.authorDeviceId}"
                    val candidate = PausePriorityState(op.authorDeviceId, true, op.wallAt, op.hlc)
                    pauseStates[key] = pauseStates[key]?.mergeWith(candidate) ?: candidate
                }
            }
            OpKind.CONSENT_VOTE -> {
                val kv = parseKv(op.payloadCompact)
                val agrId = kv["agr"] ?: op.entityId
                val version = kv["v"]?.toLongOrNull() ?: op.wallAt
                val yes = kv["yes"] != "false"
                val at = kv["at"]?.toLongOrNull() ?: op.wallAt
                val key = "${op.relId}:$agrId:${op.authorDeviceId}"
                val candidate = VersionedConsent(agrId, op.authorDeviceId, version, yes, at, op.hlc)
                consentStates[key] = consentStates[key]?.mergeWith(candidate) ?: candidate
            }
            else -> Unit
        }
    }

    private fun parseKv(raw: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (part in raw.split(';')) {
            val eq = part.indexOf('=')
            if (eq > 0) map[part.substring(0, eq)] = part.substring(eq + 1)
        }
        return map
    }

    private fun trimInMemoryIfNeededLocked() {
        while (ops.size > MAX_MEMORY_OPS) {
            ops.removeAt(0)
        }
    }

    private fun appendOpToDiskLocked(op: SignedOp) {
        val file = logFile ?: return
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).use { out ->
                out.write((encodeOpLine(op) + "\n").toByteArray(StandardCharsets.UTF_8))
            }
        } catch (_: Exception) {
        }
    }

    private fun persistAcksLocked() {
        val file = ackFile ?: return
        try {
            file.parentFile?.mkdirs()
            val lines = acks.values.toList().takeLast(300).joinToString("\n") { a ->
                "${a.opId}|${a.recipientPeerId}|${a.transport}|${a.ackedAtMs}|${a.opHash}"
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).use { it.write(lines.toByteArray(StandardCharsets.UTF_8)) }
            if (!tmp.renameTo(file)) tmp.delete()
        } catch (_: Exception) {
        }
    }

    private fun loadFromDisk() {
        val file = logFile
        if (file != null && file.isFile) {
            try {
                file.readLines(StandardCharsets.UTF_8).forEach { line ->
                    val op = decodeOpLine(line) ?: return@forEach
                    if (!seenOpIds.contains(op.opId)) {
                        ops.add(op)
                        seenOpIds.add(op.opId)
                        seenTxIds.add(op.txId)
                        if (op.authorPeerId == identity.peerId) {
                            headHash = op.opHash()
                        }
                        clock = clock.mergeRemote(op.hlc, System.currentTimeMillis())
                        updatePriorityMapsLocked(op)
                    }
                }
            } catch (_: Exception) {
            }
        }
        val af = ackFile
        if (af != null && af.isFile) {
            try {
                af.readLines(StandardCharsets.UTF_8).forEach { line ->
                    val parts = line.split('|')
                    if (parts.size >= 5) {
                        val ack = DeliveryAck(
                            opId = parts[0],
                            recipientPeerId = parts[1],
                            transport = parts[2],
                            ackedAtMs = parts[3].toLongOrNull() ?: 0L,
                            opHash = parts[4]
                        )
                        acks["${ack.opId}->${ack.recipientPeerId}"] = ack
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun newTxId(kind: OpKind, entityId: String): String =
        "tx-${kind.name}-${entityId.take(24)}-${System.currentTimeMillis()}-${randomHex(4)}"

    private fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MAX_MEMORY_OPS = 2500

        fun encodeOpLine(op: SignedOp): String {
            val payloadB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(op.payloadCompact.toByteArray(StandardCharsets.UTF_8))
            return listOf(
                op.opId,
                op.txId,
                op.relId,
                op.authorDeviceId,
                op.authorPeerId,
                op.authorPubKeyB64,
                op.kind.name,
                op.entityId,
                op.hlc.encode(),
                op.wallAt.toString(),
                op.prevHash,
                payloadB64,
                op.signatureB64
            ).joinToString("|")
        }

        fun decodeOpLine(line: String): SignedOp? {
            if (line.isBlank()) return null
            val parts = line.split('|')
            if (parts.size != 13) return null
            val kind = try { OpKind.valueOf(parts[6]) } catch (_: Exception) { return null }
            val hlc = HlcTimestamp.decode(parts[8]) ?: return null
            val wallAt = parts[9].toLongOrNull() ?: return null
            val payload = try {
                String(Base64.getUrlDecoder().decode(parts[11]), StandardCharsets.UTF_8)
            } catch (_: Exception) {
                return null
            }
            return SignedOp(
                opId = parts[0],
                txId = parts[1],
                relId = parts[2],
                authorDeviceId = parts[3],
                authorPeerId = parts[4],
                authorPubKeyB64 = parts[5],
                kind = kind,
                entityId = parts[7],
                hlc = hlc,
                wallAt = wallAt,
                prevHash = parts[10],
                payloadCompact = payload,
                signatureB64 = parts[12]
            )
        }
    }
}
