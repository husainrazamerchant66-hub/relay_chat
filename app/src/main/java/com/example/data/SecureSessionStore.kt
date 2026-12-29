package com.example.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persists the Supabase auth session encrypted at rest using an Android Keystore AES-256-GCM key.
 */
class SecureSessionStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(session: AuthSession) {
        val json = JSONObject().apply {
            put("access_token", session.accessToken)
            put("refresh_token", session.refreshToken)
            put("expires_at", session.expiresAtEpochSec)
            put("user_id", session.user.id)
            put("display_name", session.user.displayName)
            put("username", session.user.username)
            if (!session.user.avatarUrl.isNullOrBlank()) {
                put("avatar_url", session.user.avatarUrl)
            }
        }.toString()

        val encrypted = encrypt(json) ?: return
        prefs.edit().putString(KEY_SESSION_BLOB, encrypted).apply()
    }

    fun load(): AuthSession? {
        val blob = prefs.getString(KEY_SESSION_BLOB, null) ?: return null
        val decrypted = decrypt(blob) ?: return null
        return runCatching {
            val obj = JSONObject(decrypted)
            val accessToken = obj.optString("access_token")
            val refreshToken = obj.optString("refresh_token")
            val userId = obj.optString("user_id")
            if (accessToken.isBlank() || userId.isBlank()) return null
            AuthSession(
                accessToken = accessToken,
                refreshToken = refreshToken,
                expiresAtEpochSec = obj.optLong("expires_at", 0L),
                user = AuthUser(
                    id = userId,
                    displayName = obj.optString("display_name"),
                    username = obj.optString("username"),
                    avatarUrl = obj.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" }
                )
            )
        }.getOrNull()
    }

    fun clear() {
        prefs.edit().remove(KEY_SESSION_BLOB).apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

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

    private fun encrypt(plaintext: String): String? {
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val cipherText = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + cipherText.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(cipherText, 0, combined, 1 + iv.size, cipherText.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrNull()
    }

    private fun decrypt(encoded: String): String? {
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 2) return null
            val ivLength = combined[0].toInt() and 0xFF
            if (ivLength <= 0 || combined.size <= 1 + ivLength) return null
            val iv = combined.copyOfRange(1, 1 + ivLength)
            val cipherText = combined.copyOfRange(1 + ivLength, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "relay_secure_session"
        private const val KEY_SESSION_BLOB = "session_blob_v1"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "relay_session_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
