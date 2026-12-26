package app.signown.crypto

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM envelope encryption. Every item is encrypted with its own random data key, and only
 * that 32-byte key is encrypted ("wrapped") by the hardware key. This matters because StrongBox
 * chips are far too slow to encrypt a whole image but wrap a small key instantly.
 *
 * Both layers authenticate the label, so a file cannot be altered, or renamed to pass as another
 * item, without decryption failing.
 *
 * Layout: magic(4) | wrapIvLen(1) | wrapIv | wrappedLen(1) | wrappedKey+tag | iv(12) | ciphertext+tag
 */
object EnvelopeCipher {
    private val MAGIC = "SOV2".toByteArray(Charsets.US_ASCII)
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private const val DATA_KEY_BYTES = 32
    private const val DATA_IV_BYTES = 12

    fun seal(wrappingKey: SecretKey, label: String, plaintext: ByteArray): ByteArray {
        val aad = label.toByteArray(Charsets.UTF_8)
        val dataKey = ByteArray(DATA_KEY_BYTES).also(SecureRandom()::nextBytes)
        try {
            // Android Keystore insists on choosing this IV itself.
            val wrap = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, wrappingKey)
                updateAAD(aad)
            }
            val wrapped = wrap.doFinal(dataKey)

            val iv = ByteArray(DATA_IV_BYTES).also(SecureRandom()::nextBytes)
            val body = Cipher.getInstance(TRANSFORMATION).run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(dataKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
                updateAAD(aad)
                doFinal(plaintext)
            }
            return MAGIC +
                byteArrayOf(wrap.iv.size.toByte()) + wrap.iv +
                byteArrayOf(wrapped.size.toByte()) + wrapped +
                iv + body
        } finally {
            dataKey.fill(0)
        }
    }

    /** @throws GeneralSecurityException when the data is damaged, was altered, or needs another key. */
    fun open(wrappingKey: SecretKey, label: String, sealed: ByteArray): ByteArray {
        val aad = label.toByteArray(Charsets.UTF_8)
        val input = ByteBuffer.wrap(sealed)
        if (!input.take(MAGIC.size).contentEquals(MAGIC)) {
            throw GeneralSecurityException("Unknown vault format")
        }
        val wrapIv = input.take(input.take(1)[0].toInt() and 0xFF)
        val wrapped = input.take(input.take(1)[0].toInt() and 0xFF)
        val iv = input.take(DATA_IV_BYTES)
        val body = input.take(input.remaining())
        // Some providers fail with an unchecked exception when even the tag is incomplete.
        if (wrapped.size < TAG_BITS / 8 || body.size < TAG_BITS / 8) {
            throw GeneralSecurityException("Vault data is truncated")
        }

        val dataKey = Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, wrappingKey, GCMParameterSpec(TAG_BITS, wrapIv))
            updateAAD(aad)
            doFinal(wrapped)
        }
        try {
            return Cipher.getInstance(TRANSFORMATION).run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(dataKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
                updateAAD(aad)
                doFinal(body)
            }
        } finally {
            dataKey.fill(0)
        }
    }

    private fun ByteBuffer.take(count: Int): ByteArray {
        if (count > remaining()) throw GeneralSecurityException("Vault data is truncated")
        return ByteArray(count).also(::get)
    }
}
