package com.example.nexus.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val TAG = "NexusSecureKeyStore"

/**
 * Persists the user's OpenRouter API key encrypted at rest using an Android Keystore
 * AES-256-GCM key and a MODE_PRIVATE SharedPreferences file (excluded from all backups).
 *
 * Fails closed: if Android Keystore is unavailable or ciphertext is corrupted, this store
 * NEVER falls back to writing plaintext to disk.
 */
class SecureKeyStore(
    context: Context,
    private val keyProvider: (createIfMissing: Boolean) -> SecretKey? = ::defaultAndroidKeystoreKey
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Encrypts and stores [apiKey]. Returns true if persisted securely, or false if Keystore
     * encryption was unavailable (in which case nothing is written to disk).
     */
    fun saveOpenRouterKey(apiKey: String): Boolean {
        val clean = apiKey.trim()
        if (clean.isEmpty()) {
            clearOpenRouterKey()
            return true
        }
        return runCatching {
            val key = keyProvider(true) ?: return false
            val (iv, ciphertext) = encryptAesGcm(key, clean.toByteArray(Charsets.UTF_8))
            prefs.edit()
                .putString(KEY_OR_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString(KEY_OR_CT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .apply()
            true
        }.getOrElse { e ->
            Log.w(TAG, "Android Keystore unavailable; refusing to persist API key in plaintext", e)
            clearOpenRouterKey()
            false
        }
    }

    fun loadOpenRouterKey(): String {
        val ivB64 = prefs.getString(KEY_OR_IV, null) ?: return ""
        val ctB64 = prefs.getString(KEY_OR_CT, null) ?: return ""
        return runCatching {
            val key = keyProvider(false) ?: return ""
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)
            decryptAesGcm(key, iv, ct).toString(Charsets.UTF_8).trim()
        }.getOrElse { e ->
            Log.w(TAG, "Failed to decrypt stored OpenRouter key; clearing corrupt entry", e)
            clearOpenRouterKey()
            ""
        }
    }

    fun hasPersistedOpenRouterKey(): Boolean {
        return !prefs.getString(KEY_OR_IV, null).isNullOrBlank() &&
            !prefs.getString(KEY_OR_CT, null).isNullOrBlank()
    }

    fun clearOpenRouterKey() {
        prefs.edit().remove(KEY_OR_IV).remove(KEY_OR_CT).apply()
    }

    companion object {
        const val PREFS_NAME = "nexus_secure_keys"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "nexus_openrouter_aes256_gcm"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val KEY_OR_IV = "or_key_iv"
        private const val KEY_OR_CT = "or_key_ct"

        private fun defaultAndroidKeystoreKey(createIfMissing: Boolean): SecretKey? {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null || !createIfMissing) return existing
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            return generator.generateKey()
        }

        internal fun encryptAesGcm(key: SecretKey, plaintext: ByteArray): Pair<ByteArray, ByteArray> {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val ciphertext = cipher.doFinal(plaintext)
            return cipher.iv to ciphertext
        }

        internal fun decryptAesGcm(key: SecretKey, iv: ByteArray, ciphertext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(ciphertext)
        }
    }
}
