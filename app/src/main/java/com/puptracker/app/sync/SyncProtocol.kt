package com.puptracker.app.sync

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.SecureRandom

/**
 * Wire protocol between two paired phones on the same network.
 *
 * host  -> client : HELLO   = "PUP1" | nonce(16)
 * client -> host  : REQUEST = type('P' | 'S' | 'M' | 'A') | AES-GCM(key, body, aad = "PUP1" | type | nonce)
 * host  -> client : REPLY   = type | AES-GCM(key, body, aad = "PUP1R" | type | nonce)
 */
object SyncProtocol {
    @JvmField
    val MAGIC: ByteArray = "PUP1".toByteArray(StandardCharsets.US_ASCII)
    const val TYPE_PAIR: Byte = 'P'.code.toByte()
    const val TYPE_SYNC: Byte = 'S'.code.toByte()
    const val TYPE_MEDIA: Byte = 'M'.code.toByte()
    const val TYPE_ADDR: Byte = 'A'.code.toByte()
    const val TYPE_KNOCK: Byte = 'K'.code.toByte()
    const val TYPE_INVITE: Byte = 'J'.code.toByte()
    const val MAX_FRAME = 16 * 1024 * 1024

    interface Host {
        fun pairingCode(): String?
        fun sharedKey(): ByteArray?
        fun sharedKeys(): Array<ByteArray?> {
            val k = sharedKey()
            return if (k == null) emptyArray() else arrayOf(k)
        }
        fun usePeer(index: Int) {}
        fun onPairingFailure()
        @Throws(Exception::class)
        fun onPaired(key: ByteArray, clientInfoJson: String): String
        @Throws(Exception::class)
        fun onSync(payloadJson: String): String
        fun onMedia(id: String): ByteArray?
        fun onKnock(frame: ByteArray): Boolean = false
        fun onInviteKnock(frame: ByteArray): Boolean = false
        @Throws(Exception::class)
        fun onAddresses(info: String): String {
            throw ProtocolException("unknown request")
        }
    }

    class PairResult(val key: ByteArray, val hostInfoJson: String)

    class ProtocolException(message: String) : IOException(message)

    // ----------------------------------------------------------------- framing

    @JvmStatic
    @Throws(IOException::class)
    fun writeFrame(out: OutputStream, data: ByteArray) {
        if (data.size > MAX_FRAME) throw ProtocolException("frame too large")
        val d = DataOutputStream(out)
        d.writeInt(data.size)
        d.write(data)
        d.flush()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readFrame(input: InputStream): ByteArray {
        val d = DataInputStream(input)
        val len = try {
            d.readInt()
        } catch (_: EOFException) {
            throw ProtocolException("connection closed")
        }
        if (len < 0 || len > MAX_FRAME) throw ProtocolException("bad frame length")
        val b = ByteArray(len)
        d.readFully(b)
        return b
    }

    @JvmStatic
    fun concat(vararg parts: ByteArray): ByteArray {
        var total = 0
        for (p in parts) total += p.size
        val out = ByteArray(total)
        var offset = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, offset, p.size)
            offset += p.size
        }
        return out
    }

    @JvmStatic
    fun requestAad(type: Byte, nonce: ByteArray): ByteArray = concat(MAGIC, byteArrayOf(type), nonce)

    @JvmStatic
    fun replyAad(type: Byte, nonce: ByteArray): ByteArray = concat(MAGIC, byteArrayOf('R'.code.toByte(), type), nonce)

    private fun typed(type: Byte, blob: ByteArray): ByteArray = concat(byteArrayOf(type), blob)

    // ----------------------------------------------------------------- host side

    @JvmStatic
    @Throws(Exception::class)
    fun serve(
        input: InputStream,
        out: OutputStream,
        host: Host,
        random: SecureRandom,
        pbkdf2Iterations: Int
    ): Boolean {
        val nonce = SyncCrypto.randomBytes(random, SyncCrypto.NONCE_BYTES)
        writeFrame(out, concat(MAGIC, nonce))
        val req = readFrame(input)
        if (req.isEmpty()) throw ProtocolException("empty request")
        val type = req[0]
        val blob = req.copyOfRange(1, req.size)

        when (type) {
            TYPE_PAIR -> {
                val code = host.pairingCode() ?: throw ProtocolException("not pairing")
                val pairKey = SyncCrypto.deriveKey(code, nonce, pbkdf2Iterations)
                val info = try {
                    SyncCrypto.decrypt(pairKey, blob, requestAad(type, nonce))
                } catch (_: GeneralSecurityException) {
                    host.onPairingFailure()
                    throw ProtocolException("wrong code")
                }
                val shared = SyncCrypto.randomBytes(random, SyncCrypto.KEY_BYTES)
                val hostInfo = host.onPaired(shared.clone(), String(info, StandardCharsets.UTF_8))
                val body = concat(shared, hostInfo.toByteArray(StandardCharsets.UTF_8))
                writeFrame(out, typed(type, SyncCrypto.encrypt(pairKey, body, replyAad(type, nonce), random)))
                SyncCrypto.wipe(shared)
                SyncCrypto.wipe(pairKey)
            }
            TYPE_SYNC -> {
                val opened = open(host, blob, requestAad(type, nonce))
                val key = opened.first
                val payload = opened.second
                val reply = host.onSync(String(payload, StandardCharsets.UTF_8))
                writeFrame(out, typed(type, SyncCrypto.encrypt(key, reply.toByteArray(StandardCharsets.UTF_8), replyAad(type, nonce), random)))
            }
            TYPE_MEDIA -> {
                val opened = open(host, blob, requestAad(type, nonce))
                val key = opened.first
                val id = String(opened.second, StandardCharsets.UTF_8)
                if (!ProofFiles.validId(id)) throw ProtocolException("bad media id")
                var data = host.onMedia(id)
                if (data == null || data.size > MAX_FRAME - 64) data = ByteArray(0)
                writeFrame(out, typed(type, SyncCrypto.encrypt(key, data, replyAad(type, nonce), random)))
            }
            TYPE_ADDR -> {
                val opened = open(host, blob, requestAad(type, nonce))
                val key = opened.first
                val info = String(opened.second, StandardCharsets.UTF_8)
                val mine = host.onAddresses(info)
                writeFrame(out, typed(type, SyncCrypto.encrypt(key, mine.toByteArray(StandardCharsets.UTF_8), replyAad(type, nonce), random)))
            }
            TYPE_KNOCK -> {
                if (host.onKnock(req)) return true
                throw ProtocolException("bad knock")
            }
            TYPE_INVITE -> {
                if (host.onInviteKnock(req)) return true
                throw ProtocolException("bad invite")
            }
            else -> throw ProtocolException("unknown request")
        }
        return false
    }

    @Throws(ProtocolException::class)
    private fun open(host: Host, blob: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> {
        val keys = host.sharedKeys()
        if (keys.isEmpty()) throw ProtocolException("not paired")
        for (i in keys.indices) {
            val k = keys[i] ?: continue
            try {
                val plain = SyncCrypto.decrypt(k, blob, aad)
                host.usePeer(i)
                return Pair(k, plain)
            } catch (_: GeneralSecurityException) {
                // not this partner
            }
        }
        throw ProtocolException("not from a partner")
    }

    // ----------------------------------------------------------------- client side

    @Throws(IOException::class)
    private fun readHello(input: InputStream): ByteArray {
        val hello = readFrame(input)
        if (hello.size != MAGIC.size + SyncCrypto.NONCE_BYTES || !hello.copyOf(MAGIC.size).contentEquals(MAGIC)) {
            throw ProtocolException("not a Pup Tracker device")
        }
        return hello.copyOfRange(MAGIC.size, hello.size)
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    private fun readReply(input: InputStream, type: Byte, key: ByteArray, nonce: ByteArray): ByteArray {
        val rep = readFrame(input)
        if (rep.isEmpty() || rep[0] != type) throw ProtocolException("unexpected reply")
        return SyncCrypto.decrypt(key, rep.copyOfRange(1, rep.size), replyAad(type, nonce))
    }

    @JvmStatic
    @Throws(IOException::class, GeneralSecurityException::class)
    fun pair(
        input: InputStream,
        out: OutputStream,
        code: String,
        myInfoJson: String,
        random: SecureRandom,
        pbkdf2Iterations: Int
    ): PairResult {
        val nonce = readHello(input)
        val pairKey = SyncCrypto.deriveKey(code, nonce, pbkdf2Iterations)
        return try {
            val blob = SyncCrypto.encrypt(pairKey, myInfoJson.toByteArray(StandardCharsets.UTF_8), requestAad(TYPE_PAIR, nonce), random)
            writeFrame(out, typed(TYPE_PAIR, blob))
            val body = readReply(input, TYPE_PAIR, pairKey, nonce)
            if (body.size < SyncCrypto.KEY_BYTES) throw ProtocolException("short reply")
            val key = body.copyOf(SyncCrypto.KEY_BYTES)
            val info = String(body, SyncCrypto.KEY_BYTES, body.size - SyncCrypto.KEY_BYTES, StandardCharsets.UTF_8)
            PairResult(key, info)
        } finally {
            SyncCrypto.wipe(pairKey)
        }
    }

    @JvmStatic
    @Throws(IOException::class, GeneralSecurityException::class)
    fun sync(
        input: InputStream,
        out: OutputStream,
        key: ByteArray,
        payloadJson: String,
        random: SecureRandom
    ): String {
        val nonce = readHello(input)
        val blob = SyncCrypto.encrypt(key, payloadJson.toByteArray(StandardCharsets.UTF_8), requestAad(TYPE_SYNC, nonce), random)
        writeFrame(out, typed(TYPE_SYNC, blob))
        return String(readReply(input, TYPE_SYNC, key, nonce), StandardCharsets.UTF_8)
    }

    @JvmStatic
    @Throws(IOException::class, GeneralSecurityException::class)
    fun exchangeAddresses(
        input: InputStream,
        out: OutputStream,
        key: ByteArray,
        myInfo: String,
        random: SecureRandom
    ): String {
        val nonce = readHello(input)
        val blob = SyncCrypto.encrypt(key, myInfo.toByteArray(StandardCharsets.UTF_8), requestAad(TYPE_ADDR, nonce), random)
        writeFrame(out, typed(TYPE_ADDR, blob))
        return String(readReply(input, TYPE_ADDR, key, nonce), StandardCharsets.UTF_8)
    }

    @JvmStatic
    @Throws(IOException::class, GeneralSecurityException::class)
    fun fetchMedia(
        input: InputStream,
        out: OutputStream,
        key: ByteArray,
        id: String,
        random: SecureRandom
    ): ByteArray? {
        if (!ProofFiles.validId(id)) throw ProtocolException("bad media id")
        val nonce = readHello(input)
        val blob = SyncCrypto.encrypt(key, id.toByteArray(StandardCharsets.UTF_8), requestAad(TYPE_MEDIA, nonce), random)
        writeFrame(out, typed(TYPE_MEDIA, blob))
        val data = readReply(input, TYPE_MEDIA, key, nonce)
        return if (data.isEmpty()) null else data
    }
}
