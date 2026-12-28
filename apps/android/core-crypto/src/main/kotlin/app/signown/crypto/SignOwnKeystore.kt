package app.signown.crypto

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

enum class HardwareLevel { STRONGBOX, TEE, SOFTWARE, UNKNOWN }

/**
 * Manages the device-bound ECDSA P-256 signing key in Android Keystore.
 * Private keys never leave hardware and require fresh strong biometric auth per signing use.
 */
class SignOwnKeystore(
    private val keyAlias: String = "signown_signing_key_v1",
    private val allowCredential: Boolean = false,
) {
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    fun generateSigningKey(): Pair<KeyPair, HardwareLevel> {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        return try {
            generator.initialize(buildSpec(useStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P))
            generator.generateKeyPair() to inspectHardwareLevel()
        } catch (_: StrongBoxUnavailableException) {
            generator.initialize(buildSpec(useStrongBox = false))
            generator.generateKeyPair() to inspectHardwareLevel()
        }
    }

    fun getPublicKeySpkiBase64Url(): String {
        val cert = keyStore.getCertificate(keyAlias) ?: error("Signing key not generated")
        return Base64.encodeToString(cert.publicKey.encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun getKeyFingerprintHex(): String {
        val cert = keyStore.getCertificate(keyAlias) ?: error("Signing key not generated")
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun getCertificate(): java.security.cert.X509Certificate {
        return keyStore.getCertificate(keyAlias) as? java.security.cert.X509Certificate
            ?: error("Signing key certificate not generated")
    }

    fun getCertificateChain(): List<java.security.cert.X509Certificate> {
        val chain = keyStore.getCertificateChain(keyAlias)
            ?.filterIsInstance<java.security.cert.X509Certificate>()
            .orEmpty()
        return if (chain.isNotEmpty()) chain else listOf(getCertificate())
    }

    /**
     * Returns a Signature object ready to wrap inside BiometricPrompt.CryptoObject.
     * After biometric success, pass cryptoObject.signature to finalizeSignatureDer() or finalizeSignatureBase64Url().
     */
    fun initSignatureForBiometric(): Signature {
        val privateKey = keyStore.getKey(keyAlias, null) as? PrivateKey ?: error("Signing key missing")
        return Signature.getInstance("SHA256withECDSA").apply {
            initSign(privateKey)
        }
    }

    /** Signs raw bytes (e.g. DER-encoded CMS SignedAttributes) and returns ASN.1 DER ECDSA signature bytes. */
    fun finalizeSignatureDer(signature: Signature, bytesToSign: ByteArray): ByteArray {
        signature.update(bytesToSign)
        return signature.sign()
    }

    fun finalizeSignatureBase64Url(signature: Signature, canonicalMessage: String): String {
        val derBytes = finalizeSignatureDer(signature, canonicalMessage.toByteArray(Charsets.UTF_8))
        val p1363 = DerToP1363.convert(derBytes)
        return Base64.encodeToString(p1363, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun buildKeyRegistrationMessage(
        challengeId: String,
        nonce: String,
        userId: String,
        keyFingerprintHex: String,
    ): String = listOf(
        "SignOwn:reg:v1",
        challengeId,
        nonce,
        userId,
        keyFingerprintHex.lowercase(),
    ).joinToString("|")

    fun buildSigningRecordMessage(
        recordId: String,
        nonce: String,
        finalSha256Hex: String,
        keyId: String,
        expiresAtMs: Long,
    ): String = listOf(
        "SignOwn:v1",
        recordId,
        nonce,
        finalSha256Hex.lowercase(),
        keyId,
        expiresAtMs.toString(),
    ).joinToString("|")

    private fun buildSpec(useStrongBox: Boolean): KeyGenParameterSpec {
        val builder = KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val auth = if (allowCredential) KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL else KeyProperties.AUTH_BIOMETRIC_STRONG
            builder.setUserAuthenticationParameters(0, auth)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && useStrongBox) {
            builder.setIsStrongBoxBacked(true)
        }
        return builder.build()
    }

    private fun inspectHardwareLevel(): HardwareLevel {
        return try {
            val key = keyStore.getKey(keyAlias, null) as? PrivateKey ?: return HardwareLevel.UNKNOWN
            val factory = KeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
            val info = factory.getKeySpec(key, KeyInfo::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (info.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> HardwareLevel.STRONGBOX
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> HardwareLevel.TEE
                    KeyProperties.SECURITY_LEVEL_SOFTWARE -> HardwareLevel.SOFTWARE
                    else -> HardwareLevel.UNKNOWN
                }
            } else {
                @Suppress("DEPRECATION")
                if (info.isInsideSecureHardware) HardwareLevel.TEE else HardwareLevel.SOFTWARE
            }
        } catch (_: Exception) {
            HardwareLevel.UNKNOWN
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}
