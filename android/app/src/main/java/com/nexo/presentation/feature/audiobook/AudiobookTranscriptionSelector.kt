package com.nexo.presentation.feature.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.mutableFloatStateOf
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
import com.nexo.data.audiobook.AsrPluginInstallState
import com.nexo.data.audiobook.TranscriptionDownloadState
import com.nexo.data.audiobook.TranscriptionModelStatus
import com.nexo.data.audiobook.TranscriptionModels
import com.nexo.presentation.screen.settings.TranscriptionSettingsEntryPoint
import com.nexo.ui.components.atoms.NexoProgressBar
import com.nexo.ui.theme.nexoColors
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private data class AndroidTranscriptionModelCardSpec(
    val modelId: String,
    val titleRes: Int,
    val descriptionRes: Int,
    val recommended: Boolean,
)

private val ANDROID_TRANSCRIPTION_MODELS =
    listOf(
        AndroidTranscriptionModelCardSpec(
            modelId = TranscriptionModels.TINYASR_MODEL_ID,
            titleRes = R.string.audiobook_transcript_tinyasr_title,
            descriptionRes = R.string.audiobook_transcript_tinyasr_desc,
            recommended = true,
        ),
        AndroidTranscriptionModelCardSpec(
            modelId = TranscriptionModels.PARAKEET_MODEL_ID,
            titleRes = R.string.audiobook_transcript_parakeet_title,
            descriptionRes = R.string.audiobook_transcript_parakeet_desc,
            recommended = false,
        ),
    )

/**
 * Inline on-device transcription model selector for the audiobook player's Text tab.
 *
 * Mirrors NEXO Desktop's 2 supported Android models (TinyASR recommended first,
 * Parakeet TDT 0.6B v3 second). When the ASR plugin is missing it shows both cards
 * plus the 1-tap plugin installer CTA; once installed it supports per-model
 * download, active selection, and one-tap chapter transcription.
 */
@Composable
internal fun AudiobookTranscriptionModelSelector(
    onGenerateTranscript: (modelId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val entryPoint =
        remember(context) {
            runCatching {
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    TranscriptionSettingsEntryPoint::class.java,
                )
            }.getOrNull()
        }
    val preferences = remember(context) { TranscriptionPreferences(context) }

    var pluginInstalled by remember(entryPoint) {
        mutableStateOf(entryPoint?.asrPluginGateway()?.isPluginInstalled() == true)
    }
    var pluginInstallState by remember { mutableStateOf<AsrPluginInstallState>(AsrPluginInstallState.Idle) }
    var pendingPermissionInstall by remember { mutableStateOf(false) }
    var pluginDownloadJob by remember { mutableStateOf<Job?>(null) }

    var statusesById by remember { mutableStateOf<Map<String, TranscriptionModelStatus>>(emptyMap()) }
    var activeModelId by remember {
        mutableStateOf(
            preferences.activeModelId().takeIf { id ->
                ANDROID_TRANSCRIPTION_MODELS.any { it.modelId == id }
            } ?: TranscriptionModels.TINYASR_MODEL_ID,
        )
    }
    var downloadingModelId by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var failedModelId by remember { mutableStateOf<String?>(null) }
    var modelDownloadJob by remember { mutableStateOf<Job?>(null) }

    fun refreshState() {
        val ep = entryPoint ?: return
        val gateway = ep.asrPluginGateway()
        val installer = ep.asrPluginInstaller()
        val manager = ep.transcriptionModelManager()
        val installedNow = gateway.isPluginInstalled()
        pluginInstalled = installedNow
        if (installedNow) {
            pluginInstallState = AsrPluginInstallState.Idle
            pendingPermissionInstall = false
        } else if (pendingPermissionInstall && installer.canRequestPackageInstalls()) {
            pendingPermissionInstall = false
            val apk = installer.apkFile()
            if (apk.isFile) {
                pluginInstallState = AsrPluginInstallState.ReadyToInstall(apk)
                installer.launchInstall(apk)
            }
        }
        scope.launch {
            statusesById = manager.statuses().associateBy { it.model.id }
        }
    }

    LaunchedEffect(entryPoint, pluginInstalled) {
        val manager = entryPoint?.transcriptionModelManager() ?: return@LaunchedEffect
        statusesById = manager.statuses().associateBy { it.model.id }
    }

    DisposableEffect(lifecycleOwner, entryPoint) {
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
        val installer = entryPoint?.asrPluginInstaller() ?: return
        pluginDownloadJob?.cancel()
        pluginInstallState = AsrPluginInstallState.Downloading(0L, null, 0f)
        pluginDownloadJob =
            scope.launch {
                try {
                    installer.downloadPlugin().collect { state ->
                        pluginInstallState = state
                        if (state is AsrPluginInstallState.ReadyToInstall) {
                            installer.launchInstall(state.apkFile)
                        }
                    }
                } finally {
                    pluginDownloadJob = null
                }
            }
    }

    fun startModelDownload(modelId: String) {
        val manager = entryPoint?.transcriptionModelManager() ?: return
        modelDownloadJob?.cancel()
        failedModelId = null
        downloadProgress = 0f
        downloadingModelId = modelId
        modelDownloadJob =
            scope.launch {
                try {
                    manager.download(modelId).collect { state ->
                        when (state) {
                            is TranscriptionDownloadState.Downloading -> downloadProgress = state.fraction
                            is TranscriptionDownloadState.Success -> {
                                statusesById = manager.statuses().associateBy { it.model.id }
                                preferences.setActiveModelId(modelId)
                                activeModelId = modelId
                            }
                            is TranscriptionDownloadState.Failed -> failedModelId = modelId
                        }
                    }
                } finally {
                    downloadingModelId = null
                    modelDownloadJob = null
                    statusesById = manager.statuses().associateBy { it.model.id }
                }
            }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ANDROID_TRANSCRIPTION_MODELS.forEach { spec ->
            val status = statusesById[spec.modelId]
            val isSelected = activeModelId == spec.modelId
            val isDownloading = downloadingModelId == spec.modelId
            val isInstalled = status?.installed == true
            val cardShape = RoundedCornerShape(12.dp)
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(colors.surface.copy(alpha = 0.85f))
                        .border(
                            width = if (pluginInstalled && isSelected) 1.5.dp else 1.dp,
                            color = if (pluginInstalled && isSelected) colors.accentOrange else colors.borderSubtle,
                            shape = cardShape,
                        ).then(
                            if (pluginInstalled) {
                                Modifier.clickable {
                                    preferences.setActiveModelId(spec.modelId)
                                    activeModelId = spec.modelId
                                }
                            } else {
                                Modifier
                            },
                        ).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (pluginInstalled) {
                        RadioButton(
                            selected = isSelected,
                            onClick = {
                                preferences.setActiveModelId(spec.modelId)
                                activeModelId = spec.modelId
                            },
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(spec.titleRes),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (spec.recommended) {
                                Text(
                                    text = stringResource(R.string.audiobook_transcript_model_recommended),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.accentOrange,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier =
                                        Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(colors.accentOrange.copy(alpha = 0.14f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(spec.descriptionRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )
                    }
                }

                if (pluginInstalled) {
                    when {
                        isDownloading -> {
                            NexoProgressBar(
                                progress = downloadProgress,
                                showPercentage = false,
                                modifier = Modifier.fillMaxWidth(),
                                indicatorColor = colors.accentOrange,
                                trackColor = colors.borderSubtle,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text =
                                        stringResource(
                                            R.string.settings_transcription_downloading,
                                            (downloadProgress * 100).toInt(),
                                        ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = {
                                        modelDownloadJob?.cancel()
                                        modelDownloadJob = null
                                        downloadingModelId = null
                                        refreshState()
                                    },
                                ) {
                                    Text(stringResource(R.string.settings_transcription_cancel))
                                }
                            }
                        }

                        isInstalled -> {
                            Text(
                                text =
                                    if (isSelected) {
                                        stringResource(R.string.audiobook_transcript_select_model)
                                    } else {
                                        stringResource(R.string.settings_transcription_engine_active)
                                    },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accentGreen,
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }

                        else -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(
                                    onClick = { startModelDownload(spec.modelId) },
                                    enabled = downloadingModelId == null,
                                ) {
                                    Text(stringResource(R.string.audiobook_transcript_download_model))
                                }
                            }
                        }
                    }

                    if (failedModelId == spec.modelId) {
                        Text(
                            text = stringResource(R.string.settings_transcription_failed),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.errorSoft,
                        )
                    }
                }
            }
        }

        if (!pluginInstalled) {
            PluginInstallAction(
                state = pluginInstallState,
                onInstallClick = ::startPluginDownload,
                onCancelClick = {
                    pluginDownloadJob?.cancel()
                    pluginDownloadJob = null
                    pluginInstallState = AsrPluginInstallState.Idle
                },
                onOpenPermissionClick = {
                    pendingPermissionInstall = true
                    entryPoint?.asrPluginInstaller()?.openInstallPermissionSettings()
                },
                onLaunchDownloadedClick = {
                    entryPoint?.asrPluginInstaller()?.launchInstall()
                },
            )
        } else {
            val activeInstalled = statusesById[activeModelId]?.installed == true
            Button(
                onClick = { onGenerateTranscript(activeModelId) },
                enabled = activeInstalled,
                modifier = Modifier.fillMaxWidth(),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.accentOrange,
                        contentColor = colors.onAccentOrange,
                    ),
            ) {
                Text(
                    text = stringResource(R.string.audiobook_player_transcript_generate),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (!activeInstalled) {
                Text(
                    text = stringResource(R.string.audiobook_transcript_download_required_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun PluginInstallAction(
    state: AsrPluginInstallState,
    onInstallClick: () -> Unit,
    onCancelClick: () -> Unit,
    onOpenPermissionClick: () -> Unit,
    onLaunchDownloadedClick: () -> Unit,
) {
    val colors = nexoColors
    when (state) {
        AsrPluginInstallState.Idle -> {
            Button(
                onClick = onInstallClick,
                modifier = Modifier.fillMaxWidth(),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.accentOrange,
                        contentColor = colors.onAccentOrange,
                    ),
            ) {
                Text(
                    text = stringResource(R.string.audiobook_transcript_install_plugin),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        is AsrPluginInstallState.Downloading -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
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
                ) {
                    Text(
                        text =
                            stringResource(
                                R.string.settings_transcription_downloading,
                                (state.fraction * 100).toInt(),
                            ),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCancelClick) {
                        Text(stringResource(R.string.settings_transcription_cancel))
                    }
                }
            }
        }

        AsrPluginInstallState.PermissionRequired -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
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
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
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
