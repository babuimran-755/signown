package app.signown.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the transparent signature PNG locally using an AES-256-GCM key in Android Keystore.
 * Stored under app-private filesDir/vault with cloud backups disabled in AndroidManifest.xml.
 */
class SignatureVault(
    private val context: Context,
    private val name: String = "signature.png",
    private val keyAlias: String = "signown_vault_key_v1",
) {
    private val vaultFile: File
        get() = File(context.filesDir, "vault/$name.enc").apply {
            parentFile?.mkdirs()
        }

    fun saveSignaturePng(pngBytes: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        }
        val iv = cipher.iv
        if (name != "signature.png") cipher.updateAAD(name.toByteArray())
        val ciphertext = cipher.doFinal(pngBytes)
        // Binary layout: [1-byte ivLen][iv][ciphertext+tag]
        val file = android.util.AtomicFile(vaultFile)
        val stream = file.startWrite()
        try {
            stream.write(byteArrayOf(iv.size.toByte()) + iv + ciphertext)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun loadSignaturePng(): ByteArray? {
        if (!vaultFile.exists()) return null
        val payload = android.util.AtomicFile(vaultFile).readFully()
        if (payload.size < 2) return null
        val ivLen = payload[0].toInt() and 0xFF
        val iv = payload.copyOfRange(1, 1 + ivLen)
        val ciphertext = payload.copyOfRange(1 + ivLen, payload.size)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        }
        if (name != "signature.png") cipher.updateAAD(name.toByteArray())
        return cipher.doFinal(ciphertext)
    }

    fun deleteSignature() {
        vaultFile.delete()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
