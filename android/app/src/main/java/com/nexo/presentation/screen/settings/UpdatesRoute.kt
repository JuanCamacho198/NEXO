package com.nexo.presentation.screen.settings

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.domain.update.UpdateUiState
import com.nexo.presentation.viewmodel.UpdateViewModel

@Composable
fun UpdatesRoute(
    viewModel: UpdateViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val check by viewModel.uiState.collectAsStateWithLifecycle()
    val download by viewModel.download.collectAsStateWithLifecycle()
    val wifiBlocked by viewModel.wifiBlocked.collectAsStateWithLifecycle()
    val permissionGranted by viewModel.installPermissionGranted.collectAsStateWithLifecycle()
    val wifiOnly by viewModel.wifiOnlyDownloads.collectAsStateWithLifecycle()
    val autoCheck by viewModel.autoCheckEnabled.collectAsStateWithLifecycle()
    val lastChecked by viewModel.lastCheckedAtEpochMs.collectAsStateWithLifecycle()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME, lifecycleOwner = LocalLifecycleOwner.current) {
        viewModel.onResume()
    }
    LaunchedEffect(Unit) {
        if (viewModel.isFeedEnabled() && viewModel.uiState.value is UpdateUiState.Idle) {
            viewModel.checkManually(openPrompt = false)
        }
    }

    val state =
        UpdatesScreenState(
            installedVersion = com.nexo.BuildConfig.VERSION_NAME,
            feedEnabled = viewModel.isFeedEnabled(),
            check = check,
            lastCheckedAtEpochMs = lastChecked,
            nowEpochMs = System.currentTimeMillis(),
            panel = updatesPanel(check, download, wifiBlocked),
            permissionGranted = permissionGranted,
            wifiOnly = wifiOnly,
            autoCheck = autoCheck,
        )
    val actions =
        remember(viewModel) {
            UpdatesScreenActions(
                onBack = onBack,
                onCheck = { viewModel.checkManually(openPrompt = false) },
                onDownload = viewModel::updateNow,
                onCancel = viewModel::cancelDownload,
                onRetry = viewModel::retryDownload,
                onInstall = viewModel::installNow,
                onOpenPermissionSettings = viewModel::openInstallPermissionSettings,
                onWifiOnlyChange = viewModel::setWifiOnly,
                onAutoCheckChange = viewModel::setAutoCheck,
                onOpenUrl = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) } },
            )
        }
    UpdatesScreen(state = state, actions = actions)
}
