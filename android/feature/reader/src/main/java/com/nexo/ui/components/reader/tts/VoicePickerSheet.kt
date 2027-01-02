package com.nexo.ui.components.reader.tts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.feature.reader.R
import com.nexo.presentation.viewmodel.reader.tts.VoicePack
import com.nexo.presentation.viewmodel.reader.tts.VoicePackCatalog
import com.nexo.presentation.viewmodel.reader.tts.VoicePackManager
import com.nexo.presentation.viewmodel.reader.tts.VoicePackStatus
import com.nexo.ui.components.atoms.NexoProgressBar
import com.nexo.ui.theme.LocalNexoColors
import java.util.Locale

/**
 * 3-tier Voice Selector & Download Manager sheet (`Voces de lectura`)
 * implementing `docs/READ-ALOUD-CONTRACT.md` §3.1–3.2.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoicePickerSheet(
    packs: List<VoicePack> = VoicePackCatalog.packs,
    statuses: Map<String, VoicePackStatus>,
    selectedPackId: String,
    selectedSpeakerId: String?,
    totalStorageBytes: Long,
    onSelectVoice: (packId: String, speakerId: String?) -> Unit,
    onPreviewVoice: (packId: String, speakerId: String?, samplePhrase: String) -> Unit,
    onDownloadPack: (packId: String) -> Unit,
    onCancelDownload: (packId: String) -> Unit,
    onDeletePack: (packId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalNexoColors.current
    val context = LocalContext.current
    val isSpanish = remember { Locale.getDefault().language.equals("es", ignoreCase = true) }
    val samplePhrase = stringResource(R.string.read_aloud_sample_phrase)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var pendingCellularPack by remember { mutableStateOf<VoicePack?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp),
        ) {
            // Sheet header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.read_aloud_voice_picker_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.read_aloud_voice_picker_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.read_aloud_close),
                        tint = colors.textSecondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(packs, key = { it.id }) { pack ->
                    val status =
                        statuses[pack.id]
                            ?: if (pack.isBuiltIn) VoicePackStatus.Installed() else VoicePackStatus.NotInstalled
                    val isSelected = pack.id == selectedPackId

                    VoicePackCard(
                        pack = pack,
                        status = status,
                        isSelected = isSelected,
                        selectedSpeakerId = if (isSelected) selectedSpeakerId else null,
                        isSpanish = isSpanish,
                        onPreview = { onPreviewVoice(pack.id, selectedSpeakerId, samplePhrase) },
                        onSelect = { speakerId -> onSelectVoice(pack.id, speakerId) },
                        onDownload = {
                            if (pack.sizeBytes > VoicePackCatalog.CELLULAR_WARN_THRESHOLD_BYTES &&
                                VoicePackManager.isMeteredNetwork(context)
                            ) {
                                pendingCellularPack = pack
                            } else {
                                onDownloadPack(pack.id)
                            }
                        },
                        onCancel = { onCancelDownload(pack.id) },
                        onDelete = { onDeletePack(pack.id) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = colors.borderSubtle)
            Spacer(modifier = Modifier.height(10.dp))

            // Storage footer
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Storage,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.read_aloud_storage_used, formatMegabytes(totalStorageBytes)),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
        }
    }

    pendingCellularPack?.let { pack ->
        AlertDialog(
            onDismissRequest = { pendingCellularPack = null },
            title = { Text(text = stringResource(R.string.read_aloud_cellular_title)) },
            text = {
                Text(
                    text = stringResource(R.string.read_aloud_cellular_message, pack.sizeMb),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingCellularPack = null
                        onDownloadPack(pack.id)
                    },
                ) {
                    Text(text = stringResource(R.string.read_aloud_cellular_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingCellularPack = null }) {
                    Text(text = stringResource(R.string.read_aloud_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoicePackCard(
    pack: VoicePack,
    status: VoicePackStatus,
    isSelected: Boolean,
    selectedSpeakerId: String?,
    isSpanish: Boolean,
    onPreview: () -> Unit,
    onSelect: (speakerId: String?) -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalNexoColors.current
    val borderColor = if (isSelected) colors.primary else colors.borderSubtle

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) colors.iconBackground.copy(alpha = 0.35f) else colors.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = pack.localizedTitle(isSpanish),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (pack.tier == "hd") colors.backgroundBlueTransparent else colors.surface,
                        ) {
                            Text(
                                text = pack.localizedBadge(isSpanish),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (pack.tier == "hd") colors.accentBlue else colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text =
                            when {
                                pack.isBuiltIn || (pack.sizeBytes <= 0L && (status as? VoicePackStatus.Installed)?.installedBytes ?: 0L <= 0L) ->
                                    stringResource(R.string.read_aloud_size_zero)
                                status is VoicePackStatus.Installed && status.installedBytes > 0L ->
                                    formatMegabytes(status.installedBytes)
                                else ->
                                    stringResource(R.string.read_aloud_size_approx, pack.sizeMb)
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                    )
                }

                // Preview (▶) button
                Surface(
                    shape = CircleShape,
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier =
                        Modifier
                            .size(34.dp)
                            .clickable(onClick = onPreview),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(R.string.read_aloud_preview),
                        tint = colors.textPrimary,
                        modifier = Modifier.padding(6.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = pack.localizedSubtitle(isSpanish),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )

            Spacer(modifier = Modifier.height(10.dp))

            when (status) {
                VoicePackStatus.NotInstalled -> {
                    Button(
                        onClick = onDownload,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.primary),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = stringResource(R.string.read_aloud_download, pack.sizeMb))
                    }
                }

                is VoicePackStatus.Downloading -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        NexoProgressBar(
                            progress = status.progress,
                            showPercentage = false,
                            modifier = Modifier.fillMaxWidth(),
                            indicatorColor = colors.primary,
                            trackColor = colors.borderSubtle,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        R.string.read_aloud_download_progress,
                                        status.percent,
                                        formatMegabytes(status.bytesDownloaded),
                                        formatMegabytes(status.totalBytes),
                                    ),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                            TextButton(onClick = onCancel) {
                                Text(text = stringResource(R.string.read_aloud_cancel))
                            }
                        }
                    }
                }

                VoicePackStatus.Verifying -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = colors.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.read_aloud_verifying),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textSecondary,
                        )
                    }
                }

                is VoicePackStatus.Installed -> {
                    val installedSizeLabel =
                        formatMegabytes(
                            if (status.installedBytes > 0L) status.installedBytes else pack.sizeBytes,
                        )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        if (isSelected) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = colors.backgroundGreenTransparent,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = colors.accentGreen,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.read_aloud_selected),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.accentGreen,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        } else {
                            OutlinedButton(
                                onClick = { onSelect(pack.speakers.firstOrNull()?.id) },
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text(text = stringResource(R.string.read_aloud_use))
                            }
                        }

                        if (!pack.isBuiltIn) {
                            TextButton(onClick = onDelete) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = stringResource(R.string.read_aloud_delete),
                                    tint = colors.errorSoft,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text =
                                        stringResource(
                                            R.string.read_aloud_delete_with_size,
                                            stringResource(R.string.read_aloud_delete),
                                            installedSizeLabel,
                                        ),
                                    color = colors.errorSoft,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }

                    // Kokoro sub-voices selector when installed (§3.1)
                    if (pack.speakers.size > 1) {
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            pack.speakers.forEach { speaker ->
                                val speakerActive =
                                    isSelected &&
                                        (selectedSpeakerId == speaker.id || (selectedSpeakerId == null && speaker == pack.speakers.first()))
                                FilterChip(
                                    selected = speakerActive,
                                    onClick = { onSelect(speaker.id) },
                                    label = { Text(text = speaker.label) },
                                )
                            }
                        }
                    }
                }

                is VoicePackStatus.Error -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = colors.errorSoft,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = status.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.errorSoft,
                            )
                        }
                        OutlinedButton(
                            onClick = onDownload,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = stringResource(R.string.read_aloud_retry))
                        }
                    }
                }
            }
        }
    }
}

fun formatMegabytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return if (mb < 10.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        String.format(Locale.US, "%.0f MB", mb)
    }
}
