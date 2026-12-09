package com.nexo.presentation.screen.settings

import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.nexo.feature.settings.R
import com.nexo.ui.components.molecules.NexoSettingsIcon
import com.nexo.ui.components.molecules.NexoSettingsSubPage
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.theme.nexoColors

@Composable
fun SyncScreen(
    onBack: () -> Unit,
    pendingCount: Int,
    lastSyncedAtMillis: Long?,
    discardedCount: Int = 0,
    clockOffMinutes: Long? = null,
    onViewLogs: (() -> Unit)? = null,
    driveUploadsWaiting: Int = 0,
    isDriveConnected: Boolean = true,
    onConnectDrive: () -> Unit = {},
) {
    val context = LocalContext.current
    // Resolved in composition: `context.getString` inside a click lambda is what
    // `LocalContextGetResourceValueCall` flags. A Toast fires outside composition,
    // so the string is read here and captured by the lambda instead.
    val logViewerLabel = stringResource(R.string.debug_settings_log_viewer)

    NexoSettingsSubPage(
        title = stringResource(R.string.settings_sync_title),
        onBack = onBack,
    ) {
        val colors = nexoColors
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Brush.linearGradient(listOf(colors.primary.copy(alpha = 0.20f), colors.surface)))
                        .border(1.dp, colors.borderSubtle, RoundedCornerShape(18.dp))
                        .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    NexoSettingsIcon(icon = NexoIcons.CloudSync)
                    Text(
                        text = stringResource(R.string.sync_card_status_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                }
                SyncFact(label = stringResource(R.string.sync_last_sync_label), value = lastSyncedText(lastSyncedAtMillis))
                SyncFact(
                    label = stringResource(R.string.sync_outbox_label),
                    value = pluralStringResource(R.plurals.sync_outbox_count, pendingCount, pendingCount),
                )
                if (discardedCount > 0) {
                    Text(
                        text = pluralStringResource(R.plurals.sync_discarded_count, discardedCount, discardedCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (driveUploadsWaiting > 0) {
                DriveUploadsWarning(
                    waiting = driveUploadsWaiting,
                    isDriveConnected = isDriveConnected,
                    onConnectDrive = onConnectDrive,
                )
            }

            if (clockOffMinutes != null) {
                Text(
                    text = stringResource(R.string.sync_clock_off_warning, clockOffMinutes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.errorContainer)
                            .padding(14.dp),
                )
            }

            OutlinedButton(
                onClick = {
                    if (onViewLogs != null) {
                        onViewLogs()
                    } else {
                        Toast.makeText(context, logViewerLabel, Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(text = stringResource(R.string.sync_action_view_logs), fontWeight = FontWeight.SemiBold)
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DriveUploadsWarning(
    waiting: Int,
    isDriveConnected: Boolean,
    onConnectDrive: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = pluralStringResource(R.plurals.sync_drive_books_waiting, waiting, waiting),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        if (!isDriveConnected) {
            Text(
                text = stringResource(R.string.sync_drive_not_connected),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Button(
                onClick = onConnectDrive,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(text = stringResource(R.string.sync_drive_connect), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun lastSyncedText(lastSyncedAtMillis: Long?): String {
    if (lastSyncedAtMillis == null) return stringResource(R.string.sync_last_synced_never)
    val now = System.currentTimeMillis()
    // Under a minute, or a marker slightly ahead of this clock, reads as "just now"
    // rather than "0 minutes ago" / "in 1 minute".
    return if (now - lastSyncedAtMillis < DateUtils.MINUTE_IN_MILLIS) {
        stringResource(R.string.sync_last_synced_just_now)
    } else {
        DateUtils.getRelativeTimeSpanString(lastSyncedAtMillis, now, DateUtils.MINUTE_IN_MILLIS).toString()
    }
}

@Composable
private fun SyncFact(
    label: String,
    value: String,
) {
    val colors = nexoColors
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
        Text(text = value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
    }
}

@Preview(showBackground = true)
@Composable
private fun SyncScreenDarkPreview() {
    NexoTheme(darkTheme = true) {
        SyncScreen(onBack = {}, pendingCount = 2, lastSyncedAtMillis = null, discardedCount = 3, clockOffMinutes = 7)
    }
}

@Preview(showBackground = true)
@Composable
private fun SyncScreenLightPreview() {
    NexoTheme(darkTheme = false) {
        SyncScreen(onBack = {}, pendingCount = 0, lastSyncedAtMillis = null)
    }
}
