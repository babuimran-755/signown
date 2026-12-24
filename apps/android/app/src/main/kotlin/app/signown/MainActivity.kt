package app.signown

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.fragment.app.FragmentActivity
import app.signown.ui.SignOwnTheme
import app.signown.ui.SignOwnViewModel
import app.signown.ui.screens.AuthScreen
import app.signown.ui.screens.CaptureSignatureScreen
import app.signown.ui.screens.HistoryScreen
import app.signown.ui.screens.SignPdfScreen
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val viewModel: SignOwnViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SignOwnTheme {
                SignOwnApp(activity = this, viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun SignOwnApp(activity: FragmentActivity, viewModel: SignOwnViewModel) {
    val state by viewModel.state.collectAsState()
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }

    LaunchedEffect(state.message, state.error) {
        val text = state.error ?: state.message
        if (text != null) {
            snackbarHost.showSnackbar(text)
            viewModel.clearNotices()
        }
    }

    val startGoogleSignIn: () -> Unit = {
        val serverClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID
        if (serverClientId.isBlank()) {
            scope.launch {
                snackbarHost.showSnackbar("Set SIGNOWN_GOOGLE_WEB_CLIENT_ID in gradle.properties first.")
            }
        } else {
            scope.launch {
                runCatching {
                    val manager = CredentialManager.create(activity)
                    val googleOption = GetGoogleIdOption.Builder()
                        .setFilterByAuthorizedAccounts(false)
                        .setServerClientId(serverClientId)
                        .build()
                    val req = GetCredentialRequest.Builder().addCredentialOption(googleOption).build()
                    val res = manager.getCredential(activity, req)
                    val cred = GoogleIdTokenCredential.createFrom(res.credential.data)
                    viewModel.signInWithGoogleIdToken(cred.idToken)
                }.onFailure { err ->
                    snackbarHost.showSnackbar(err.message ?: "Google Sign-In cancelled.")
                }
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHost) },
        bottomBar = {
            if (state.isSignedIn && state.activeKeyId != null) {
                NavigationBar {
                    NavigationBarItem(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        icon = { Icon(Icons.Default.Description, contentDescription = "Sign") },
                        label = { Text("Sign PDF") },
                    )
                    NavigationBarItem(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        icon = { Icon(Icons.Default.CameraAlt, contentDescription = "Capture") },
                        label = { Text("Signature") },
                    )
                    NavigationBarItem(
                        selected = tab == 2,
                        onClick = {
                            tab = 2
                            viewModel.refreshAccountData()
                        },
                        icon = { Icon(Icons.Default.History, contentDescription = "History") },
                        label = { Text("History") },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (state.isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Box(modifier = Modifier.weight(1f)) {
                if (!state.isSignedIn || state.activeKeyId == null) {
                    AuthScreen(
                        state = state,
                        onGoogleSignIn = startGoogleSignIn,
                        onEnrollDevice = { viewModel.enrollDeviceKey(activity) },
                    )
                } else {
                    when (tab) {
                        0 -> SignPdfScreen(
                            state = state,
                            onSignPdf = { file, sigPlace, qrPlace, embedCms ->
                                viewModel.signPdf(activity, file, sigPlace, qrPlace, embedCms = embedCms)
                            },
                        )
                        1 -> CaptureSignatureScreen(
                            state = state,
                            onRefreshCode = viewModel::refreshCaptureCode,
                            onSelectInk = viewModel::selectInkPreset,
                            onPhotoSelected = viewModel::processAndSaveSignature,
                        )
                        else -> HistoryScreen(
                            state = state,
                            onRefresh = viewModel::refreshAccountData,
                            onRevokeKey = viewModel::revokeKey,
                            onWithdrawRecord = { id -> viewModel.withdrawRecord(id) },
                            onSignOut = viewModel::signOut,
                        )
                    }
                }
            }
        }
    }
}
