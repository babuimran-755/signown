package app.signown.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores non-sensitive session metadata (short-lived JWT, active key_id, user display preview)
 * encrypted with an Android Keystore AES-256-GCM key instead of plain SharedPreferences.
 */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("signown_session_enc", Context.MODE_PRIVATE)
    private val keyAlias = "signown_session_key_v1"

    var accessToken: String?
        get() = readEncrypted("access_token")
        set(value) = writeEncrypted("access_token", value)

    var activeKeyId: String?
        get() = readEncrypted("active_key_id")
        set(value) = writeEncrypted("active_key_id", value)

    var userId: String?
        get() = readEncrypted("user_id")
        set(value) = writeEncrypted("user_id", value)

    var userDisplayName: String?
        get() = prefs.getString("display_name", null)
        set(value) = prefs.edit().putString("display_name", value).apply()

    var publicPreview: String?
        get() = prefs.getString("public_preview", null)
        set(value) = prefs.edit().putString("public_preview", value).apply()

    fun clearSession() {
        prefs.edit()
            .remove("access_token")
            .remove("user_id")
            .remove("display_name")
            .remove("public_preview")
            .apply()
    }

    private fun writeEncrypted(key: String, value: String?) {
        if (value == null) {
            prefs.edit().remove(key).apply()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        }
        val ct = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val blob = byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + ct
        prefs.edit().putString(key, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    private fun readEncrypted(key: String): String? {
        val encoded = prefs.getString(key, null) ?: return null
        return try {
            val blob = Base64.decode(encoded, Base64.NO_WRAP)
            val ivLen = blob[0].toInt() and 0xFF
            val iv = blob.copyOfRange(1, 1 + ivLen)
            val ct = blob.copyOfRange(1 + ivLen, blob.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            }
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }
}
