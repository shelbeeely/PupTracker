package com.puptracker.app

import com.puptracker.app.sync.RemotePair
import com.puptracker.app.sync.SyncCrypto
import com.puptracker.app.sync.SyncProtocol
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.SecureRandom

class SyncCryptoTest {

    @Test
    fun pairingCodeNormalizationAndEncryptionRoundTrip() {
        val random = SecureRandom()
        val raw = SyncCrypto.newPairingCode(random)
        val formatted = SyncCrypto.formatCode(raw)
        assertEquals(raw, SyncCrypto.normalizeCode(formatted.lowercase()))
        assertNull(SyncCrypto.normalizeCode("TOO-SHORT"))

        val salt = SyncCrypto.randomBytes(random, SyncCrypto.NONCE_BYTES)
        val keyA = SyncCrypto.deriveKey(raw, salt, 200)
        val keyB = SyncCrypto.deriveKey(raw, salt, 200)
        assertArrayEquals(keyA, keyB)

        val aad = "PUP1-TEST".toByteArray(StandardCharsets.UTF_8)
        val plain = "Hello Pup Tracker!".toByteArray(StandardCharsets.UTF_8)
        val sealed = SyncCrypto.encrypt(keyA, plain, aad, random)
        val opened = SyncCrypto.decrypt(keyB, sealed, aad)
        assertArrayEquals(plain, opened)

        // Tampering throws
        val tampered = sealed.clone().also { it[it.size - 1] = (it.last().toInt() xor 0xFF).toByte() }
        var failed = false
        try {
            SyncCrypto.decrypt(keyB, tampered, aad)
        } catch (_: GeneralSecurityException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun syncProtocolFrameRoundTrip() {
        val msg = "pup-frame-payload-123".toByteArray(StandardCharsets.UTF_8)
        val out = ByteArrayOutputStream()
        SyncProtocol.writeFrame(out, msg)
        val read = SyncProtocol.readFrame(ByteArrayInputStream(out.toByteArray()))
        assertArrayEquals(msg, read)
    }

    @Test
    fun remotePairInviteAndReplyValidation() {
        val random = SecureRandom()
        val now = 1_700_000_000_000L
        val info = "PUPA1\n{\"deviceId\":\"d-a\",\"name\":\"Alex\"}"
        val inv = RemotePair.Invite.create(info, now, random)
        val encoded = RemotePair.encodeInvite(inv)
        assertTrue(encoded.startsWith(RemotePair.INVITE_PREFIX))

        val decoded = RemotePair.decodeInvite(encoded)
        assertNotNull(decoded)
        assertEquals(inv.expiresAt, decoded!!.expiresAt)
        assertFalse(decoded.expired(now + 1000L))
        assertTrue(decoded.expired(inv.expiresAt + 1L))

        val replyInfo = "PUPA1\n{\"deviceId\":\"d-b\"}"
        val reply = RemotePair.encodeReply(inv, replyInfo)
        assertTrue(reply.startsWith(RemotePair.REPLY_PREFIX))
        assertEquals(replyInfo, RemotePair.decodeReply(inv, reply))
    }
}
