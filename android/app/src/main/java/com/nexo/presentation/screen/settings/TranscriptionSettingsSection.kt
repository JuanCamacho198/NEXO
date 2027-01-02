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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nexo.R
import com.nexo.data.audiobook.AsrPluginGateway
import com.nexo.data.audiobook.AsrPluginInstallState
import com.nexo.data.audiobook.AsrPluginInstaller
import com.nexo.data.audiobook.ParakeetTranscriptionEngine
import com.nexo.data.audiobook.TinyAsrTranscriptionEngine
import com.nexo.data.audiobook.TranscriptionDownloadState
import com.nexo.data.audiobook.TranscriptionModelManager
import com.nexo.data.audiobook.TranscriptionModelStatus
import com.nexo.data.audiobook.TranscriptionModels
import com.nexo.presentation.feature.audiobook.TranscriptionPreferences
import com.nexo.presentation.feature.audiobook.transcriptionEngineForModel
import com.nexo.ui.components.atoms.NexoProgressBar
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

    fun asrPluginGateway(): AsrPluginGateway

    fun asrPluginInstaller(): AsrPluginInstaller

    fun parakeetTranscriptionEngine(): ParakeetTranscriptionEngine

    fun tinyAsrTranscriptionEngine(): TinyAsrTranscriptionEngine
}

private const val BYTES_PER_MEGABYTE = 1_048_576.0

@Composable
fun SyncedTranscriptsSection() {
    val colors = nexoColors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val entryPoint =
        remember(context) {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                TranscriptionSettingsEntryPoint::class.java,
            )
        }
    val manager = remember(entryPoint) { entryPoint.transcriptionModelManager() }
    val pluginGateway = remember(entryPoint) { entryPoint.asrPluginGateway() }
    val pluginInstaller = remember(entryPoint) { entryPoint.asrPluginInstaller() }
    val parakeetEngine = remember(entryPoint) { entryPoint.parakeetTranscriptionEngine() }
    val tinyAsrEngine = remember(entryPoint) { entryPoint.tinyAsrTranscriptionEngine() }
    val preferences = remember(context) { TranscriptionPreferences(context) }
    val scope = rememberCoroutineScope()

    var pluginInstalled by remember(pluginGateway) { mutableStateOf(pluginGateway.isPluginInstalled()) }
    var pluginInstallState by remember { mutableStateOf<AsrPluginInstallState>(AsrPluginInstallState.Idle) }
    var pendingPermissionInstall by remember { mutableStateOf(false) }
    var pluginDownloadJob by remember { mutableStateOf<Job?>(null) }

    var statuses by remember { mutableStateOf<List<TranscriptionModelStatus>>(emptyList()) }
    var activeModelId by remember { mutableStateOf(preferences.activeModelId()) }
    var downloadingModelId by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0f) }
    var failedModelId by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    fun refreshState() {
        val installedNow = pluginGateway.isPluginInstalled()
        pluginInstalled = installedNow
        if (installedNow) {
            pluginInstallState = AsrPluginInstallState.Idle
            pendingPermissionInstall = false
            val currentModel = TranscriptionModels.resolveOrDefault(activeModelId)
            if (!transcriptionEngineForModel(currentModel.engine, parakeetEngine, tinyAsrEngine).isAvailable()) {
                preferences.setActiveModelId(TranscriptionModels.TINYASR_MODEL_ID)
                activeModelId = TranscriptionModels.TINYASR_MODEL_ID
            }
        } else if (pendingPermissionInstall && pluginInstaller.canRequestPackageInstalls()) {
            pendingPermissionInstall = false
            val apk = pluginInstaller.apkFile()
            if (apk.isFile) {
                pluginInstallState = AsrPluginInstallState.ReadyToInstall(apk)
                pluginInstaller.launchInstall(apk)
            }
        }
        scope.launch {
            statuses = sortTranscriptionStatuses(manager.statuses())
        }
    }

    LaunchedEffect(manager, pluginInstalled) {
        if (pluginInstalled) {
            val currentModel = TranscriptionModels.resolveOrDefault(activeModelId)
            if (!transcriptionEngineForModel(currentModel.engine, parakeetEngine, tinyAsrEngine).isAvailable()) {
                preferences.setActiveModelId(TranscriptionModels.TINYASR_MODEL_ID)
                activeModelId = TranscriptionModels.TINYASR_MODEL_ID
            }
        }
        statuses = sortTranscriptionStatuses(manager.statuses())
    }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    refreshState()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    fun startPluginDownload() {
        pluginDownloadJob?.cancel()
        pluginInstallState = AsrPluginInstallState.Downloading(0L, null, 0f)
        pluginDownloadJob =
            scope.launch {
                try {
                    pluginInstaller.downloadPlugin().collect { state ->
                        pluginInstallState = state
                        if (state is AsrPluginInstallState.ReadyToInstall) {
                            pluginInstaller.launchInstall(state.apkFile)
                        }
                    }
                } finally {
                    pluginDownloadJob = null
                }
            }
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
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_transcription_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
            )
            if (pluginInstalled) {
                Text(
                    text = stringResource(R.string.settings_transcription_engine_active),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accentGreen,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.accentGreen.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        if (!pluginInstalled) {
            Text(
                text = stringResource(R.string.settings_transcription_plugin_notice),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
            PluginInstallCard(
                state = pluginInstallState,
                onInstallClick = { startPluginDownload() },
                onCancelClick = {
                    pluginDownloadJob?.cancel()
                    pluginDownloadJob = null
                    pluginInstallState = AsrPluginInstallState.Idle
                },
                onOpenPermissionClick = {
                    pendingPermissionInstall = true
                    pluginInstaller.openInstallPermissionSettings()
                },
                onLaunchDownloadedClick = {
                    pluginInstaller.launchInstall()
                },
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                        Text(
                            text = stringResource(R.string.settings_transcription_delete),
                            maxLines = 1,
                            softWrap = false,
                        )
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
                val engineAvailable =
                    transcriptionEngineForModel(model.engine, parakeetEngine, tinyAsrEngine).isAvailable()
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
                            if (model.id == TranscriptionModels.TINYASR_MODEL_ID) {
                                Text(
                                    text = stringResource(R.string.audiobook_transcript_model_recommended),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.accentOrange,
                                )
                            }
                            Text(
                                text =
                                    if (engineAvailable) {
                                        model.languages.joinToString(" · ")
                                    } else {
                                        stringResource(R.string.settings_transcription_desktop_only)
                                    },
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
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
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    when {
                        downloadingModelId == model.id -> {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(start = 48.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                NexoProgressBar(
                                    progress = progress,
                                    showPercentage = false,
                                    modifier = Modifier.fillMaxWidth(),
                                    indicatorColor = colors.accentOrange,
                                    trackColor = colors.borderSubtle,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_transcription_downloading, (progress * 100).toInt()),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = {
                                            downloadJob?.cancel()
                                            downloadJob = null
                                            downloadingModelId = null
                                            scope.launch { statuses = sortTranscriptionStatuses(manager.statuses()) }
                                        },
                                    ) {
                                        Text(
                                            text = stringResource(R.string.settings_transcription_cancel),
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }

                        status.installed -> {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            manager.deleteModel(model.id)
                                            statuses = sortTranscriptionStatuses(manager.statuses())
                                        }
                                    },
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_transcription_delete),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }

                        engineAvailable -> {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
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
                                                                statuses = sortTranscriptionStatuses(manager.statuses())
                                                            }

                                                            is TranscriptionDownloadState.Failed -> {
                                                                failedModelId = model.id
                                                            }
                                                        }
                                                    }
                                                } finally {
                                                    downloadingModelId = null
                                                    downloadJob = null
                                                    statuses = sortTranscriptionStatuses(manager.statuses())
                                                }
                                            }
                                    },
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_transcription_download),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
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

@Composable
private fun PluginInstallCard(
    state: AsrPluginInstallState,
    onInstallClick: () -> Unit,
    onCancelClick: () -> Unit,
    onOpenPermissionClick: () -> Unit,
    onLaunchDownloadedClick: () -> Unit,
) {
    val colors = nexoColors
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceVariant.copy(alpha = 0.6f))
                .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (state) {
            AsrPluginInstallState.Idle -> {
                Button(
                    onClick = onInstallClick,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentOrange),
                ) {
                    Text(stringResource(R.string.settings_transcription_install_engine))
                }
            }

            is AsrPluginInstallState.Downloading -> {
                NexoProgressBar(
                    progress = state.fraction,
                    showPercentage = false,
                    modifier = Modifier.fillMaxWidth(),
                    indicatorColor = colors.accentOrange,
                    trackColor = colors.borderSubtle,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_transcription_downloading, (state.fraction * 100).toInt()),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCancelClick) {
                        Text(
                            text = stringResource(R.string.settings_transcription_cancel),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            AsrPluginInstallState.PermissionRequired -> {
                Text(
                    text = stringResource(R.string.settings_transcription_permission_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary,
                )
                Button(
                    onClick = onOpenPermissionClick,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentOrange),
                ) {
                    Text(stringResource(R.string.settings_transcription_open_permission))
                }
            }

            is AsrPluginInstallState.ReadyToInstall -> {
                Button(
                    onClick = onLaunchDownloadedClick,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentOrange),
                ) {
                    Text(stringResource(R.string.settings_transcription_launch_install))
                }
            }

            is AsrPluginInstallState.Failed -> {
                Text(
                    text = stringResource(R.string.settings_transcription_plugin_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.errorSoft,
                )
                TextButton(onClick = onInstallClick) {
                    Text(stringResource(R.string.settings_transcription_retry))
                }
            }
        }
    }
}

private fun sortTranscriptionStatuses(statuses: List<TranscriptionModelStatus>): List<TranscriptionModelStatus> =
    statuses.sortedBy { status ->
        when (status.model.id) {
            TranscriptionModels.TINYASR_MODEL_ID -> 0
            TranscriptionModels.PARAKEET_MODEL_ID -> 1
            else -> 2
        }
    }

private fun formatModelSize(bytes: Long): String = String.format(Locale.US, "%.0f MB", bytes / BYTES_PER_MEGABYTE)
