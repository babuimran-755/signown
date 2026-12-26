package app.signown.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.signown.crypto.AuthorizationMethod
import app.signown.crypto.SignerProfile
import app.signown.ui.SignOwnUiState

/** Step 1: who you are. Step 2: how you approve each signature. */
@Composable
fun SetupScreen(
    state: SignOwnUiState,
    accountsAvailable: Boolean,
    onSignIn: () -> Unit,
    onUseOnThisPhone: (String) -> Unit,
    onCreateKey: (AuthorizationMethod) -> Unit,
    onSignOut: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            "SignOwn",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            "Sign PDFs with your own signature and stamp. Your signature, stamp, key and documents stay on this phone.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val profile = state.profile
        if (profile == null) {
            WhoAreYou(state.isBusy, accountsAvailable, onSignIn, onUseOnThisPhone)
        } else {
            HowToAuthorize(state.isBusy, profile, onCreateKey, onSignOut)
        }
    }
}

@Composable
private fun WhoAreYou(
    busy: Boolean,
    accountsAvailable: Boolean,
    onSignIn: () -> Unit,
    onUseOnThisPhone: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    if (accountsAvailable) {
        Button(onClick = onSignIn, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Sign in or create an account")
        }
        Text("or", modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Use on this phone only", style = MaterialTheme.typography.titleMedium)
            Text(
                "No account and no internet needed. Your name goes into every signature. Nobody checks it, " +
                    "so people who receive your PDFs have to know you.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(60) },
                label = { Text("Full name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = { onUseOnThisPhone(name) },
                enabled = !busy && name.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Continue") }
        }
    }
}

@Composable
private fun HowToAuthorize(
    busy: Boolean,
    profile: SignerProfile,
    onCreateKey: (AuthorizationMethod) -> Unit,
    onSignOut: () -> Unit,
) {
    var method by rememberSaveable { mutableStateOf(AuthorizationMethod.BIOMETRIC) }
    Text("Hello, ${profile.name}", style = MaterialTheme.typography.titleLarge)
    Text("How do you want to approve each signature?", style = MaterialTheme.typography.titleMedium)
    AuthorizationMethod.entries.filter { it.isSupported }.forEach { option ->
        Card(
            Modifier
                .fillMaxWidth()
                .selectable(selected = method == option, role = Role.RadioButton) { method = option },
        ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = method == option, onClick = null)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(option.title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        option.explanation,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    Button(onClick = { onCreateKey(method) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Text("Create my signing key")
    }
    TextButton(onClick = onSignOut, enabled = !busy) { Text("Not you? Go back") }
}

val AuthorizationMethod.title: String
    get() = when (this) {
        AuthorizationMethod.BIOMETRIC -> "Fingerprint only"
        AuthorizationMethod.BIOMETRIC_OR_SCREEN_LOCK -> "Fingerprint or screen lock"
    }

private val AuthorizationMethod.explanation: String
    get() = when (this) {
        AuthorizationMethod.BIOMETRIC ->
            "Safest. Adding a new fingerprint to the phone retires the key, so nobody can add theirs and sign as you."
        AuthorizationMethod.BIOMETRIC_OR_SCREEN_LOCK ->
            "Easiest. Anyone who knows this phone's PIN, pattern or password can sign as you."
    }
