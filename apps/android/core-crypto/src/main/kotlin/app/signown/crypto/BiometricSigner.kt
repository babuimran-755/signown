package app.signown.crypto

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.suspendCancellableCoroutine
import java.security.Signature
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Suspends while showing BiometricPrompt bound to a hardware-backed CryptoObject.
 * Guarantees the ECDSA P-256 signature only completes after the owner authenticates, using
 * whichever [AuthorizationMethod] the key was created with.
 */
object BiometricSigner {
    sealed class BytesResult {
        data class Signed(val derBytes: ByteArray) : BytesResult()
        data object KeyInvalidated : BytesResult()
        data class Cancelled(val message: String) : BytesResult()
    }

    fun isAvailable(context: Context, method: AuthorizationMethod): Boolean =
        method.isSupported &&
            BiometricManager.from(context).canAuthenticate(authenticators(method)) ==
            BiometricManager.BIOMETRIC_SUCCESS

    private fun authenticators(method: AuthorizationMethod): Int = when (method) {
        AuthorizationMethod.BIOMETRIC -> Authenticators.BIOMETRIC_STRONG
        AuthorizationMethod.BIOMETRIC_OR_SCREEN_LOCK ->
            Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
    }

    /** The fixed-length form the verification server expects. */
    fun toBase64Url(derSignature: ByteArray): String = Base64.encodeToString(
        DerToP1363.convert(derSignature),
        Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
    )

    suspend fun signBytesWithBiometric(
        activity: FragmentActivity,
        keystore: SignOwnKeystore,
        bytesToSign: ByteArray,
        title: String,
        subtitle: String,
    ): BytesResult {
        val signature: Signature = try {
            keystore.initSignatureForBiometric()
        } catch (_: KeyPermanentlyInvalidatedException) {
            return BytesResult.KeyInvalidated
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val method = keystore.authorizationMethod()
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(authenticators(method))
            .apply {
                // The system provides its own way out when a screen lock is allowed.
                if (method == AuthorizationMethod.BIOMETRIC) setNegativeButtonText("Cancel")
            }
            .build()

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
