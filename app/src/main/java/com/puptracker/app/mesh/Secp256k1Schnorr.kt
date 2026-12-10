package com.puptracker.app.mesh

import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Pure-Kotlin dependency-free BIP-340 Schnorr over secp256k1 + canonical Nostr NIP-01 event signing.
 *
 * Used strictly as an ephemeral transport envelope for zero-knowledge encrypted PupTracker payloads
 * when sent through public decentralized Nostr relays (`wss://:443`).
 */
object Secp256k1Schnorr {
    val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
    val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
    private val G_X = BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16)
    private val G_Y = BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16)
    private val THREE = BigInteger.valueOf(3)
    private val SEVEN = BigInteger.valueOf(7)
    private val SQRT_EXP = P.add(BigInteger.ONE).shiftRight(2)

    data class EcPoint(val x: BigInteger, val y: BigInteger)
    data class EphemeralKeyPair(val privKey32: ByteArray, val pubKeyX32: ByteArray)

    private val G = EcPoint(G_X, G_Y)

    fun generateKeyPair(random: SecureRandom = SecureRandom()): EphemeralKeyPair {
        while (true) {
            val priv = ByteArray(32)
            random.nextBytes(priv)
            val d = BigInteger(1, priv)
            if (d > BigInteger.ZERO && d < N) {
                val pub = mul(G, d) ?: continue
                return EphemeralKeyPair(priv, to32Bytes(pub.x))
            }
        }
    }

    fun pubKeyFromPrivate(priv32: ByteArray): ByteArray? {
        if (priv32.size != 32) return null
        val d = BigInteger(1, priv32)
        if (d <= BigInteger.ZERO || d >= N) return null
        val pub = mul(G, d) ?: return null
        return to32Bytes(pub.x)
    }

    fun signBip340(priv32: ByteArray, msg32: ByteArray, auxRand32: ByteArray): ByteArray {
        require(priv32.size == 32) { "Private key must be 32 bytes" }
        require(msg32.size == 32) { "Message hash must be 32 bytes" }
        require(auxRand32.size == 32) { "Aux randomness must be 32 bytes" }

        val dPrime = BigInteger(1, priv32)
        require(dPrime > BigInteger.ZERO && dPrime < N) { "Private key out of range" }
        val p = mul(G, dPrime) ?: throw IllegalStateException("Point at infinity")
        val d = if (!p.y.testBit(0)) dPrime else N.subtract(dPrime)

        val t = xor32(to32Bytes(d), taggedHash("BIP0340/aux", auxRand32))
        val pBytes = to32Bytes(p.x)
        val rand = taggedHash("BIP0340/nonce", concat(t, pBytes, msg32))
        val kPrime = BigInteger(1, rand).mod(N)
        require(kPrime != BigInteger.ZERO) { "Invalid ephemeral nonce" }

        val r = mul(G, kPrime) ?: throw IllegalStateException("Nonce point at infinity")
        val k = if (!r.y.testBit(0)) kPrime else N.subtract(kPrime)
        val rBytes = to32Bytes(r.x)
        val e = BigInteger(1, taggedHash("BIP0340/challenge", concat(rBytes, pBytes, msg32))).mod(N)
        val s = k.add(e.multiply(d)).mod(N)
        return concat(rBytes, to32Bytes(s))
    }

    fun verifyBip340(pubX32: ByteArray, msg32: ByteArray, sig64: ByteArray): Boolean {
        if (pubX32.size != 32 || msg32.size != 32 || sig64.size != 64) return false
        val p = liftX(BigInteger(1, pubX32)) ?: return false
        val rBytes = sig64.copyOfRange(0, 32)
        val r = BigInteger(1, rBytes)
        val s = BigInteger(1, sig64.copyOfRange(32, 64))
        if (r >= P || s >= N) return false

        val e = BigInteger(1, taggedHash("BIP0340/challenge", concat(rBytes, pubX32, msg32))).mod(N)
        val sG = mul(G, s)
        val negE = if (e == BigInteger.ZERO) BigInteger.ZERO else N.subtract(e)
        val negEP = mul(p, negE)
        val rPoint = add(sG, negEP) ?: return false
        if (rPoint.y.testBit(0)) return false
        return rPoint.x == r
    }

    fun serializeTagsJson(tags: List<List<String>>): String = buildString {
        append('[')
        tags.forEachIndexed { idx, tag ->
            if (idx > 0) append(',')
            append('[')
            tag.forEachIndexed { tIdx, item ->
                if (tIdx > 0) append(',')
                append('"').append(escapeJsonString(item)).append('"')
            }
            append(']')
        }
        append(']')
    }

    fun computeEventIdBytes(
        pubHex: String,
        createdAtSec: Long,
        kind: Int,
        tags: List<List<String>>,
        content: String
    ): ByteArray {
        val tagsJson = serializeTagsJson(tags)
        val contentEscaped = "\"${escapeJsonString(content)}\""
        val canonical = "[0,\"$pubHex\",$createdAtSec,$kind,$tagsJson,$contentEscaped]"
        return sha256(canonical.toByteArray(StandardCharsets.UTF_8))
    }

    /**
     * Builds and BIP-340 signs a canonical NIP-01 Nostr JSON event without escaping forward slashes.
     */
    fun buildSignedNostrEventJson(
        kind: Int,
        tags: List<List<String>>,
        content: String,
        createdAtSec: Long,
        keyPair: EphemeralKeyPair,
        random: SecureRandom = SecureRandom()
    ): Pair<String, String> {
        val pubHex = toHex(keyPair.pubKeyX32)
        val tagsJson = serializeTagsJson(tags)
        val contentEscaped = "\"${escapeJsonString(content)}\""
        val idBytes = computeEventIdBytes(pubHex, createdAtSec, kind, tags, content)
        val idHex = toHex(idBytes)
        val aux = ByteArray(32).also { random.nextBytes(it) }
        val sigBytes = signBip340(keyPair.privKey32, idBytes, aux)
        val sigHex = toHex(sigBytes)

        val eventJson = buildString {
            append('{')
            append("\"id\":\"").append(idHex).append("\",")
            append("\"pubkey\":\"").append(pubHex).append("\",")
            append("\"created_at\":").append(createdAtSec).append(',')
            append("\"kind\":").append(kind).append(',')
            append("\"tags\":").append(tagsJson).append(',')
            append("\"content\":").append(contentEscaped).append(',')
            append("\"sig\":\"").append(sigHex).append('"')
            append('}')
        }
        return idHex to eventJson
    }

    internal fun escapeJsonString(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    fun taggedHash(tag: String, msg: ByteArray): ByteArray {
        val tagHash = sha256(tag.toByteArray(StandardCharsets.UTF_8))
        val md = MessageDigest.getInstance("SHA-256")
        md.update(tagHash)
        md.update(tagHash)
        md.update(msg)
        return md.digest()
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun fromHex(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length % 2 != 0) return null
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun liftX(x: BigInteger): EcPoint? {
        if (x < BigInteger.ZERO || x >= P) return null
        val c = x.modPow(THREE, P).add(SEVEN).mod(P)
        val y = c.modPow(SQRT_EXP, P)
        if (y.multiply(y).mod(P) != c) return null
        val evenY = if (!y.testBit(0)) y else P.subtract(y)
        return EcPoint(x, evenY)
    }

    private fun add(p1: EcPoint?, p2: EcPoint?): EcPoint? {
        if (p1 == null) return p2
        if (p2 == null) return p1
        if (p1.x == p2.x) {
            return if (p1.y != p2.y || p1.y == BigInteger.ZERO) null else doublePoint(p1)
        }
        val slope = p2.y.subtract(p1.y).multiply(p2.x.subtract(p1.x).modInverse(P)).mod(P)
        val x3 = slope.multiply(slope).subtract(p1.x).subtract(p2.x).mod(P)
        val y3 = slope.multiply(p1.x.subtract(x3)).subtract(p1.y).mod(P)
        return EcPoint(x3, y3)
    }

    private fun doublePoint(p: EcPoint): EcPoint? {
        if (p.y == BigInteger.ZERO) return null
        val slope = p.x.multiply(p.x).multiply(THREE).multiply(p.y.shiftLeft(1).modInverse(P)).mod(P)
        val x3 = slope.multiply(slope).subtract(p.x.shiftLeft(1)).mod(P)
        val y3 = slope.multiply(p.x.subtract(x3)).subtract(p.y).mod(P)
        return EcPoint(x3, y3)
    }

    private fun mul(p: EcPoint, scalar: BigInteger): EcPoint? {
        if (scalar == BigInteger.ZERO) return null
        var res: EcPoint? = null
        var addend: EcPoint? = p
        val bits = scalar.bitLength()
        for (i in 0 until bits) {
            if (scalar.testBit(i)) {
                res = add(res, addend)
            }
            addend = addend?.let { doublePoint(it) }
        }
        return res
    }

    private fun to32Bytes(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        val out = ByteArray(32)
        if (raw.size >= 32) {
            System.arraycopy(raw, raw.size - 32, out, 0, 32)
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.size, raw.size)
        }
        return out
    }

    private fun xor32(a: ByteArray, b: ByteArray): ByteArray {
        val out = ByteArray(32)
        for (i in 0 until 32) out[i] = (a[i].toInt() xor b[i].toInt()).toByte()
        return out
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var off = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, off, p.size)
            off += p.size
        }
        return out
    }
}
