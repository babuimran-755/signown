package app.signown.crypto

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.security.auth.x500.X500Principal

enum class HardwareLevel { STRONGBOX, TEE, SOFTWARE, UNKNOWN }

/** How the owner proves it is them before each signature. Fixed when the key is created. */
enum class AuthorizationMethod {
    /** Fingerprint or other strong biometric only. */
    BIOMETRIC,

    /** Strong biometric, or the phone's PIN, pattern or password. Needs Android 11. */
    BIOMETRIC_OR_SCREEN_LOCK,
    ;

    val isSupported: Boolean
        get() = this == BIOMETRIC || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
}

/**
 * Manages the device-bound ECDSA P-256 signing key in Android Keystore.
 * Private keys never leave hardware and require fresh owner authentication per signing use.
 */
class SignOwnKeystore(scope: String) {
    private val keyAlias = "signown_signing_key_$scope"
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    fun hasKey(): Boolean = keyStore.containsAlias(keyAlias)

    fun deleteKey() = keyStore.deleteEntry(keyAlias)

    /** Creates (or replaces) the signing key. [ownerName] becomes the certificate's common name. */
    fun generateSigningKey(ownerName: String, method: AuthorizationMethod) {
        require(method.isSupported) { "This phone needs Android 11 or newer to sign with a screen lock." }
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                generator.initialize(buildSpec(ownerName, method, useStrongBox = true))
                generator.generateKeyPair()
                return
            } catch (_: StrongBoxUnavailableException) {
                // No dedicated security chip: use the TEE below.
            }
        }
        generator.initialize(buildSpec(ownerName, method, useStrongBox = false))
        generator.generateKeyPair()
    }

    /** Read from the key itself, so the prompt always offers exactly what the key accepts. */
    fun authorizationMethod(): AuthorizationMethod {
        val info = keyInfo()
        val acceptsScreenLock = info != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            (info.userAuthenticationType and KeyProperties.AUTH_DEVICE_CREDENTIAL) != 0
        return if (acceptsScreenLock) {
            AuthorizationMethod.BIOMETRIC_OR_SCREEN_LOCK
        } else {
            AuthorizationMethod.BIOMETRIC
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
     * After biometric success, pass cryptoObject.signature to finalizeSignatureDer().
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

    private fun buildSpec(
        ownerName: String,
        method: AuthorizationMethod,
        useStrongBox: Boolean,
    ): KeyGenParameterSpec {
        val builder = KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setCertificateSubject(X500Principal(signerDistinguishedName(ownerName)))
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val types = when (method) {
                AuthorizationMethod.BIOMETRIC -> KeyProperties.AUTH_BIOMETRIC_STRONG
                AuthorizationMethod.BIOMETRIC_OR_SCREEN_LOCK ->
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
            }
            builder.setUserAuthenticationParameters(0, types)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && useStrongBox) {
            builder.setIsStrongBoxBacked(true)
        }
        return builder.build()
    }

    fun hardwareLevel(): HardwareLevel {
        val info = keyInfo() ?: return HardwareLevel.UNKNOWN
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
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
    }

    private fun keyInfo(): KeyInfo? = try {
        (keyStore.getKey(keyAlias, null) as? PrivateKey)?.let { key ->
            KeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE).getKeySpec(key, KeyInfo::class.java)
        }
    } catch (_: GeneralSecurityException) {
        null
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}
