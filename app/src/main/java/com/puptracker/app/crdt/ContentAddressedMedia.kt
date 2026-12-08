package com.puptracker.app.crdt

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted, content-addressed media storage using `sha256-<hex>` CIDs and AES-256-GCM.
 *
 * - Media bytes are addressed by the SHA-256 digest of the plaintext (`sha256-<64-hex>`).
 * - Blocks are stored on disk encrypted with AES-256-GCM using the CID UTF-8 string as AAD,
 *   guaranteeing confidentiality and cryptographic content verification when forwarded via
 *   untrusted circuit relays or store-and-forward helper peers.
 */
class ContentAddressedMedia(private val rootDir: File) {
    private val random = SecureRandom()

    data class StoredBlock(
        val cid: String,
        val byteLength: Int,
        val encryptedBlob: ByteArray
    )

    fun putEncrypted(plaintext: ByteArray, key32: ByteArray): StoredBlock {
        require(key32.size == 32) { "AES-256 key must be 32 bytes" }
        val cid = computeCid(plaintext)
        val blob = encryptBlock(plaintext, cid, key32, random)
        writeVerifiedBlock(cid, blob)
        return StoredBlock(cid, plaintext.size, blob)
    }

    fun writeVerifiedBlock(cid: String, encryptedBlob: ByteArray) {
        if (!CID_REGEX.matches(cid)) throw IOException("Invalid CID")
        if (encryptedBlob.size < 28 || encryptedBlob.size > MAX_BLOCK_BYTES) {
            throw IOException("Invalid encrypted media size")
        }
        synchronized(this) {
            if (!rootDir.isDirectory && !rootDir.mkdirs()) throw IOException("Cannot create CAS directory")
            val dest = safeFileForCid(cid)
            val tmp = File(rootDir, "$cid.tmp")
            FileOutputStream(tmp).use { it.write(encryptedBlob) }
            if (!tmp.renameTo(dest)) {
                tmp.delete()
                throw IOException("Cannot commit CAS block")
            }
        }
    }

    fun hasCid(cid: String): Boolean = CID_REGEX.matches(cid) && safeFileForCid(cid).isFile

    fun getEncryptedBlob(cid: String): ByteArray? {
        if (!hasCid(cid)) return null
        return try {
            safeFileForCid(cid).readBytes()
        } catch (_: Exception) {
            null
        }
    }

    fun getDecrypted(cid: String, key32: ByteArray): ByteArray? {
        val blob = getEncryptedBlob(cid) ?: return null
        return try {
            decryptAndVerifyCid(blob, cid, key32)
        } catch (_: Exception) {
            null
        }
    }

    fun listCids(): List<String> {
        val names = rootDir.list() ?: return emptyList()
        return names.filter { CID_REGEX.matches(it) }
    }

    private fun safeFileForCid(cid: String): File {
        if (!CID_REGEX.matches(cid)) throw IllegalArgumentException("Invalid CID")
        val target = File(rootDir, cid)
        if (target.canonicalFile.parentFile != rootDir.canonicalFile) {
            throw SecurityException("Path traversal blocked")
        }
        return target
    }

    companion object {
        val CID_REGEX = Regex("^sha256-[0-9a-f]{64}$")
        const val MAX_BLOCK_BYTES = 8 * 1024 * 1024

        fun computeCid(plaintext: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(plaintext)
            return "sha256-" + digest.joinToString("") { "%02x".format(it) }
        }

        @Throws(GeneralSecurityException::class)
        fun encryptBlock(plaintext: ByteArray, cid: String, key32: ByteArray, random: SecureRandom): ByteArray {
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key32, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(cid.toByteArray(StandardCharsets.UTF_8))
            val ct = cipher.doFinal(plaintext)
            return ByteArray(12 + ct.size).apply {
                System.arraycopy(iv, 0, this, 0, 12)
                System.arraycopy(ct, 0, this, 12, ct.size)
            }
        }

        @Throws(GeneralSecurityException::class)
        fun decryptAndVerifyCid(blob: ByteArray, cid: String, key32: ByteArray): ByteArray {
            if (!CID_REGEX.matches(cid) || blob.size < 28) throw GeneralSecurityException("Invalid block")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key32, "AES"), GCMParameterSpec(128, blob, 0, 12))
            cipher.updateAAD(cid.toByteArray(StandardCharsets.UTF_8))
            val plain = cipher.doFinal(blob, 12, blob.size - 12)
            val actualCid = computeCid(plain)
            if (!MessageDigest.isEqual(
                    actualCid.toByteArray(StandardCharsets.UTF_8),
                    cid.toByteArray(StandardCharsets.UTF_8)
                )
            ) {
                throw GeneralSecurityException("Content-addressed SHA-256 verification failed")
            }
            return plain
        }
    }
}
