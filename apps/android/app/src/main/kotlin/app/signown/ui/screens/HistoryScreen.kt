package app.signown.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.signown.ui.SignOwnUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
    state: SignOwnUiState,
    onRefresh: () -> Unit,
    onRevokeKey: (String) -> Unit,
    onWithdrawRecord: (String) -> Unit,
    onSignOut: () -> Unit,
) {
    val fmt = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault())

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("History & Keys", style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onRefresh) { Text("Refresh") }
        }

        Text("Device Keys", style = MaterialTheme.typography.titleMedium)
        if (state.keys.isEmpty()) {
            Text("No keys enrolled yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            state.keys.forEach { k ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(k.deviceLabel, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${k.hardwareBacked} · ${k.fingerprint.take(12)} · ${k.status}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        if (k.status == "ACTIVE") {
                            TextButton(
                                onClick = { onRevokeKey(k.keyId) },
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error,
                                ),
                            ) {
                                Text("Revoke")
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider()
        Text("Signed PDF Records", style = MaterialTheme.typography.titleMedium)
        if (state.history.isEmpty()) {
            Text("No signed PDFs recorded yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            state.history.forEach { r ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                r.recordId,
                                style = MaterialTheme.typography.titleSmall,
                                fontFamily = FontFamily.Monospace,
                            )
                            Text(
                                "${fmt.format(Date(r.signedAt))} · ${r.status}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (r.status == "VALID") {
                            TextButton(onClick = { onWithdrawRecord(r.recordId) }) {
                                Text("Withdraw")
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider()
        OutlinedButton(onClick = onSignOut, modifier = Modifier.fillMaxWidth()) {
            Text("Sign Out")
        }
    }
}
