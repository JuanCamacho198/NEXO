package com.nexo.presentation.screen.settings

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.domain.update.UpdateCandidate
import com.nexo.domain.update.UpdateDownloadState
import com.nexo.domain.update.UpdateUiState
import com.nexo.domain.update.percentOf
import com.nexo.feature.settings.R
import com.nexo.presentation.viewmodel.UpdateViewModel
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.atoms.NexoProgressBar
import com.nexo.ui.theme.nexoColors
import java.util.Locale

/** Highlights listed before folding the rest into "and N more". */
private const val SHOWN_HIGHLIGHTS = 5
private const val RELEASE_PAGE = "https://github.com/JuanCamacho198/NEXO/releases/tag/android-v"
private const val BYTES_PER_MB = 1024.0 * 1024.0

/**
 * The update sheet. It opens only when the reader asks — the announcement's
 * action, the update notification, or a manual check in Settings > About — and
 * stays usable while the APK downloads.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateDialogHost(
    viewModel: UpdateViewModel,
    onShowDetails: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val promptVisible by viewModel.promptVisible.collectAsStateWithLifecycle()
    val meteredConsent by viewModel.meteredConsentPending.collectAsStateWithLifecycle()
    val installGuidance by viewModel.installGuidanceVisible.collectAsStateWithLifecycle()
    val permissionNeeded by viewModel.installPermissionNeeded.collectAsStateWithLifecycle()
    val download by viewModel.download.collectAsStateWithLifecycle()
    val wifiBlocked by viewModel.wifiBlocked.collectAsStateWithLifecycle()

    val available = state as? UpdateUiState.Available
    if (available != null && promptVisible) {
        ModalBottomSheet(
            onDismissRequest = viewModel::dismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        ) {
            UpdateSheetContent(
                candidate = available.candidate,
                download = download,
                permissionNeeded = permissionNeeded,
                wifiBlocked = wifiBlocked,
                onShowDetails = {
                    viewModel.dismiss()
                    onShowDetails()
                },
                onRetry = viewModel::retryDownload,
                onInstall = viewModel::installNow,
                onUpdateNow = viewModel::updateNow,
                onRemindLater = viewModel::remindLater,
                onOpenInstallSettings = viewModel::openInstallPermissionSettings,
            )
        }
    }

    if (meteredConsent) {
        AlertDialog(
            onDismissRequest = viewModel::dismissMeteredConsent,
            title = { Text(stringResource(R.string.update_available_title)) },
            text = { Text(stringResource(R.string.update_metered_consent)) },
            confirmButton = {
                TextButton(onClick = viewModel::confirmMeteredDownload) {
                    Text(stringResource(R.string.update_now))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissMeteredConsent) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (installGuidance) {
        AlertDialog(
            onDismissRequest = viewModel::dismissInstallGuidance,
            title = { Text(stringResource(R.string.update_available_title)) },
            text = { Text(stringResource(R.string.update_install_guidance)) },
            confirmButton = {
                TextButton(onClick = viewModel::dismissInstallGuidance) {
                    Text(stringResource(R.string.action_ok))
                }
            },
        )
    }
}

@Composable
private fun UpdateSheetContent(
    candidate: UpdateCandidate,
    download: UpdateDownloadState,
    permissionNeeded: Boolean,
    wifiBlocked: Boolean,
    onShowDetails: () -> Unit,
    onRetry: () -> Unit,
    onInstall: () -> Unit,
    onUpdateNow: () -> Unit,
    onRemindLater: () -> Unit,
    onOpenInstallSettings: () -> Unit,
) {
    val colors = nexoColors
    val context = LocalContext.current
    val shown = candidate.highlights.take(SHOWN_HIGHLIGHTS)
    val hidden = candidate.highlights.size - shown.size
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
        Text(
            text = stringResource(R.string.update_available_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.update_available_body, candidate.version),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
        )
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.update_whats_new),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (shown.isEmpty()) {
            Text(stringResource(R.string.update_generic_notes), style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                shown.forEach { highlight ->
                    Row {
                        Box(
                            modifier =
                                Modifier
                                    .padding(top = 8.dp)
                                    .size(5.dp)
                                    .background(colors.accentOrange, CircleShape),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(highlight, style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                    }
                }
                if (hidden > 0) {
                    Text(
                        text = pluralStringResource(R.plurals.update_more_changes, hidden, hidden),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
            }
        }
        TextButton(
            onClick = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, (RELEASE_PAGE + candidate.version).toUri()))
                }
            },
        ) {
            Text(stringResource(R.string.update_full_notes))
        }
        Spacer(modifier = Modifier.height(12.dp))
        when (download) {
            is UpdateDownloadState.Downloading -> DownloadProgressRow(download.downloadedBytes, download.totalBytes)
            is UpdateDownloadState.Stalled, is UpdateDownloadState.Failed -> {
                Text(
                    text = stringResource(R.string.updates_stalled),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textPrimary,
                )
                Spacer(modifier = Modifier.height(12.dp))
                NexoButton(text = stringResource(R.string.updates_retry), onClick = onRetry, modifier = Modifier.fillMaxWidth())
            }
            is UpdateDownloadState.Ready -> {
                Text(
                    text = stringResource(R.string.updates_ready),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textPrimary,
                )
                Spacer(modifier = Modifier.height(12.dp))
                NexoButton(text = stringResource(R.string.updates_install_now), onClick = onInstall, modifier = Modifier.fillMaxWidth())
            }
            UpdateDownloadState.Idle -> {
                if (permissionNeeded) {
                    Text(
                        text = stringResource(R.string.update_permission_needed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    NexoButton(
                        text = stringResource(R.string.update_open_settings),
                        onClick = onOpenInstallSettings,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (wifiBlocked) {
                    Text(
                        text = stringResource(R.string.updates_wifi_blocked),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                NexoButton(
                    text = stringResource(R.string.update_now),
                    onClick = onUpdateNow,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(4.dp))
                NexoButton(
                    text = stringResource(R.string.update_later),
                    onClick = onRemindLater,
                    variant = NexoButtonVariant.TEXT,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        TextButton(onClick = onShowDetails, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.updates_details))
        }
    }
}

@Composable
private fun DownloadProgressRow(
    downloadedBytes: Long,
    total: Long?,
) {
    val colors = nexoColors
    val percent = percentOf(downloadedBytes, total)
    val downloaded = megabytes(downloadedBytes)
    Column {
        if (percent == null) {
            NexoProgressBar(modifier = Modifier.fillMaxWidth())
        } else {
            NexoProgressBar(
                progress = percent / 100f,
                showPercentage = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text =
                if (total != null && percent != null) {
                    stringResource(R.string.update_progress, downloaded, megabytes(total), percent)
                } else {
                    stringResource(R.string.update_progress_unknown, downloaded)
                },
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
        )
    }
}

private fun megabytes(bytes: Long): String = String.format(Locale.getDefault(), "%.1f", bytes / BYTES_PER_MB)
