package app.signown.crypto

import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.suspendCancellableCoroutine
import java.security.Signature
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Suspends while showing BiometricPrompt bound to a hardware-backed CryptoObject.
 * Guarantees the ECDSA P-256 signature only completes after a fresh strong biometric match.
 */
object BiometricSigner {
    sealed class Result {
        data class Signed(val signatureBase64Url: String) : Result()
        data object KeyInvalidated : Result()
        data class Cancelled(val message: String) : Result()
    }

    sealed class BytesResult {
        data class Signed(val derBytes: ByteArray) : BytesResult()
        data object KeyInvalidated : BytesResult()
        data class Cancelled(val message: String) : BytesResult()
    }

    fun isStrongBiometricAvailable(activity: FragmentActivity): Boolean {
        val manager = BiometricManager.from(activity)
        return manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    suspend fun signWithBiometric(
        activity: FragmentActivity,
        keystore: SignOwnKeystore,
        canonicalMessage: String,
        title: String = "Confirm Signature",
        subtitle: String = "Verify your fingerprint to apply this cryptographic signature",
    ): Result {
        return when (
            val res = signBytesWithBiometric(
                activity = activity,
                keystore = keystore,
                bytesToSign = canonicalMessage.toByteArray(Charsets.UTF_8),
                title = title,
                subtitle = subtitle,
            )
        ) {
            is BytesResult.Signed -> {
                val p1363 = DerToP1363.convert(res.derBytes)
                val b64 = android.util.Base64.encodeToString(
                    p1363,
                    android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING,
                )
                Result.Signed(b64)
            }
            BytesResult.KeyInvalidated -> Result.KeyInvalidated
            is BytesResult.Cancelled -> Result.Cancelled(res.message)
        }
    }

    suspend fun signBytesWithBiometric(
        activity: FragmentActivity,
        keystore: SignOwnKeystore,
        bytesToSign: ByteArray,
        title: String = "Confirm Signature",
        subtitle: String = "Verify your fingerprint to apply this cryptographic signature",
        allowCredential: Boolean = false,
    ): BytesResult {
        val signature: Signature = try {
            keystore.initSignatureForBiometric()
        } catch (_: KeyPermanentlyInvalidatedException) {
            return BytesResult.KeyInvalidated
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
        val strong = BiometricManager.Authenticators.BIOMETRIC_STRONG
        if (allowCredential && android.os.Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(strong or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        } else {
            builder.setAllowedAuthenticators(strong).setNegativeButtonText("Cancel")
        }
        val promptInfo = builder.build()

        return suspendCancellableCoroutine { cont ->
            val prompt = BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        val unlocked = result.cryptoObject?.signature
                        if (unlocked == null) {
                            cont.resume(BytesResult.Cancelled("Biometric crypto object unavailable."))
                            return
                        }
                        try {
                            val derBytes = keystore.finalizeSignatureDer(unlocked, bytesToSign)
                            cont.resume(BytesResult.Signed(derBytes))
                        } catch (err: Exception) {
                            cont.resumeWithException(err)
                        }
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (cont.isActive) {
                            cont.resume(BytesResult.Cancelled(errString.toString()))
                        }
                    }
                },
            )

            cont.invokeOnCancellation { prompt.cancelAuthentication() }
            prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(signature))
        }
    }
}
