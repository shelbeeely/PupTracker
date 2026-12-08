package com.puptracker.app.mesh

import com.puptracker.app.crdt.PeerIdentity
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Optional decentralized Store-and-Forward & Circuit Relay buffer.
 *
 * Any participating device can opt-in temporarily when permitted to hold zero-knowledge encrypted
 * [ForwardEnvelope]s for disconnected peers until connectivity returns—requiring zero dedicated servers
 * or permanently online hardware.
 */
class CircuitRelayAndStoreForward(
    private val identity: PeerIdentity,
    private val queueDir: File? = null
) {
    private val lock = Any()
    private val random = SecureRandom()
    private val envelopes = linkedMapOf<String, ForwardEnvelope>() // key = envelopeId
    @Volatile
    var relayHelperEnabled: Boolean = false
    @Volatile
    var storeForwardEnabled: Boolean = true
    @Volatile
    var forwardedCount: Int = 0
        private set

    init {
        loadFromDisk()
    }

    fun sealForPeer(
        recipientPeerId: String,
        relId: String,
        plaintext: ByteArray,
        sharedKey32: ByteArray,
        ttlMs: Long = DEFAULT_TTL_MS,
        maxHops: Int = 3,
        nowMs: Long = System.currentTimeMillis()
    ): ForwardEnvelope {
        require(sharedKey32.size == 32) { "Shared relay key must be 32 bytes" }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val envId = "env-$nowMs-${randomHex(5)}"
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sharedKey32, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD("$envId|$recipientPeerId|$relId".toByteArray(StandardCharsets.UTF_8))
        val ct = cipher.doFinal(plaintext)
        val blob = ByteArray(12 + ct.size).apply {
            System.arraycopy(iv, 0, this, 0, 12)
            System.arraycopy(ct, 0, this, 12, ct.size)
        }
        val unsigned = ForwardEnvelope(
            envelopeId = envId,
            recipientPeerId = recipientPeerId,
            senderPeerId = identity.peerId,
            senderPubKeyB64 = identity.publicKeyB64,
            relId = relId,
            createdAtMs = nowMs,
            ttlExpiresAtMs = nowMs + ttlMs,
            hopsRemaining = maxHops,
            encryptedPayloadB64 = Base64.getEncoder().withoutPadding().encodeToString(blob)
        )
        return unsigned.copy(signatureB64 = identity.sign(unsigned.signableBytes()))
    }

    fun openEnvelope(
        envelope: ForwardEnvelope,
        sharedKey32: ByteArray,
        nowMs: Long = System.currentTimeMillis()
    ): ByteArray? {
        if (envelope.recipientPeerId != identity.peerId) return null
        if (!envelope.isAuthentic(nowMs)) return null
        return try {
            val blob = Base64.getDecoder().decode(envelope.encryptedPayloadB64)
            if (blob.size < 28) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(sharedKey32, "AES"),
                GCMParameterSpec(128, blob, 0, 12)
            )
            cipher.updateAAD("${envelope.envelopeId}|${envelope.recipientPeerId}|${envelope.relId}".toByteArray(StandardCharsets.UTF_8))
            cipher.doFinal(blob, 12, blob.size - 12)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Accepts a signed encrypted envelope for local outbound retry or helper Store-and-Forward buffering.
     */
    fun enqueue(envelope: ForwardEnvelope, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!envelope.isAuthentic(nowMs)) return false
        val isOwnOutbound = envelope.senderPeerId == identity.peerId
        if (!isOwnOutbound && !storeForwardEnabled && !relayHelperEnabled) return false

        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            if (envelopes.containsKey(envelope.envelopeId)) return false
            if (envelopes.size >= MAX_ENVELOPES) {
                val oldestKey = envelopes.keys.firstOrNull()
                if (oldestKey != null) removeLocked(oldestKey)
            }
            envelopes[envelope.envelopeId] = envelope
            persistEnvelopeLocked(envelope)
            return true
        }
    }

    fun pendingForRecipient(peerId: String, nowMs: Long = System.currentTimeMillis()): List<ForwardEnvelope> {
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            return envelopes.values.filter { it.recipientPeerId == peerId }
        }
    }

    fun allQueued(nowMs: Long = System.currentTimeMillis()): List<ForwardEnvelope> {
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            return envelopes.values.toList()
        }
    }

    fun markForwarded(envelopeId: String) {
        synchronized(lock) {
            if (removeLocked(envelopeId)) {
                forwardedCount++
            }
        }
    }

    fun queuedCount(nowMs: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        pruneExpiredLocked(nowMs)
        envelopes.size
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val expired = envelopes.values.filter { nowMs > it.ttlExpiresAtMs }.map { it.envelopeId }
        expired.forEach { removeLocked(it) }
    }

    private fun removeLocked(envelopeId: String): Boolean {
        val existed = envelopes.remove(envelopeId) != null
        queueDir?.let { dir ->
            val f = File(dir, "$envelopeId.env")
            if (f.canonicalFile.parentFile == dir.canonicalFile) f.delete()
        }
        return existed
    }

    private fun persistEnvelopeLocked(env: ForwardEnvelope) {
        val dir = queueDir ?: return
        try {
            dir.mkdirs()
            val f = File(dir, "${env.envelopeId}.env")
            if (f.canonicalFile.parentFile != dir.canonicalFile) return
            val line = encodeEnvelopeLine(env)
            val tmp = File(dir, "${env.envelopeId}.tmp")
            FileOutputStream(tmp).use { it.write(line.toByteArray(StandardCharsets.UTF_8)) }
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (_: Exception) {
        }
    }

    private fun loadFromDisk() {
        val dir = queueDir ?: return
        if (!dir.isDirectory) return
        val now = System.currentTimeMillis()
        dir.listFiles { f -> f.isFile && f.name.endsWith(".env") }?.forEach { file ->
            try {
                val env = decodeEnvelopeLine(file.readText(StandardCharsets.UTF_8))
                if (env != null && env.isAuthentic(now)) {
                    envelopes[env.envelopeId] = env
                } else {
                    file.delete()
                }
            } catch (_: Exception) {
                file.delete()
            }
        }
    }

    private fun randomHex(bytes: Int): String =
        ByteArray(bytes).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    companion object {
        const val DEFAULT_TTL_MS = 7L * 86_400_000L
        const val MAX_ENVELOPES = 200

        fun encodeEnvelopeLine(env: ForwardEnvelope): String = listOf(
            env.envelopeId,
            env.recipientPeerId,
            env.senderPeerId,
            env.senderPubKeyB64,
            env.relId,
            env.createdAtMs.toString(),
            env.ttlExpiresAtMs.toString(),
            env.hopsRemaining.toString(),
            env.encryptedPayloadB64,
            env.signatureB64
        ).joinToString("|")

        fun decodeEnvelopeLine(line: String): ForwardEnvelope? {
            val parts = line.trim().split('|')
            if (parts.size != 10) return null
            return ForwardEnvelope(
                envelopeId = parts[0],
                recipientPeerId = parts[1],
                senderPeerId = parts[2],
                senderPubKeyB64 = parts[3],
                relId = parts[4],
                createdAtMs = parts[5].toLongOrNull() ?: return null,
                ttlExpiresAtMs = parts[6].toLongOrNull() ?: return null,
                hopsRemaining = parts[7].toIntOrNull() ?: return null,
                encryptedPayloadB64 = parts[8],
                signatureB64 = parts[9]
            )
        }
    }
}
