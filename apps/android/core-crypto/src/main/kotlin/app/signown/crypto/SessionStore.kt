package app.signown.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

enum class ProfileKind { LOCAL, CLERK }

/** Who is using the app. A LOCAL profile exists only on this phone and its name is self-declared. */
data class SignerProfile(val id: String, val name: String, val kind: ProfileKind)

/** Remembers the current profile and its ledger session, encrypted with an Android Keystore key. */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("signown_session_v2", Context.MODE_PRIVATE)

    var profile: SignerProfile?
        get() {
            val id = read("profile_id") ?: return null
            val name = read("profile_name") ?: return null
            val kind = ProfileKind.entries.firstOrNull { it.name == read("profile_kind") } ?: return null
            return SignerProfile(id, name, kind)
        }
        set(value) {
            write("profile_id", value?.id)
            write("profile_name", value?.name)
            write("profile_kind", value?.kind?.name)
        }

    /** Short-lived token for the optional verification server. */
    var ledgerToken: String?
        get() = read("ledger_token")
        set(value) = write("ledger_token", value)

    var ledgerTokenExpiresAt: Long
        get() = read("ledger_token_expires")?.toLongOrNull() ?: 0L
        set(value) = write("ledger_token_expires", value.toString())

    var ledgerUserId: String?
        get() = read("ledger_user_id")
        set(value) = write("ledger_user_id", value)

    /** The server's ID for this profile's signing key. Kept across sign-outs, like the key itself. */
    fun ledgerKeyId(scope: String): String? = read("ledger_key_$scope")

    fun setLedgerKeyId(scope: String, keyId: String?) = write("ledger_key_$scope", keyId)

    fun clearSession() {
        profile = null
        ledgerToken = null
        ledgerUserId = null
        write("ledger_token_expires", null)
    }

    private fun write(name: String, value: String?) {
        if (value == null) {
            prefs.edit().remove(name).apply()
            return
        }
        val sealed = EnvelopeCipher.seal(getOrCreateKey(), name, value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(name, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    private fun read(name: String): String? {
        val encoded = prefs.getString(name, null) ?: return null
        return try {
            val sealed = Base64.decode(encoded, Base64.NO_WRAP)
            String(EnvelopeCipher.open(getOrCreateKey(), name, sealed), Charsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            null // Treated as signed out.
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }
            .generateKey()
    }

    private companion object {
        const val KEY_ALIAS = "signown_session_key_v2"
    }
}
