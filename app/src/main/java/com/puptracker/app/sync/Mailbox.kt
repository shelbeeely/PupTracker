package com.puptracker.app.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Letters between two paired phones through the relay computer's mailbox (2.5).
 */
object Mailbox {
    /** Slots: a newer letter at the relay replaces the older one in the same slot. 0 is never kept. */
    const val SLOT_NOW = 0
    const val SLOT_SYNC = 1
    const val SLOT_REPLY = 2

    /** Kinds of letter. */
    const val SYNC: Byte = 'S'.code.toByte()
    const val REPLY: Byte = 'R'.code.toByte()
    const val TEST: Byte = 'T'.code.toByte()
    const val TEST_BACK: Byte = 'U'.code.toByte()
    const val MEET: Byte = 'M'.code.toByte()

    private val POST_LABEL = "PUPPOST1".toByteArray(StandardCharsets.US_ASCII)
    private val POST_CHECK_LABEL = "PUPPOSTH".toByteArray(StandardCharsets.US_ASCII)
    private val CLAIM_LABEL = "PUPCLAIM1".toByteArray(StandardCharsets.US_ASCII)
    private val INBOX_LABEL = "PUPIN1".toByteArray(StandardCharsets.US_ASCII)
    private val KEY_LABEL = "PUPMAILKEY1".toByteArray(StandardCharsets.US_ASCII)
    private val AAD_LABEL = "PUPMB1".toByteArray(StandardCharsets.US_ASCII)
    private const val VERSION = 1
    const val MAX_PLAIN = 12 shl 20

    class Letter(
        val kind: Byte,
        val seq: Long,
        val at: Long,
        val from: String,
        val to: String,
        payload: String?
    ) {
        val payload: String = payload ?: ""
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun claim(pairKey: ByteArray, deviceId: String): ByteArray =
        RemoteLink.hmac(pairKey, SyncProtocol.concat(CLAIM_LABEL, deviceId.toByteArray(StandardCharsets.UTF_8)))

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun postPass(pairKey: ByteArray, recipientId: String): ByteArray =
        RemoteLink.hmac(pairKey, SyncProtocol.concat(POST_LABEL, recipientId.toByteArray(StandardCharsets.UTF_8)))

    @JvmStatic
    fun postCheck(pass: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(POST_CHECK_LABEL)
        return md.digest(pass)
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun interest(pairKey: ByteArray, myId: String): ByteArray =
        SyncProtocol.concat(claim(pairKey, myId), postCheck(postPass(pairKey, myId)))

    @JvmStatic
    fun inbox(claim: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(INBOX_LABEL)
        return md.digest(claim)
    }

    @Throws(GeneralSecurityException::class)
    private fun mailKey(pairKey: ByteArray): ByteArray {
        val k = RemoteLink.hmac(pairKey, KEY_LABEL)
        return if (k.size == 32) k else k.copyOf(32)
    }

    private fun aad(inbox: ByteArray, slot: Int): ByteArray =
        SyncProtocol.concat(AAD_LABEL, inbox, byteArrayOf(slot.toByte()))

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun seal(pairKey: ByteArray, inbox: ByteArray, slot: Int, l: Letter, random: SecureRandom): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(VERSION)
        b.write(l.kind.toInt())
        for (i in 56 downTo 0 step 8) b.write((l.seq ushr i).toInt())
        for (i in 56 downTo 0 step 8) b.write((l.at ushr i).toInt())
        writeShort(b, l.from)
        writeShort(b, l.to)
        val body = deflate(l.payload.toByteArray(StandardCharsets.UTF_8))
        b.write(body, 0, body.size)
        val key = mailKey(pairKey)
        return try {
            SyncCrypto.encrypt(key, b.toByteArray(), aad(inbox, slot), random)
        } finally {
            SyncCrypto.wipe(key)
        }
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun open(pairKey: ByteArray, inbox: ByteArray, slot: Int, blob: ByteArray): Letter {
        val key = mailKey(pairKey)
        val plain = try {
            SyncCrypto.decrypt(key, blob, aad(inbox, slot))
        } finally {
            SyncCrypto.wipe(key)
        }
        try {
            val input = ByteArrayInputStream(plain)
            if (input.read() != VERSION) throw GeneralSecurityException("unknown letter")
            val kind = input.read()
            val seq = readLong(input)
            val at = readLong(input)
            val from = readShort(input)
            val to = readShort(input)
            val rest = ByteArray(input.available())
            if (rest.isNotEmpty() && input.read(rest, 0, rest.size) != rest.size) {
                throw IOException("short")
            }
            return Letter(kind.toByte(), seq, at, from, to, String(inflate(rest), StandardCharsets.UTF_8))
        } catch (_: IOException) {
            throw GeneralSecurityException("damaged letter")
        }
    }

    @Throws(IOException::class)
    private fun readLong(input: ByteArrayInputStream): Long {
        var v = 0L
        for (i in 0 until 8) {
            val c = input.read()
            if (c < 0) throw IOException("short")
            v = (v shl 8) or c.toLong()
        }
        return v
    }

    private fun writeShort(b: ByteArrayOutputStream, s: String?) {
        val x = s?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
        if (x.size > 255) throw IllegalArgumentException("too long")
        b.write(x.size)
        b.write(x, 0, x.size)
    }

    @Throws(IOException::class)
    private fun readShort(input: ByteArrayInputStream): String {
        val n = input.read()
        if (n < 0 || input.available() < n) throw IOException("short")
        val x = ByteArray(n)
        if (n > 0 && input.read(x, 0, n) != n) throw IOException("short")
        return String(x, StandardCharsets.UTF_8)
    }

    @JvmStatic
    fun deflate(data: ByteArray): ByteArray {
        if (data.isEmpty()) return data
        val d = Deflater(Deflater.BEST_COMPRESSION)
        return try {
            d.setInput(data)
            d.finish()
            val out = ByteArrayOutputStream(maxOf(64, data.size / 4))
            val buf = ByteArray(16 shl 10)
            while (!d.finished()) {
                val n = d.deflate(buf)
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            d.end()
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun inflate(data: ByteArray): ByteArray {
        if (data.isEmpty()) return data
        val f = Inflater()
        return try {
            f.setInput(data)
            val out = ByteArrayOutputStream(data.size * 4)
            val buf = ByteArray(16 shl 10)
            while (!f.finished()) {
                val n = f.inflate(buf)
                if (n == 0 && (f.needsInput() || f.needsDictionary())) throw IOException("short")
                out.write(buf, 0, n)
                if (out.size() > MAX_PLAIN) throw IOException("too big")
            }
            out.toByteArray()
        } catch (_: DataFormatException) {
            throw IOException("damaged")
        } finally {
            f.end()
        }
    }
}
