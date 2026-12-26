package app.signown.crypto

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.AtomicFile
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

enum class VaultItem(internal val fileName: String) {
    SIGNATURE("signature"),
    STAMP_IMAGE("stamp-image"),
    STAMP_DESIGN("stamp-design"),
    SIGNING_LOG("signing-log"),
}

class VaultUnreadableException(cause: Throwable) :
    Exception("Your saved items could not be unlocked on this phone. Please add them again.", cause)

/**
 * Encrypted on-device storage for one profile. The wrapping key lives in StrongBox or the TEE and
 * cannot be exported, so files copied off the phone are useless. See [EnvelopeCipher].
 */
class SecureVault(context: Context, private val scope: String) {
    private val directory = File(context.filesDir, "vault/$scope")
    private val keyAlias = "signown_vault_kek_$scope"

    fun write(item: VaultItem, plaintext: ByteArray) {
        val sealed = EnvelopeCipher.seal(getOrCreateKey(), label(item), plaintext)
        directory.mkdirs()
        val file = AtomicFile(fileFor(item))
        val out = file.startWrite()
        try {
            out.write(sealed)
            file.finishWrite(out)
        } catch (err: Exception) {
            file.failWrite(out)
            throw err
        }
    }

    /** Returns null when nothing is saved. */
    fun read(item: VaultItem): ByteArray? {
        val file = fileFor(item)
        if (!file.exists()) return null
        return try {
            EnvelopeCipher.open(getOrCreateKey(), label(item), AtomicFile(file).readFully())
        } catch (err: GeneralSecurityException) {
            throw VaultUnreadableException(err)
        }
    }

    fun delete(item: VaultItem) {
        AtomicFile(fileFor(item)).delete()
    }

    private fun fileFor(item: VaultItem) = File(directory, "${item.fileName}.enc")

    private fun label(item: VaultItem) = "SignOwn:vault:v2|$scope|${item.fileName}"

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return generateKey(strongBox = true)
            } catch (_: StrongBoxUnavailableException) {
                // No dedicated security chip: use the TEE below.
            }
        }
        return generateKey(strongBox = false)
    }

    private fun generateKey(strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) spec.setIsStrongBoxBacked(true)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec.build()) }
            .generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}
