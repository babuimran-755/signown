package app.signown.data

import android.app.Application
import android.util.Log
import app.signown.BuildConfig
import com.clerk.api.Clerk
import com.clerk.api.ClerkConfigurationOptions
import com.clerk.api.hostedauth.HostedAuthCancellationException
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.user.User
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

data class ClerkIdentity(val userId: String, val name: String)

class AuthException(message: String) : Exception(message)

/**
 * The only place that talks to Clerk. Sign-in happens on Clerk's own hosted page in the browser, so
 * the app never sees a password and every method enabled in the Clerk dashboard works.
 */
object ClerkAuth {
    private const val READY_TIMEOUT_MS = 15_000L

    var isConfigured = false
        private set

    fun initialize(application: Application) {
        val key = BuildConfig.CLERK_PUBLISHABLE_KEY
        if (key.isBlank()) return
        try {
            Clerk.initialize(application, key, ClerkConfigurationOptions(telemetryEnabled = false))
            isConfigured = true
        } catch (err: IllegalArgumentException) {
            Log.e("SignOwn", "SIGNOWN_CLERK_PUBLISHABLE_KEY is not a valid Clerk key", err)
        }
    }

    /** Returns null when the person closes the sign-in page. */
    suspend fun signIn(): ClerkIdentity? {
        awaitReady()
        Clerk.activeUser?.let { return it.toIdentity() }
        return when (val result = Clerk.auth.startHostedAuth()) {
            is ClerkResult.Success ->
                (result.value.user ?: Clerk.activeUser)?.toIdentity()
                    ?: throw AuthException("Sign-in is not finished. Please try again.")
            is ClerkResult.Failure ->
                if (result.throwable is HostedAuthCancellationException) null else throw AuthException(result.errorMessage)
        }
    }

    /** A fresh one-minute token proving who is signed in. */
    suspend fun sessionToken(): String {
        awaitReady()
        return when (val result = Clerk.auth.getToken()) {
            is ClerkResult.Success -> result.value
            is ClerkResult.Failure -> throw AuthException("Your sign-in has expired. Sign out and sign in again.")
        }
    }

    suspend fun signOut() {
        if (isConfigured) Clerk.auth.signOut()
    }

    private suspend fun awaitReady() {
        withTimeoutOrNull(READY_TIMEOUT_MS) { Clerk.isInitialized.first { it } }
            ?: throw AuthException("Can't reach the sign-in service. Check your internet connection.")
    }

    private fun User.toIdentity(): ClerkIdentity {
        val fullName = listOfNotNull(firstName, lastName).joinToString(" ").trim()
        val fallback = username ?: primaryEmailAddress?.emailAddress?.substringBefore('@') ?: "SignOwn user"
        return ClerkIdentity(id, fullName.ifBlank { fallback })
    }
}
