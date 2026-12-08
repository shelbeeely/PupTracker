package com.puptracker.app.crdt

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.max

/**
 * Hybrid Logical Clock (HLC) providing deterministic causal ordering without synchronized wall clocks.
 */
data class HlcTimestamp(
    val wallMs: Long,
    val counter: Int,
    val nodeId: String
) : Comparable<HlcTimestamp> {

    override fun compareTo(other: HlcTimestamp): Int {
        if (wallMs != other.wallMs) return wallMs.compareTo(other.wallMs)
        if (counter != other.counter) return counter.compareTo(other.counter)
        return nodeId.compareTo(other.nodeId)
    }

    fun encode(): String = "$wallMs:$counter:$nodeId"

    fun nextLocal(physicalNowMs: Long): HlcTimestamp {
        val nextWall = max(wallMs, physicalNowMs)
        val nextCounter = if (nextWall == wallMs) counter + 1 else 0
        return HlcTimestamp(nextWall, nextCounter, nodeId)
    }

    fun mergeRemote(remote: HlcTimestamp, physicalNowMs: Long): HlcTimestamp {
        val nextWall = maxOf(physicalNowMs, wallMs, remote.wallMs)
        val nextCounter = when {
            nextWall == wallMs && nextWall == remote.wallMs -> max(counter, remote.counter) + 1
            nextWall == wallMs -> counter + 1
            nextWall == remote.wallMs -> remote.counter + 1
            else -> 0
        }
        return HlcTimestamp(nextWall, nextCounter, nodeId)
    }

    companion object {
        fun decode(raw: String): HlcTimestamp? {
            val p1 = raw.indexOf(':')
            if (p1 <= 0) return null
            val p2 = raw.indexOf(':', p1 + 1)
            if (p2 <= p1 + 1) return null
            val wall = raw.substring(0, p1).toLongOrNull() ?: return null
            val cnt = raw.substring(p1 + 1, p2).toIntOrNull() ?: return null
            val node = raw.substring(p2 + 1)
            if (node.isEmpty()) return null
            return HlcTimestamp(wall, cnt, node)
        }
    }
}

enum class OpKind {
    TASK_UPSERT,
    TASK_COMPLETE,
    TASK_REOPEN,
    REWARD_UPSERT,
    REWARD_REDEEM,
    CHECKIN_ADD,
    PAUSE_SET,
    AGREEMENT_UPSERT,
    CONSENT_VOTE,
    NOTE_SEND,
    PROOF_SUBMIT,
    PROOF_REVIEW,
    CONSEQUENCE_UPSERT,
    REQUEST_UPSERT,
    GOAL_UPSERT,
    LETTER_UPSERT,
    PROFILE_SYNC,
    MEDIA_ANNOUNCE,
    STATE_CHECKPOINT
}

/**
 * Immutable cryptographically signed CRDT operation appended to each device's local ledger.
 */
data class SignedOp(
    val opId: String,
    val txId: String,
    val relId: String,
    val authorDeviceId: String,
    val authorPeerId: String,
    val authorPubKeyB64: String,
    val kind: OpKind,
    val entityId: String,
    val hlc: HlcTimestamp,
    val wallAt: Long,
    val prevHash: String,
    val payloadCompact: String,
    val signatureB64: String = ""
) {
    fun signableBytes(): ByteArray {
        val canonical = buildString {
            append(opId).append('\n')
            append(txId).append('\n')
            append(relId).append('\n')
            append(authorDeviceId).append('\n')
            append(authorPeerId).append('\n')
            append(kind.name).append('\n')
            append(entityId).append('\n')
            append(hlc.encode()).append('\n')
            append(wallAt).append('\n')
            append(prevHash).append('\n')
            append(payloadCompact)
        }
        return canonical.toByteArray(StandardCharsets.UTF_8)
    }

    fun opHash(): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(signableBytes())
        md.update(0)
        md.update(signatureB64.toByteArray(StandardCharsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Versioned consent record with deterministic conflict resolution:
 * highest version wins; on concurrent edits at equal version, withdrawal (yes == false) ALWAYS wins.
 */
data class VersionedConsent(
    val agreementId: String,
    val memberDeviceId: String,
    val version: Long,
    val yes: Boolean,
    val at: Long,
    val hlc: HlcTimestamp
) {
    fun mergeWith(incoming: VersionedConsent): VersionedConsent {
        if (incoming.version != version) return if (incoming.version > version) incoming else this
        // Safety priority: withdrawal ALWAYS beats affirmative at the same consent version.
        if (incoming.yes != yes) return if (!incoming.yes) incoming else this
        return if (incoming.hlc > hlc) incoming else this
    }
}

/**
 * Participation pause state with safety priority:
 * if a pause (paused = true) and resume (paused = false) happen concurrently offline or within the
 * same logical window, pausing ALWAYS takes priority until an explicit newer resume follows it causally.
 */
data class PausePriorityState(
    val memberDeviceId: String,
    val paused: Boolean,
    val pausedAt: Long,
    val hlc: HlcTimestamp
) {
    fun mergeWith(incoming: PausePriorityState): PausePriorityState {
        // Explicit causal dominance by wallMs gap > 0 if not equal; within concurrent HLC walls, paused=true wins
        if (incoming.hlc.wallMs == hlc.wallMs) {
            if (incoming.paused != paused) return if (incoming.paused) incoming else this
        }
        if (incoming.paused && !paused && incoming.hlc.wallMs >= hlc.wallMs) return incoming
        if (paused && !incoming.paused && hlc.wallMs >= incoming.hlc.wallMs) return this
        return if (incoming.hlc > hlc) incoming else this
    }
}

data class DeliveryAck(
    val opId: String,
    val recipientPeerId: String,
    val transport: String,
    val ackedAtMs: Long,
    val opHash: String
)

data class LedgerStats(
    val totalOps: Int = 0,
    val uniqueTxCount: Int = 0,
    val headHash: String = GENESIS_HASH,
    val activePauseCount: Int = 0,
    val withdrawnConsentCount: Int = 0,
    val pendingAckCount: Int = 0,
    val confirmedAckCount: Int = 0
) {
    companion object {
        const val GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000"
    }
}
