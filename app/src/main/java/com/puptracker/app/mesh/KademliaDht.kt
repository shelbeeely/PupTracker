package com.puptracker.app.mesh

import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Pure-Kotlin 256-bit Kademlia DHT routing table & signed peer/provider store.
 *
 * No hardcoded bootstrap node or centralized directory is required:
 * any mDNS peer, Wi-Fi Direct/Aware peer, BLE peer, QR pairing contact, or previously seen peer
 * dynamically seeds and refreshes K-buckets.
 */
class KademliaDht(
    private val localPeerId: String,
    private val kBucketSize: Int = 20
) {
    private val lock = Any()
    private val localKey = keyHash(localPeerId)
    private val buckets = Array(256) { ArrayDeque<SignedPeerRecord>() }
    private val records = linkedMapOf<String, SignedPeerRecord>() // key = peerId
    private val providers = linkedMapOf<String, MutableSet<String>>() // key = cid or relId -> peerIds

    fun upsertPeerRecord(record: SignedPeerRecord, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!record.isValid(nowMs)) return false
        synchronized(lock) {
            val existing = records[record.peerId]
            if (existing != null && existing.seq > record.seq) return false
            records[record.peerId] = record
            if (record.peerId != localPeerId) {
                insertIntoBucketLocked(record)
            }
            return true
        }
    }

    fun getPeerRecord(peerId: String, nowMs: Long = System.currentTimeMillis()): SignedPeerRecord? {
        synchronized(lock) {
            val rec = records[peerId] ?: return null
            if (nowMs > rec.issuedAtMs + rec.ttlMs) {
                records.remove(peerId)
                return null
            }
            return rec
        }
    }

    fun findClosestPeers(targetPeerId: String, limit: Int = kBucketSize, nowMs: Long = System.currentTimeMillis()): List<SignedPeerRecord> {
        val targetKey = keyHash(targetPeerId)
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            return records.values
                .filter { it.peerId != localPeerId }
                .sortedBy { xorDistance(targetKey, keyHash(it.peerId)) }
                .take(limit)
        }
    }

    fun announceProvider(topicKey: String, peerId: String) {
        if (topicKey.isBlank() || peerId.isBlank()) return
        synchronized(lock) {
            providers.getOrPut(topicKey) { linkedSetOf() }.add(peerId)
        }
    }

    fun findProviders(topicKey: String, nowMs: Long = System.currentTimeMillis()): List<SignedPeerRecord> {
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            val ids = providers[topicKey] ?: return emptyList()
            return ids.mapNotNull { records[it] }
        }
    }

    fun allKnownPeers(nowMs: Long = System.currentTimeMillis()): List<SignedPeerRecord> = synchronized(lock) {
        pruneExpiredLocked(nowMs)
        records.values.filter { it.peerId != localPeerId }
    }

    fun routingTableCount(): Int = synchronized(lock) {
        buckets.sumOf { it.size }
    }

    fun storedRecordCount(): Int = synchronized(lock) { records.size }

    private fun insertIntoBucketLocked(record: SignedPeerRecord) {
        val bIdx = bucketIndex(localKey, keyHash(record.peerId))
        val bucket = buckets[bIdx]
        bucket.removeAll { it.peerId == record.peerId }
        if (bucket.size >= kBucketSize) {
            bucket.removeFirst()
        }
        bucket.addLast(record)
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val expired = records.entries.filter { nowMs > it.value.issuedAtMs + it.value.ttlMs }.map { it.key }
        expired.forEach { pid ->
            records.remove(pid)
            buckets.forEach { bucket -> bucket.removeAll { it.peerId == pid } }
        }
    }

    companion object {
        fun keyHash(peerId: String): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(peerId.toByteArray(StandardCharsets.UTF_8))

        fun xorDistance(a: ByteArray, b: ByteArray): BigInteger {
            val x = ByteArray(32)
            for (i in 0 until 32) {
                x[i] = (a[i].toInt() xor b[i].toInt()).toByte()
            }
            return BigInteger(1, x)
        }

        fun bucketIndex(local: ByteArray, remote: ByteArray): Int {
            for (byteIdx in 0 until 32) {
                val diff = (local[byteIdx].toInt() xor remote[byteIdx].toInt()) and 0xFF
                if (diff != 0) {
                    val msb = 7 - Integer.numberOfLeadingZeros(diff) + 24
                    return ((31 - byteIdx) * 8 + msb).coerceIn(0, 255)
                }
            }
            return 0
        }
    }
}
