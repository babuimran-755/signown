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
        val signature: Signature = try {
            keystore.initSignatureForBiometric()
        } catch (_: KeyPermanentlyInvalidatedException) {
            return Result.KeyInvalidated
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButtonText("Cancel")
            .build()

        return suspendCancellableCoroutine { cont ->
            val prompt = BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        val unlocked = result.cryptoObject?.signature
                        if (unlocked == null) {
                            cont.resume(Result.Cancelled("Biometric crypto object unavailable."))
                            return
                        }
                        try {
                            val b64 = keystore.finalizeSignatureBase64Url(unlocked, canonicalMessage)
                            cont.resume(Result.Signed(b64))
                        } catch (err: Exception) {
                            cont.resumeWithException(err)
                        }
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (cont.isActive) {
                            cont.resume(Result.Cancelled(errString.toString()))
                        }
                    }
                },
            )

            cont.invokeOnCancellation { prompt.cancelAuthentication() }
            prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(signature))
        }
    }
}
