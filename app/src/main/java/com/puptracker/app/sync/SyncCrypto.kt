package com.puptracker.app.sync

import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptography for local Wi-Fi pairing and sync. Plain JVM Kotlin so it is unit tested on the JVM.
 *
 * - Pairing code: 12 characters from a 32-symbol alphabet (60 bits), single use, short lived.
 * - Pairing key: PBKDF2-HMAC-SHA256(code, host nonce, 120 000 iterations).
 * - Messages: AES-256-GCM with a random 96-bit IV and the handshake nonce as associated data.
 * - After pairing, both phones share a random 256-bit key that never leaves them.
 */
object SyncCrypto {
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 16
    const val IV_BYTES = 12
    const val TAG_BITS = 128
    const val PBKDF2_ITERATIONS = 120_000
    const val CODE_LENGTH = 12
    /** No 0/O or 1/I to avoid misreading. */
    const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    @JvmStatic
    fun newPairingCode(random: SecureRandom): String {
        val sb = StringBuilder(CODE_LENGTH)
        for (i in 0 until CODE_LENGTH) {
            sb.append(CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)])
        }
        return sb.toString()
    }

    /** "abcd-efgh-jklm" -> "ABCDEFGHJKLM", or null if it is not a well-formed code. */
    @JvmStatic
    fun normalizeCode(input: String?): String? {
        if (input == null) return null
        val sb = StringBuilder()
        for (c in input.uppercase(Locale.ROOT)) {
            if (c == '-' || c == ' ') continue
            if (CODE_ALPHABET.indexOf(c) < 0) return null
            sb.append(c)
        }
        return if (sb.length == CODE_LENGTH) sb.toString() else null
    }

    @JvmStatic
    fun formatCode(code: String): String {
        return if (code.length >= 12) {
            "${code.substring(0, 4)}-${code.substring(4, 8)}-${code.substring(8)}"
        } else {
            code
        }
    }

    @JvmStatic
    fun randomBytes(random: SecureRandom, n: Int): ByteArray {
        val b = ByteArray(n)
        random.nextBytes(b)
        return b
    }

    /** PBKDF2-HMAC-SHA256 producing a 256-bit key. */
    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun deriveKey(code: String, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(code.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        val initial = ByteArray(salt.size + 4)
        System.arraycopy(salt, 0, initial, 0, salt.size)
        initial[salt.size + 3] = 1 // block index 1 (one 32-byte block)
        var u = mac.doFinal(initial)
        val out = u.clone()
        for (i in 1 until iterations) {
            u = mac.doFinal(u)
            for (j in out.indices) {
                out[j] = (out[j].toInt() xor u[j].toInt()).toByte()
            }
        }
        return out
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun encrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray, random: SecureRandom): ByteArray {
        val iv = randomBytes(random, IV_BYTES)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        c.updateAAD(aad)
        val ct = c.doFinal(plaintext)
        val out = ByteArray(IV_BYTES + ct.size)
        System.arraycopy(iv, 0, out, 0, IV_BYTES)
        System.arraycopy(ct, 0, out, IV_BYTES, ct.size)
        return out
    }

    /** Throws if the key is wrong or anything was tampered with. */
    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun decrypt(key: ByteArray, blob: ByteArray?, aad: ByteArray): ByteArray {
        if (blob == null || blob.size < IV_BYTES + TAG_BITS / 8) {
            throw GeneralSecurityException("short message")
        }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
        c.updateAAD(aad)
        return c.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
    }

    /** Short, non-reversible label used to find the partner on the network without revealing anything. */
    @JvmStatic
    fun fingerprint(key: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("puptracker-discovery-v1".toByteArray(StandardCharsets.UTF_8))
        val d = md.digest(key)
        val sb = StringBuilder(12)
        for (i in 0 until 6) {
            sb.append(String.format(Locale.ROOT, "%02x", d[i].toInt() and 0xff))
        }
        return sb.toString()
    }

    @JvmStatic
    fun wipe(b: ByteArray?) {
        b?.fill(0)
    }
}
