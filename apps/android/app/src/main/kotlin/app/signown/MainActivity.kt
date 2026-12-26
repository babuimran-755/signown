package app.signown

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Draw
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.signown.data.ClerkAuth
import app.signown.ui.SignOwnTheme
import app.signown.ui.SignOwnViewModel
import app.signown.ui.screens.HistoryScreen
import app.signown.ui.screens.MarksScreen
import app.signown.ui.screens.SetupScreen
import app.signown.ui.screens.SignPdfScreen
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val viewModel: SignOwnViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) {
            // Keeps the signature out of screenshots, screen recordings and the recent-apps list.
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        setContent {
            SignOwnTheme {
                SignOwnApp(activity = this, viewModel = viewModel)
            }
        }
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    SIGN("Sign", Icons.Default.Description),
    MARKS("Signature & stamp", Icons.Default.Draw),
    HISTORY("History", Icons.Default.History),
}

@Composable
private fun SignOwnApp(activity: FragmentActivity, viewModel: SignOwnViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(Tab.SIGN) }
    val ready = state.profile != null && state.keyReady

    LaunchedEffect(state.message, state.error) {
        val text = state.error ?: state.message ?: return@LaunchedEffect
        snackbars.showSnackbar(text)
        viewModel.clearNotices()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbars) },
        bottomBar = {
            if (ready) {
                NavigationBar {
                    Tab.entries.forEach { item ->
                        NavigationBarItem(
                            selected = tab == item,
                            onClick = {
                                tab = item
                                if (item == Tab.HISTORY) viewModel.refreshRecords()
                            },
                            icon = { Icon(item.icon, contentDescription = null) },
                            label = { Text(item.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (state.isBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Box(Modifier.weight(1f)) {
                when {
                    !ready -> SetupScreen(
                        state = state,
                        accountsAvailable = ClerkAuth.isConfigured,
                        onSignIn = viewModel::signInWithClerk,
                        onUseOnThisPhone = viewModel::useOnThisPhone,
                        onCreateKey = { viewModel.createSigningKey(activity, it) },
                        onSignOut = viewModel::signOut,
                    )
                    tab == Tab.SIGN -> SignPdfScreen(
                        state = state,
                        onOpenPdf = viewModel::openPdf,
                        onSign = { plan, embed -> viewModel.signPdf(activity, plan, embed) },
                        onExport = viewModel::exportSigned,
                        onGoToMarks = { tab = Tab.MARKS },
                    )
                    tab == Tab.MARKS -> MarksScreen(
                        state = state,
                        onPicture = viewModel::loadPhoto,
                        onCancelPicture = viewModel::discardPhoto,
                        onSaveSignature = viewModel::saveSignature,
                        onSaveStampImage = viewModel::saveStampImage,
                        onSaveStampDesign = viewModel::saveStampDesign,
                        onDeleteSignature = viewModel::deleteSignature,
                        onDeleteStamp = viewModel::deleteStamp,
                        onProblem = { scope.launch { snackbars.showSnackbar(it) } },
                    )
                    else -> HistoryScreen(
                        state = state,
                        onRevokeKey = viewModel::revokeKey,
                        onWithdrawRecord = viewModel::withdrawRecord,
                        onSignOut = viewModel::signOut,
                        onErase = viewModel::eraseProfile,
                    )
                }
            }
        }
    }
}
