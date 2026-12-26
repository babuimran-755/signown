package app.signown.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.signown.crypto.ProfileKind
import app.signown.ui.SignOwnUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private class Confirmation(val title: String, val text: String, val action: String, val onConfirm: () -> Unit)

@Composable
fun HistoryScreen(
    state: SignOwnUiState,
    onRevokeKey: (String) -> Unit,
    onWithdrawRecord: (String) -> Unit,
    onSignOut: () -> Unit,
    onErase: () -> Unit,
) {
    val format = remember { SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()) }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { Text("History and account", style = MaterialTheme.typography.headlineSmall) }
        item {
            val account = if (state.profile?.kind == ProfileKind.CLERK) "Signed in" else "This phone only"
            InfoCard(state.profile?.name.orEmpty(), "$account · ${state.authorizationMethod.title}")
        }

        item { Text("Signed on this phone", style = MaterialTheme.typography.titleMedium) }
        if (state.signingLog.isEmpty()) item { Text("Nothing signed yet.") }
        items(state.signingLog) { entry ->
            InfoCard(
                title = entry.documentName,
                detail = "${format.format(Date(entry.signedAt))}\n${entry.reason}",
                code = "SHA-256 ${entry.sha256}",
            )
        }

        if (state.ledgerAvailable) {
            item { Text("Public QR records", style = MaterialTheme.typography.titleMedium) }
            if (state.records.isEmpty()) item { Text("No public records yet.") }
            items(state.records) { record ->
                InfoCard(
                    title = record.recordId,
                    detail = "${format.format(Date(record.signedAt))} · ${record.status.lowercase()}",
                    action = "Withdraw".takeIf { record.status == "VALID" },
                    onAction = {
                        confirmation = Confirmation(
                            "Withdraw this record?",
                            "Everyone who scans its QR code will see that you withdrew it. This cannot be undone.",
                            "Withdraw",
                        ) { onWithdrawRecord(record.recordId) }
                    },
                )
            }
            item { Text("Linked phones", style = MaterialTheme.typography.titleMedium) }
            items(state.keys) { key ->
                InfoCard(
                    title = key.deviceLabel,
                    detail = "${key.hardwareBacked} · ${key.status.lowercase()}",
                    code = key.fingerprint.take(16),
                    action = "Revoke".takeIf { key.status == "ACTIVE" },
                    onAction = {
                        confirmation = Confirmation(
                            "Revoke ${key.deviceLabel}?",
                            "It can no longer publish records. Documents it signed before stay valid. This cannot be undone.",
                            "Revoke",
                        ) { onRevokeKey(key.keyId) }
                    },
                )
            }
        }

        item {
            OutlinedButton(onClick = onSignOut, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
                Text("Sign out")
            }
        }
        item {
            Text(
                "Signing out keeps your encrypted signature and stamp on this phone for next time.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            TextButton(
                enabled = !state.isBusy,
                onClick = {
                    confirmation = Confirmation(
                        "Erase everything?",
                        "Your signature, stamp, signing key and history are deleted from this phone. There is no backup.",
                        "Erase",
                        onErase,
                    )
                },
            ) { Text("Erase my signature, stamp and key", color = MaterialTheme.colorScheme.error) }
        }
    }

    confirmation?.let { asked ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(asked.title) },
            text = { Text(asked.text) },
            confirmButton = {
                TextButton(onClick = {
                    confirmation = null
                    asked.onConfirm()
                }) { Text(asked.action) }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun InfoCard(
    title: String,
    detail: String,
    code: String? = null,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall)
                if (code != null) {
                    Text(code, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                }
            }
            if (action != null) TextButton(onClick = onAction) { Text(action) }
        }
    }
}
