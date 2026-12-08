package com.puptracker.app.updates

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores user-entered GitHub fine-grained PAT or GitHub App installation token encrypted at rest
 * with an AndroidKeyStore AES-256-GCM master key. Never hardcodes credentials in code or BuildConfig.
 */
class SecureTokenStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun saveToken(token: String) {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_TOKEN_ENC).apply()
            return
        }
        val wrapped = encryptString(trimmed)
        if (wrapped != null) {
            prefs.edit().putString(KEY_TOKEN_ENC, wrapped).apply()
        }
    }

    fun clearToken() {
        prefs.edit().remove(KEY_TOKEN_ENC).apply()
    }

    fun loadToken(): String {
        val wrapped = prefs.getString(KEY_TOKEN_ENC, "") ?: ""
        if (wrapped.isEmpty()) return ""
        return decryptString(wrapped) ?: ""
    }

    fun hasToken(): Boolean = !prefs.getString(KEY_TOKEN_ENC, "").isNullOrEmpty()

    fun saveConfig(
        repoSlug: String,
        channel: ReleaseChannel,
        interval: UpdateInterval,
        signingPubKeyB64: String
    ) {
        prefs.edit()
            .putString(KEY_REPO, repoSlug.trim())
            .putString(KEY_CHANNEL, channel.id)
            .putString(KEY_INTERVAL, interval.id)
            .putString(KEY_SIGNING_PUB, signingPubKeyB64.trim())
            .apply()
    }

    fun recordLastChecked(atMs: Long) {
        prefs.edit().putLong(KEY_LAST_CHECK, atMs).apply()
    }

    fun recordVerifiedVersionHistory(version: String) {
        val prev = prefs.getStringSet(KEY_HISTORY, emptySet())?.toMutableSet() ?: linkedSetOf()
        prev.add(version)
        prefs.edit().putStringSet(KEY_HISTORY, prev).apply()
    }

    fun historyCount(): Int = prefs.getStringSet(KEY_HISTORY, emptySet())?.size ?: 0

    fun loadConfig(): UpdateConfig = UpdateConfig(
        repoSlug = prefs.getString(KEY_REPO, "") ?: "",
        channel = ReleaseChannel.fromId(prefs.getString(KEY_CHANNEL, ReleaseChannel.STABLE.id)),
        interval = UpdateInterval.fromId(prefs.getString(KEY_INTERVAL, UpdateInterval.DAILY.id)),
        signingPubKeyB64 = prefs.getString(KEY_SIGNING_PUB, "") ?: "",
        hasToken = hasToken(),
        lastCheckedAtMs = prefs.getLong(KEY_LAST_CHECK, 0L)
    )

    private fun masterKey(): SecretKey? {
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

    private fun encryptString(plaintext: String): String? {
        val key = masterKey() ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val blob = ByteArray(1 + iv.size + ct.size)
            blob[0] = iv.size.toByte()
            System.arraycopy(iv, 0, blob, 1, iv.size)
            System.arraycopy(ct, 0, blob, 1 + iv.size, ct.size)
            Base64.getEncoder().withoutPadding().encodeToString(blob)
        } catch (_: Exception) {
            null
        }
    }

    private fun decryptString(wrapped: String): String? {
        val key = masterKey() ?: return null
        return try {
            val blob = Base64.getDecoder().decode(wrapped)
            if (blob.size < 14) return null
            val ivLen = blob[0].toInt() and 0xFF
            if (ivLen !in 12..16 || blob.size <= 1 + ivLen + 16) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 1, ivLen))
            val plain = cipher.doFinal(blob, 1 + ivLen, blob.size - 1 - ivLen)
            String(plain, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val PREF_NAME = "pup_github_updates_store"
        private const val KEYSTORE_ALIAS = "puptracker_github_token_wrap_v1"
        private const val KEY_TOKEN_ENC = "pat_wrapped_b64"
        private const val KEY_REPO = "repo_slug"
        private const val KEY_CHANNEL = "release_channel"
        private const val KEY_INTERVAL = "check_interval"
        private const val KEY_SIGNING_PUB = "trusted_pub_b64"
        private const val KEY_LAST_CHECK = "last_check_ms"
        private const val KEY_HISTORY = "verified_versions"
    }
}
