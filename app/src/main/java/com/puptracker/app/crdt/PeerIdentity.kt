package com.puptracker.app.crdt

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic peer identity inspired by libp2p PeerId + ECDSA/ECDH P-256.
 *
 * - Generates an EC P-256 keypair once per installation.
 * - On Android, the PKCS#8 private key is wrapped with an AndroidKeyStore AES-256-GCM master key
 *   and stored inside app-private SharedPreferences (never hardcoded, preserved across app updates).
 * - Plain-JVM factories ([createEphemeral], [fromEncoded]) make unit tests fast and deterministic.
 */
class PeerIdentity private constructor(
    private val keyPair: KeyPair
) {
    val publicKey: PublicKey get() = keyPair.public
    val privateKey: PrivateKey get() = keyPair.private
    val publicKeyBytes: ByteArray get() = keyPair.public.encoded
    val publicKeyB64: String = Base64.getEncoder().withoutPadding().encodeToString(keyPair.public.encoded)
    val peerId: String = derivePeerId(keyPair.public.encoded)

    fun sign(payload: ByteArray): String {
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(privateKey)
        sig.update(payload)
        return Base64.getEncoder().withoutPadding().encodeToString(sig.sign())
    }

    fun deriveSharedSecret(remotePublicKeyB64: String, saltContext: String = "puptracker-p2p-v1"): ByteArray {
        val remotePub = decodePublicKey(remotePublicKeyB64)
            ?: throw IllegalArgumentException("Invalid peer public key")
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(privateKey)
        ka.doPhase(remotePub, true)
        val rawSecret = ka.generateSecret()
        return hkdfSha256(
            ikm = rawSecret,
            salt = saltContext.toByteArray(StandardCharsets.UTF_8),
            info = orderedPairInfo(peerId, derivePeerId(remotePub.encoded)),
            outLen = 32
        ).also { rawSecret.fill(0) }
    }

    fun deriveSasCode(remotePeerId: String, sharedSecret: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(sharedSecret, "HmacSHA256"))
        mac.update(orderedPairInfo(peerId, remotePeerId))
        val digest = mac.doFinal()
        val num = ((digest[0].toInt() and 0x7f) shl 24) or
            ((digest[1].toInt() and 0xff) shl 16) or
            ((digest[2].toInt() and 0xff) shl 8) or
            (digest[3].toInt() and 0xff)
        return (num % 1_000_000).toString().padStart(6, '0')
    }

    fun exportPrivateKeyPkcs8B64(): String =
        Base64.getEncoder().withoutPadding().encodeToString(privateKey.encoded)

    companion object {
        private const val KEYSTORE_ALIAS = "puptracker_peer_identity_wrap_v1"
        private const val PREF_FILE = "puptracker_peer_identity"
        private const val PREF_PUB = "pub_spki_b64"
        private const val PREF_PRIV_ENC = "priv_wrapped_b64"
        private const val BASE58_ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

        @Volatile
        private var cached: PeerIdentity? = null

        fun getOrCreate(context: Context): PeerIdentity {
            cached?.let { return it }
            return synchronized(this) {
                cached?.let { return it }
                val app = context.applicationContext
                val prefs = app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                val savedPub = prefs.getString(PREF_PUB, "") ?: ""
                val savedPrivEnc = prefs.getString(PREF_PRIV_ENC, "") ?: ""
                if (savedPub.isNotEmpty() && savedPrivEnc.isNotEmpty()) {
                    val loaded = tryUnwrapStored(savedPub, savedPrivEnc)
                    if (loaded != null) {
                        cached = loaded
                        return loaded
                    }
                }
                val fresh = createEphemeral()
                val pubB64 = fresh.publicKeyB64
                val privWrapped = wrapWithKeystore(fresh.privateKey.encoded)
                if (privWrapped != null) {
                    prefs.edit()
                        .putString(PREF_PUB, pubB64)
                        .putString(PREF_PRIV_ENC, privWrapped)
                        .apply()
                }
                cached = fresh
                fresh
            }
        }

        fun createEphemeral(): PeerIdentity {
            val gen = KeyPairGenerator.getInstance("EC")
            gen.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            return PeerIdentity(gen.generateKeyPair())
        }

        fun fromEncoded(publicKeyB64: String, privateKeyPkcs8B64: String): PeerIdentity {
            val kf = KeyFactory.getInstance("EC")
            val pub = kf.generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyB64)))
            val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKeyPkcs8B64)))
            return PeerIdentity(KeyPair(pub, priv))
        }

        fun decodePublicKey(publicKeyB64: String): PublicKey? {
            if (publicKeyB64.isBlank()) return null
            return try {
                val raw = Base64.getDecoder().decode(publicKeyB64.trim())
                KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(raw))
            } catch (_: Exception) {
                null
            }
        }

        fun verify(publicKeyB64: String, payload: ByteArray, signatureB64: String): Boolean {
            if (signatureB64.isBlank()) return false
            val pub = decodePublicKey(publicKeyB64) ?: return false
            return try {
                val sigBytes = Base64.getDecoder().decode(signatureB64.trim())
                val sig = Signature.getInstance("SHA256withECDSA")
                sig.initVerify(pub)
                sig.update(payload)
                sig.verify(sigBytes)
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Derives a libp2p-compatible multihash PeerId string (Base58BTC of 0x12 0x20 || SHA-256(SPKI)).
         */
        fun derivePeerId(spkiBytes: ByteArray): String {
            val hash = MessageDigest.getInstance("SHA-256").digest(spkiBytes)
            val multihash = ByteArray(2 + hash.size)
            multihash[0] = 0x12 // sha2-256
            multihash[1] = 0x20 // 32 bytes
            System.arraycopy(hash, 0, multihash, 2, hash.size)
            return encodeBase58(multihash)
        }

        fun derivePeerIdFromB64(publicKeyB64: String): String? {
            val pub = decodePublicKey(publicKeyB64) ?: return null
            return derivePeerId(pub.encoded)
        }

        fun encodeBase58(input: ByteArray): String {
            if (input.isEmpty()) return ""
            var zeros = 0
            while (zeros < input.size && input[zeros].toInt() == 0) zeros++
            val copy = input.copyOf()
            val encoded = CharArray(copy.size * 2)
            var outIdx = encoded.size
            var idx = zeros
            while (idx < copy.size) {
                var rem = 0
                for (i in idx until copy.size) {
                    val temp = rem * 256 + (copy[i].toInt() and 0xFF)
                    copy[i] = (temp / 58).toByte()
                    rem = temp % 58
                }
                encoded[--outIdx] = BASE58_ALPHABET[rem]
                if (copy[idx].toInt() == 0) idx++
            }
            while (outIdx < encoded.size && encoded[outIdx] == BASE58_ALPHABET[0]) outIdx++
            while (zeros-- > 0) encoded[--outIdx] = BASE58_ALPHABET[0]
            return String(encoded, outIdx, encoded.size - outIdx)
        }

        fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, outLen: Int): ByteArray {
            val extractMac = Mac.getInstance("HmacSHA256")
            extractMac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
            val prk = extractMac.doFinal(ikm)
            val out = ByteArray(outLen)
            var t = ByteArray(0)
            var pos = 0
            var counter = 1
            while (pos < outLen) {
                val expand = Mac.getInstance("HmacSHA256")
                expand.init(SecretKeySpec(prk, "HmacSHA256"))
                expand.update(t)
                expand.update(info)
                expand.update(counter.toByte())
                t = expand.doFinal()
                val copyLen = minOf(t.size, outLen - pos)
                System.arraycopy(t, 0, out, pos, copyLen)
                pos += copyLen
                counter++
            }
            prk.fill(0)
            return out
        }

        private fun orderedPairInfo(a: String, b: String): ByteArray {
            val pair = if (a <= b) "$a|$b" else "$b|$a"
            return pair.toByteArray(StandardCharsets.UTF_8)
        }

        private fun getOrCreateKeystoreSecret(): SecretKey? {
            return try {
                val ks = KeyStore.getInstance("AndroidKeyStore")
                ks.load(null)
                val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
                if (existing != null) return existing
                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                kg.init(
                    KeyGenParameterSpec.Builder(
                        KEYSTORE_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                kg.generateKey()
            } catch (_: Exception) {
                null
            }
        }

        private fun wrapWithKeystore(pkcs8Bytes: ByteArray): String? {
            val key = getOrCreateKeystoreSecret() ?: return null
            return try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key)
                val iv = cipher.iv
                val ct = cipher.doFinal(pkcs8Bytes)
                val blob = ByteArray(1 + iv.size + ct.size)
                blob[0] = iv.size.toByte()
                System.arraycopy(iv, 0, blob, 1, iv.size)
                System.arraycopy(ct, 0, blob, 1 + iv.size, ct.size)
                Base64.getEncoder().withoutPadding().encodeToString(blob)
            } catch (_: Exception) {
                null
            }
        }

        private fun tryUnwrapStored(pubB64: String, wrappedB64: String): PeerIdentity? {
            val key = getOrCreateKeystoreSecret() ?: return null
            return try {
                val blob = Base64.getDecoder().decode(wrappedB64)
                if (blob.size < 14) return null
                val ivLen = blob[0].toInt() and 0xFF
                if (ivLen !in 12..16 || blob.size <= 1 + ivLen + 16) return null
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    key,
                    GCMParameterSpec(128, blob, 1, ivLen)
                )
                val pkcs8 = cipher.doFinal(blob, 1 + ivLen, blob.size - 1 - ivLen)
                val privB64 = Base64.getEncoder().withoutPadding().encodeToString(pkcs8)
                fromEncoded(pubB64, privB64).also { pkcs8.fill(0) }
            } catch (_: Exception) {
                null
            }
        }
    }
}
