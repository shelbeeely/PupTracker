package com.puptracker.app.sync

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyAgreement

/**
 * Pairing two phones that are far apart or nearby via ECDH + 6-digit SAS verification.
 */
object RemotePair {
    const val INVITE_PREFIX = "PUPI1."
    const val REPLY_PREFIX = "PUPR1."
    const val INVITE_TTL_MS = 15 * 60 * 1000L
    const val CONFIRM_TIMEOUT_MS = 3 * 60 * 1000
    const val KEEPALIVE_FLAG = "\"pairKeepalive\":1"
    @Volatile
    var keepaliveMs: Long = 20_000L
    private const val ANSWER_NO: Byte = 0
    private const val ANSWER_YES: Byte = 1
    private const val STILL_HERE: Byte = 2
    const val MAX_ATTEMPTS = 3
    const val MAX_WRONG_KNOCKS = 5
    const val NEARBY_PREFIX = "pupnew-"
    private const val NEARBY_INFO = "PUPA1\n"

    val JOIN_LABEL: ByteArray = "PUPJ1".toByteArray(StandardCharsets.US_ASCII)
    val JOIN_OK_LABEL: ByteArray = "PUPJ2".toByteArray(StandardCharsets.US_ASCII)
    private val REPLY_LABEL = "PUPR1".toByteArray(StandardCharsets.US_ASCII)
    private val COMMIT_LABEL = "PUPC-COMMIT".toByteArray(StandardCharsets.US_ASCII)
    private val TRANSCRIPT_LABEL = "PUPPAIR1".toByteArray(StandardCharsets.US_ASCII)
    private val AAD_JOINER = "PUPP-J".toByteArray(StandardCharsets.US_ASCII)
    private val AAD_HOST = "PUPP-H".toByteArray(StandardCharsets.US_ASCII)
    private val AAD_JOINER_OK = "PUPP-JOK2".toByteArray(StandardCharsets.US_ASCII)
    private val AAD_HOST_OK = "PUPP-HOK2".toByteArray(StandardCharsets.US_ASCII)
    private const val ID_BYTES = 8
    private const val SECRET_BYTES = 16
    private const val MAX_KEY_BYTES = 256
    private const val MAX_INFO_BYTES = 8192

    class Invite(
        val id: ByteArray,
        val secret: ByteArray,
        val expiresAt: Long,
        val info: String
    ) {
        fun expired(now: Long): Boolean = now > expiresAt
        fun sameAs(o: Invite?): Boolean = o != null && id.contentEquals(o.id)

        companion object {
            @JvmStatic
            fun create(info: String, now: Long, random: SecureRandom): Invite =
                Invite(SyncCrypto.randomBytes(random, ID_BYTES), SyncCrypto.randomBytes(random, SECRET_BYTES), now + INVITE_TTL_MS, info)
        }
    }

    @JvmStatic
    fun encodeInvite(inv: Invite): String {
        val info = inv.info.toByteArray(StandardCharsets.UTF_8)
        val exp = ByteArray(8)
        for (i in 0 until 8) exp[i] = (inv.expiresAt ushr (56 - 8 * i)).toByte()
        return INVITE_PREFIX + RemoteLink.b64(SyncProtocol.concat(inv.id, inv.secret, exp, info))
    }

    @JvmStatic
    fun decodeInvite(text: String?): Invite? {
        val b = codeBytes(text, INVITE_PREFIX) ?: return null
        if (b.size < ID_BYTES + SECRET_BYTES + 8 + 6 || b.size > ID_BYTES + SECRET_BYTES + 8 + 2000) return null
        var exp = 0L
        for (i in 0 until 8) exp = (exp shl 8) or (b[ID_BYTES + SECRET_BYTES + i].toLong() and 0xffL)
        val info = String(b, ID_BYTES + SECRET_BYTES + 8, b.size - ID_BYTES - SECRET_BYTES - 8, StandardCharsets.UTF_8)
        if (!info.startsWith(NEARBY_INFO)) return null
        return Invite(b.copyOf(ID_BYTES), b.copyOfRange(ID_BYTES, ID_BYTES + SECRET_BYTES), exp, info)
    }

    @JvmStatic
    fun nearbyInvite(now: Long, random: SecureRandom): Invite =
        Invite(SyncCrypto.randomBytes(random, ID_BYTES), SyncCrypto.randomBytes(random, SECRET_BYTES), now + INVITE_TTL_MS, NEARBY_INFO)

    @JvmStatic
    fun encodeNearby(inv: Invite): String {
        val exp = ByteArray(8)
        for (i in 0 until 8) exp[i] = (inv.expiresAt ushr (56 - 8 * i)).toByte()
        return RemoteLink.b64(SyncProtocol.concat(inv.id, inv.secret, exp))
    }

    @JvmStatic
    fun decodeNearby(text: String?): Invite? {
        val b = if (text == null) null else RemoteLink.unb64(text.trim())
        if (b == null || b.size != ID_BYTES + SECRET_BYTES + 8) return null
        var exp = 0L
        for (i in 0 until 8) exp = (exp shl 8) or (b[ID_BYTES + SECRET_BYTES + i].toLong() and 0xffL)
        return Invite(b.copyOf(ID_BYTES), b.copyOfRange(ID_BYTES, ID_BYTES + SECRET_BYTES), exp, NEARBY_INFO)
    }

    @JvmStatic
    fun nearbyServiceName(inv: Invite): String = NEARBY_PREFIX + RemoteLink.hex(inv.id)

    @JvmStatic
    fun isNearby(inv: Invite?): Boolean = inv != null && inv.info == NEARBY_INFO

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun encodeReply(inv: Invite, myInfo: String): String {
        val info = myInfo.toByteArray(StandardCharsets.UTF_8)
        val mac = RemoteLink.hmac(inv.secret, REPLY_LABEL, inv.id, info).copyOf(16)
        return REPLY_PREFIX + RemoteLink.b64(SyncProtocol.concat(inv.id, mac, info))
    }

    @JvmStatic
    fun decodeReply(inv: Invite?, text: String?): String? {
        val b = codeBytes(text, REPLY_PREFIX)
        if (inv == null || b == null || b.size < ID_BYTES + 16 + 6 || b.size > ID_BYTES + 16 + 2000) return null
        if (!MessageDigest.isEqual(b.copyOf(ID_BYTES), inv.id)) return null
        val info = b.copyOfRange(ID_BYTES + 16, b.size)
        try {
            val want = RemoteLink.hmac(inv.secret, REPLY_LABEL, inv.id, info).copyOf(16)
            if (!MessageDigest.isEqual(want, b.copyOfRange(ID_BYTES, ID_BYTES + 16))) return null
        } catch (_: GeneralSecurityException) {
            return null
        }
        val s = String(info, StandardCharsets.UTF_8)
        return if (s.startsWith(NEARBY_INFO)) s else null
    }

    private fun codeBytes(text: String?, prefix: String): ByteArray? {
        if (text == null) return null
        val at = text.indexOf(prefix)
        if (at < 0) return null
        val start = at + prefix.length
        var end = start
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        while (end < text.length && alphabet.indexOf(text[end]) >= 0) end++
        return RemoteLink.unb64(text.substring(start, end))
    }

    interface Confirm {
        @Throws(Exception::class)
        fun confirm(number: String, peerInfo: String): Boolean
        fun peerStopped() {}
        fun beforeNumber() {}
    }

    class Result(val key: ByteArray, val peerInfo: String)

    class NotConfirmed(message: String, val byPartner: Boolean) : IOException(message)

    class Keys(val pair: ByteArray, val msg: ByteArray, val number: String)

    @Throws(GeneralSecurityException::class)
    fun newKeyPair(): KeyPair {
        val g = KeyPairGenerator.getInstance("EC")
        g.initialize(ECGenParameterSpec("secp256r1"))
        return g.generateKeyPair()
    }

    @Throws(GeneralSecurityException::class)
    fun agree(mine: KeyPair, theirEncoded: ByteArray?): ByteArray {
        if (theirEncoded == null || theirEncoded.size < 60 || theirEncoded.size > MAX_KEY_BYTES) {
            throw GeneralSecurityException("bad key")
        }
        val theirs = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirEncoded))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(mine.private)
        ka.doPhase(theirs, true)
        return ka.generateSecret()
    }

    @Throws(GeneralSecurityException::class)
    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) md.update(p)
        return md.digest()
    }

    private fun len(b: ByteArray): ByteArray = byteArrayOf((b.size shr 8).toByte(), b.size.toByte())

    @Throws(GeneralSecurityException::class)
    fun derive(inv: Invite, z: ByteArray, hostKey: ByteArray, joinerKey: ByteArray): Keys {
        val transcript = sha256(TRANSCRIPT_LABEL, inv.id, len(hostKey), hostKey, len(joinerKey), joinerKey)
        val prk = RemoteLink.hmac(SyncProtocol.concat(inv.secret, inv.id), z, transcript)
        val pair = RemoteLink.hmac(prk, "pair key".toByteArray(StandardCharsets.US_ASCII))
        val msg = RemoteLink.hmac(prk, "message key".toByteArray(StandardCharsets.US_ASCII))
        val s = RemoteLink.hmac(prk, "check number".toByteArray(StandardCharsets.US_ASCII))
        val v = (((s[0].toLong() and 0xffL) shl 24) or
            ((s[1].toLong() and 0xffL) shl 16) or
            ((s[2].toLong() and 0xffL) shl 8) or
            (s[3].toLong() and 0xffL)) % 1_000_000L
        val number = String.format(Locale.ROOT, "%03d %03d", v / 1000, v % 1000)
        SyncCrypto.wipe(prk)
        SyncCrypto.wipe(z)
        return Keys(pair, msg, number)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun join(
        input: InputStream,
        out: OutputStream,
        inv: Invite,
        myInfo: String,
        confirm: Confirm,
        random: SecureRandom
    ): Result {
        val kp = newKeyPair()
        val mine = kp.public.encoded
        SyncProtocol.writeFrame(out, sha256(COMMIT_LABEL, mine))
        val hostKey = RemoteLink.readSmall(input, MAX_KEY_BYTES)
        SyncProtocol.writeFrame(out, mine)
        val k = derive(inv, agree(kp, hostKey), hostKey, mine)
        return try {
            SyncProtocol.writeFrame(out, SyncCrypto.encrypt(k.msg, myInfo.toByteArray(StandardCharsets.UTF_8), AAD_JOINER, random))
            val peer = String(SyncCrypto.decrypt(k.msg, RemoteLink.readSmall(input, MAX_INFO_BYTES), AAD_HOST), StandardCharsets.UTF_8)
            decide(input, out, k, peer, confirm, AAD_JOINER_OK, AAD_HOST_OK, random, myInfo.contains(KEEPALIVE_FLAG) && peer.contains(KEEPALIVE_FLAG))
            Result(k.pair, peer)
        } finally {
            SyncCrypto.wipe(k.msg)
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun host(
        input: InputStream,
        out: OutputStream,
        inv: Invite,
        myInfo: String,
        confirm: Confirm,
        random: SecureRandom
    ): Result {
        val commit = RemoteLink.readExact(input, 32)
        val kp = newKeyPair()
        val mine = kp.public.encoded
        SyncProtocol.writeFrame(out, mine)
        val joinerKey = RemoteLink.readSmall(input, MAX_KEY_BYTES)
        if (!MessageDigest.isEqual(commit, sha256(COMMIT_LABEL, joinerKey))) {
            throw SyncProtocol.ProtocolException("key doesn't match its commitment")
        }
        val k = derive(inv, agree(kp, joinerKey), mine, joinerKey)
        return try {
            val peer = String(SyncCrypto.decrypt(k.msg, RemoteLink.readSmall(input, MAX_INFO_BYTES), AAD_JOINER), StandardCharsets.UTF_8)
            SyncProtocol.writeFrame(out, SyncCrypto.encrypt(k.msg, myInfo.toByteArray(StandardCharsets.UTF_8), AAD_HOST, random))
            decide(input, out, k, peer, confirm, AAD_HOST_OK, AAD_JOINER_OK, random, myInfo.contains(KEEPALIVE_FLAG) && peer.contains(KEEPALIVE_FLAG))
            Result(k.pair, peer)
        } finally {
            SyncCrypto.wipe(k.msg)
        }
    }

    @Throws(Exception::class)
    private fun decide(
        input: InputStream,
        out: OutputStream,
        k: Keys,
        peer: String,
        confirm: Confirm,
        myAad: ByteArray,
        theirAad: ByteArray,
        random: SecureRandom,
        keepalive: Boolean
    ) {
        confirm.beforeNumber()
        val msgKey = k.msg.clone()
        val theirs = AtomicReference<Any>()
        val got = CountDownLatch(1)
        Thread({
            var yes = false
            try {
                while (true) {
                    val b = SyncCrypto.decrypt(msgKey, RemoteLink.readSmall(input, 64), theirAad)
                    if (keepalive && b.size == 1 && b[0] == STILL_HERE) continue
                    yes = b.size == 1 && b[0] == ANSWER_YES
                    theirs.set(yes)
                    break
                }
            } catch (e: Exception) {
                theirs.set(e)
            } finally {
                SyncCrypto.wipe(msgKey)
                got.countDown()
            }
            if (!yes) confirm.peerStopped()
        }, "pup-pair-answer").apply { isDaemon = true; start() }

        val sending = Any()
        var answered = false
        var pinger: Thread? = null
        if (keepalive) {
            val pingKey = k.msg.clone()
            pinger = Thread({
                try {
                    while (true) {
                        Thread.sleep(keepaliveMs)
                        synchronized(sending) {
                            if (answered) return@Thread
                            SyncProtocol.writeFrame(out, SyncCrypto.encrypt(pingKey, byteArrayOf(STILL_HERE), myAad, random))
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    SyncCrypto.wipe(pingKey)
                }
            }, "pup-pair-still-here").apply { isDaemon = true; start() }
        }

        val yes = try {
            confirm.confirm(k.number, peer)
        } finally {
            synchronized(sending) { answered = true }
            pinger?.interrupt()
        }
        val mine = SyncCrypto.encrypt(k.msg, byteArrayOf(if (yes) ANSWER_YES else ANSWER_NO), myAad, random)
        var sendFailed: IOException? = null
        synchronized(sending) {
            try {
                SyncProtocol.writeFrame(out, mine)
            } catch (e: IOException) {
                sendFailed = e
            }
        }
        if (!yes) {
            val t = theirs.get()
            throw NotConfirmed("not confirmed", t == false || t is Exception)
        }
        if (!got.await(CONFIRM_TIMEOUT_MS + 30_000L, TimeUnit.MILLISECONDS)) {
            throw IOException("no answer from the other phone")
        }
        val t = theirs.get()
        if (t == false) throw NotConfirmed("not confirmed on the other phone", true)
        if (sendFailed != null) throw sendFailed!!
        if (t is Exception) throw t
    }
}
