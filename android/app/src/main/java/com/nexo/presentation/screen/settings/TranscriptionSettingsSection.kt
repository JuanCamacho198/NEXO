package com.nexo.presentation.screen.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.data.audiobook.TranscriptionDownloadState
import com.nexo.data.audiobook.TranscriptionModelManager
import com.nexo.data.audiobook.TranscriptionModelStatus
import com.nexo.presentation.feature.audiobook.TranscriptionPreferences
import com.nexo.presentation.feature.audiobook.isLocalTranscriptionAvailable
import com.nexo.presentation.feature.audiobook.transcriptionEngineForModel
import com.nexo.ui.theme.nexoColors
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TranscriptionSettingsEntryPoint {
    fun transcriptionModelManager(): TranscriptionModelManager
}

private const val BYTES_PER_MEGABYTE = 1_048_576.0

@Composable
fun SyncedTranscriptsSection() {
    val colors = nexoColors
    val context = LocalContext.current
    val manager =
        remember(context) {
            EntryPointAccessors
                .fromApplication(context.applicationContext, TranscriptionSettingsEntryPoint::class.java)
                .transcriptionModelManager()
        }
    val preferences = remember(context) { TranscriptionPreferences(context) }
    val localTranscriptionAvailable = remember { isLocalTranscriptionAvailable() }
    val scope = rememberCoroutineScope()
    var statuses by remember { mutableStateOf<List<TranscriptionModelStatus>>(emptyList()) }
    var activeModelId by remember { mutableStateOf(preferences.activeModelId()) }
    var downloadingModelId by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0f) }
    var failedModelId by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(manager) {
        statuses = manager.statuses()
    }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(colors.surface)
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_transcription_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
        )
        if (!localTranscriptionAvailable) {
            Text(
                text = stringResource(R.string.settings_transcription_android_notice),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
            val installedStatuses = statuses.filter { it.installed || it.sizeBytes > 0L }
            installedStatuses.forEach { status ->
                val model = status.model
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceVariant.copy(alpha = 0.6f))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = model.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colors.textPrimary,
                        )
                        Text(
                            text =
                                stringResource(
                                    R.string.settings_transcription_installed,
                                    formatModelSize(status.sizeBytes),
                                ),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                        )
                    }
                    TextButton(
                        onClick = {
                            scope.launch {
                                manager.deleteModel(model.id)
                                statuses = manager.statuses()
                            }
                        },
                    ) {
                        Text(stringResource(R.string.settings_transcription_delete))
                    }
                }
            }
        } else {
            Text(
                text = stringResource(R.string.settings_transcription_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
            statuses.forEach { status ->
                val model = status.model
                val engineAvailable = transcriptionEngineForModel(model.engine).isAvailable()
                if (!engineAvailable && !status.installed) return@forEach
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = engineAvailable) {
                                    preferences.setActiveModelId(model.id)
                                    activeModelId = model.id
                                },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = model.id == activeModelId,
                            enabled = engineAvailable,
                            onClick = {
                                preferences.setActiveModelId(model.id)
                                activeModelId = model.id
                            },
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = model.label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (model.id == activeModelId) FontWeight.SemiBold else FontWeight.Normal,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = model.languages.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        }
                        Text(
                            text =
                                if (status.installed) {
                                    stringResource(
                                        R.string.settings_transcription_installed,
                                        formatModelSize(status.sizeBytes),
                                    )
                                } else {
                                    stringResource(
                                        R.string.settings_transcription_size,
                                        formatModelSize(model.approxSizeBytes),
                                    )
                                },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (status.installed) colors.accentGreen else colors.textSecondary,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when {
                            downloadingModelId == model.id -> {
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.weight(1f),
                                    color = colors.accentOrange,
                                    trackColor = colors.borderSubtle,
                                )
                                Text(
                                    text = stringResource(R.string.settings_transcription_downloading, (progress * 100).toInt()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                )
                                TextButton(
                                    onClick = {
                                        downloadJob?.cancel()
                                        downloadJob = null
                                        downloadingModelId = null
                                        scope.launch { statuses = manager.statuses() }
                                    },
                                ) {
                                    Text(stringResource(R.string.settings_transcription_cancel))
                                }
                            }

                            status.installed -> {
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            manager.deleteModel(model.id)
                                            statuses = manager.statuses()
                                        }
                                    },
                                ) {
                                    Text(stringResource(R.string.settings_transcription_delete))
                                }
                            }

                            engineAvailable -> {
                                TextButton(
                                    onClick = {
                                        failedModelId = null
                                        progress = 0f
                                        downloadingModelId = model.id
                                        downloadJob =
                                            scope.launch {
                                                try {
                                                    manager.download(model.id).collect { state ->
                                                        when (state) {
                                                            is TranscriptionDownloadState.Downloading -> {
                                                                progress = state.fraction
                                                            }

                                                            is TranscriptionDownloadState.Success -> {
                                                                statuses = manager.statuses()
                                                            }

                                                            is TranscriptionDownloadState.Failed -> {
                                                                failedModelId = model.id
                                                            }
                                                        }
                                                    }
                                                } finally {
                                                    downloadingModelId = null
                                                    downloadJob = null
                                                    statuses = manager.statuses()
                                                }
                                            }
                                    },
                                ) {
                                    Text(stringResource(R.string.settings_transcription_download))
                                }
                            }
                        }
                    }
                    if (failedModelId == model.id) {
                        Text(
                            text = stringResource(R.string.settings_transcription_failed),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.errorSoft,
                            modifier = Modifier.padding(start = 48.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun formatModelSize(bytes: Long): String = String.format(Locale.US, "%.0f MB", bytes / BYTES_PER_MEGABYTE)
