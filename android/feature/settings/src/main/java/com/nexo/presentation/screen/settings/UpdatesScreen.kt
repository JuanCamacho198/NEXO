package com.nexo.presentation.screen.settings

import android.text.format.DateUtils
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.domain.update.UpdateCandidate
import com.nexo.domain.update.UpdateDownloadError
import com.nexo.domain.update.UpdateErrorKind
import com.nexo.domain.update.UpdateUiState
import com.nexo.feature.settings.R
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.atoms.NexoProgressBar
import com.nexo.ui.components.molecules.NexoSettingsDivider
import com.nexo.ui.components.molecules.NexoSettingsNavRow
import com.nexo.ui.components.molecules.NexoSettingsSection
import com.nexo.ui.components.molecules.NexoSettingsSubPage
import com.nexo.ui.components.molecules.NexoSettingsSwitchRow
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors
import java.util.Locale

const val RELEASES_PAGE_URL = "https://github.com/JuanCamacho198/NEXO/releases"
const val RELEASE_TAG_URL = "https://github.com/JuanCamacho198/NEXO/releases/tag/android-v"
private const val BYTES_PER_MB = 1024.0 * 1024.0
private const val COLLAPSED_HIGHLIGHTS = 4

data class UpdatesScreenState(
    val installedVersion: String,
    val feedEnabled: Boolean,
    val check: UpdateUiState,
    val lastCheckedAtEpochMs: Long?,
    val nowEpochMs: Long,
    val panel: UpdatesPanel,
    val permissionGranted: Boolean,
    val wifiOnly: Boolean,
    val autoCheck: Boolean,
)

data class UpdatesScreenActions(
    val onBack: () -> Unit,
    val onCheck: () -> Unit,
    val onDownload: () -> Unit,
    val onCancel: () -> Unit,
    val onRetry: () -> Unit,
    val onInstall: () -> Unit,
    val onOpenPermissionSettings: () -> Unit,
    val onWifiOnlyChange: (Boolean) -> Unit,
    val onAutoCheckChange: (Boolean) -> Unit,
    val onOpenUrl: (String) -> Unit,
)

@Composable
fun UpdatesScreen(
    state: UpdatesScreenState,
    actions: UpdatesScreenActions,
) {
    NexoSettingsSubPage(title = stringResource(R.string.updates_title), onBack = actions.onBack) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            UpdatesHeader(state, actions)
            UpdatesPanelCard(state.panel, actions)
            NexoSettingsSection {
                PermissionRow(state.permissionGranted, actions.onOpenPermissionSettings)
                NexoSettingsDivider()
                NexoSettingsSwitchRow(
                    label = stringResource(R.string.updates_wifi_only),
                    checked = state.wifiOnly,
                    onCheckedChange = actions.onWifiOnlyChange,
                    icon = NexoIcons.CloudDownload,
                )
                NexoSettingsDivider()
                NexoSettingsSwitchRow(
                    label = stringResource(R.string.updates_auto_check),
                    checked = state.autoCheck,
                    onCheckedChange = actions.onAutoCheckChange,
                    icon = NexoIcons.Info,
                )
                NexoSettingsDivider()
                NexoSettingsNavRow(
                    label = stringResource(R.string.updates_all_releases),
                    onClick = { actions.onOpenUrl(RELEASES_PAGE_URL) },
                    icon = NexoIcons.LibraryBooks,
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun UpdatesHeader(
    state: UpdatesScreenState,
    actions: UpdatesScreenActions,
) {
    val colors = nexoColors
    val checking = state.check is UpdateUiState.Checking
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.updates_version_header, state.installedVersion),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.ExtraBold,
            color = colors.textPrimary,
        )
        Text(
            text = headerStatus(state),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.textPrimary,
        )
        val checkedAt = state.lastCheckedAtEpochMs
        if (checkedAt != null && state.check is UpdateUiState.UpToDate) {
            val relative = DateUtils.getRelativeTimeSpanString(checkedAt, state.nowEpochMs, DateUtils.MINUTE_IN_MILLIS).toString()
            Text(
                text = stringResource(R.string.updates_checked_ago, relative),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        if (state.feedEnabled) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NexoButton(
                    text = stringResource(R.string.update_check),
                    onClick = actions.onCheck,
                    variant = NexoButtonVariant.TONAL,
                    enabled = !checking,
                )
                if (checking) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
private fun headerStatus(state: UpdatesScreenState): String =
    when (val check = state.check) {
        is UpdateUiState.Checking -> stringResource(R.string.update_checking)
        is UpdateUiState.UpToDate -> stringResource(R.string.update_up_to_date)
        is UpdateUiState.Available -> stringResource(R.string.updates_status_available, check.candidate.version)
        is UpdateUiState.Error ->
            when (check.kind) {
                UpdateErrorKind.OFFLINE -> stringResource(R.string.updates_status_offline)
                UpdateErrorKind.MANAGED_INSTALL -> stringResource(R.string.update_error_managed_install)
                UpdateErrorKind.UNREACHABLE, UpdateErrorKind.MALFORMED -> stringResource(R.string.updates_status_failed)
            }
        is UpdateUiState.Idle ->
            stringResource(if (state.feedEnabled) R.string.updates_status_idle else R.string.updates_not_configured)
    }

@Composable
private fun UpdatesPanelCard(
    panel: UpdatesPanel,
    actions: UpdatesScreenActions,
) {
    if (panel is UpdatesPanel.Hidden) return
    val colors = nexoColors
    val candidate = panel.candidate()
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(colors.surface)
                .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.updates_status_available, candidate.version),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
        )
        val meta = metaLine(candidate)
        if (meta.isNotBlank()) {
            Text(meta, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        }
        ReleaseNotes(candidate, actions.onOpenUrl)
        when (panel) {
            is UpdatesPanel.Offer -> {
                if (panel.wifiBlocked) {
                    Text(stringResource(R.string.updates_wifi_blocked), style = MaterialTheme.typography.bodyMedium, color = colors.accentOrange)
                }
                NexoButton(text = stringResource(R.string.updates_download_install), onClick = actions.onDownload, modifier = Modifier.fillMaxWidth())
            }
            is UpdatesPanel.Downloading -> {
                DownloadProgress(panel.downloadedBytes, panel.totalBytes)
                NexoButton(
                    text = stringResource(R.string.updates_cancel),
                    onClick = actions.onCancel,
                    variant = NexoButtonVariant.OUTLINED,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            is UpdatesPanel.Stalled -> {
                Text(stringResource(R.string.updates_stalled), style = MaterialTheme.typography.bodyMedium, color = colors.accentOrange)
                RetryAndCancel(actions)
            }
            is UpdatesPanel.Failed -> {
                Text(failureMessage(panel.error), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                RetryAndCancel(actions)
            }
            is UpdatesPanel.Ready -> {
                Text(stringResource(R.string.updates_ready), style = MaterialTheme.typography.bodyMedium, color = colors.accentGreen)
                NexoButton(text = stringResource(R.string.updates_install_now), onClick = actions.onInstall, modifier = Modifier.fillMaxWidth())
            }
            UpdatesPanel.Hidden -> Unit
        }
    }
}

private fun UpdatesPanel.candidate(): UpdateCandidate =
    when (this) {
        is UpdatesPanel.Offer -> candidate
        is UpdatesPanel.Downloading -> candidate
        is UpdatesPanel.Stalled -> candidate
        is UpdatesPanel.Failed -> candidate
        is UpdatesPanel.Ready -> candidate
        UpdatesPanel.Hidden -> error("Hidden has no candidate")
    }

@Composable
private fun metaLine(candidate: UpdateCandidate): String {
    val date = candidate.publishedAt.take(ISO_DATE_LENGTH)
    if (candidate.sizeBytes <= 0) return date
    val size = megabytes(candidate.sizeBytes)
    return if (date.isBlank()) "$size MB" else stringResource(R.string.updates_size_date, size, date)
}

@Composable
private fun ReleaseNotes(
    candidate: UpdateCandidate,
    onOpenUrl: (String) -> Unit,
) {
    val colors = nexoColors
    var expanded by rememberSaveable(candidate.version) { mutableStateOf(false) }
    val highlights = candidate.highlights
    Text(
        text = stringResource(R.string.update_whats_new),
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = colors.textPrimary,
    )
    if (highlights.isEmpty()) {
        Text(stringResource(R.string.update_generic_notes), style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
    } else {
        val shown = if (expanded) highlights else highlights.take(COLLAPSED_HIGHLIGHTS)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            shown.forEach { highlight ->
                Row {
                    Box(modifier = Modifier.padding(top = 8.dp).size(5.dp).background(colors.accentOrange, CircleShape))
                    Spacer(modifier = Modifier.size(10.dp))
                    Text(highlight, style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (highlights.size > COLLAPSED_HIGHLIGHTS) {
            TextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.updates_show_less else R.string.updates_show_more))
            }
        }
    }
    TextButton(onClick = { onOpenUrl(RELEASE_TAG_URL + candidate.version) }) {
        Text(stringResource(R.string.update_full_notes))
    }
}

@Composable
private fun DownloadProgress(
    downloadedBytes: Long,
    totalBytes: Long?,
) {
    val colors = nexoColors
    val percent =
        com.nexo.domain.update
            .percentOf(downloadedBytes, totalBytes)
    val description = stringResource(R.string.updates_progress_description)
    val progressModifier =
        Modifier.fillMaxWidth().semantics {
            contentDescription = description
            if (percent != null) progressBarRangeInfo = ProgressBarRangeInfo(percent / 100f, 0f..1f)
        }
    if (percent == null) {
        NexoProgressBar(modifier = progressModifier)
    } else {
        NexoProgressBar(
            progress = percent / 100f,
            showPercentage = false,
            modifier = progressModifier,
        )
    }
    val startedAt = remember { mutableLongStateOf(0L) }
    val startBytes = remember { mutableLongStateOf(downloadedBytes) }
    val now = remember { mutableLongStateOf(0L) }
    LaunchedEffect(downloadedBytes) {
        val time = System.currentTimeMillis()
        if (startedAt.longValue == 0L) startedAt.longValue = time
        now.longValue = time
    }
    val eta = remainingSeconds(downloadedBytes, totalBytes, now.longValue - startedAt.longValue, startBytes.longValue)
    val line =
        if (totalBytes != null && percent != null) {
            stringResource(R.string.updates_progress_line, megabytes(downloadedBytes), megabytes(totalBytes), percent)
        } else {
            stringResource(R.string.updates_progress_line_unknown, megabytes(downloadedBytes))
        }
    val etaText =
        eta?.let {
            if (it >= SECONDS_PER_MINUTE) {
                stringResource(R.string.updates_eta_minutes, ((it + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE).toInt())
            } else {
                stringResource(R.string.updates_eta_seconds, it.toInt())
            }
        }
    Text(
        text = if (etaText == null) line else "$line · $etaText",
        style = MaterialTheme.typography.bodySmall,
        color = colors.textSecondary,
    )
}

@Composable
private fun RetryAndCancel(actions: UpdatesScreenActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        NexoButton(text = stringResource(R.string.updates_retry), onClick = actions.onRetry)
        NexoButton(text = stringResource(R.string.updates_cancel), onClick = actions.onCancel, variant = NexoButtonVariant.OUTLINED)
    }
}

@Composable
private fun failureMessage(error: UpdateDownloadError): String =
    stringResource(
        when (error) {
            UpdateDownloadError.OFFLINE -> R.string.updates_error_offline
            UpdateDownloadError.NO_SPACE -> R.string.updates_error_no_space
            UpdateDownloadError.CORRUPT -> R.string.updates_error_corrupt
            UpdateDownloadError.SERVER -> R.string.updates_error_server
        },
    )

@Composable
private fun PermissionRow(
    granted: Boolean,
    onOpenSettings: () -> Unit,
) {
    val colors = nexoColors
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.updates_perm_title),
                style = MaterialTheme.typography.bodyLarge,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            val chipColor = if (granted) colors.accentGreen else colors.accentOrange
            Text(
                text = stringResource(if (granted) R.string.updates_perm_allowed else R.string.updates_perm_denied),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = chipColor,
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(chipColor.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        Text(
            text = stringResource(R.string.updates_perm_why),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
        )
        NexoButton(
            text = stringResource(R.string.update_open_settings),
            onClick = onOpenSettings,
            variant = NexoButtonVariant.TONAL,
        )
    }
}

private fun megabytes(bytes: Long): String = String.format(Locale.getDefault(), "%.1f", bytes / BYTES_PER_MB)

private const val ISO_DATE_LENGTH = 10
private const val SECONDS_PER_MINUTE = 60L
