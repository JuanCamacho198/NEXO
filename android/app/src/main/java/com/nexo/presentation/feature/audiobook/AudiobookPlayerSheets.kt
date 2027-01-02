package com.nexo.presentation.feature.audiobook

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.model.AudiobookTrack
import com.nexo.domain.model.formatAudiobookDuration
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SleepTimerSheet(
    state: AudiobookPlaybackUiState,
    onSelectMinutes: (Int) -> Unit,
    onSelectEndOfChapter: () -> Unit,
    onTurnOff: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.audiobook_player_sleep_timer_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = NexoIcons.Close,
                        contentDescription = stringResource(R.string.reader_settings_close),
                        tint = colors.textPrimary,
                    )
                }
            }
            state.sleepTimerRemainingMs?.let { remaining ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.audiobook_player_sleep_timer_remaining, formatAudiobookClock(remaining)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.accentOrange,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            val timerActive = state.sleepTimerRemainingMs != null
            SleepTimerOption(
                label = stringResource(R.string.audiobook_player_sleep_timer_off),
                selected = !timerActive,
                onClick = onTurnOff,
            )
            SLEEP_TIMER_MINUTES.forEach { minutes ->
                SleepTimerOption(
                    label = stringResource(R.string.audiobook_player_sleep_timer_minutes, minutes),
                    selected = timerActive && !state.sleepTimerEndOfChapter && state.sleepTimerPresetMinutes == minutes,
                    onClick = { onSelectMinutes(minutes) },
                )
            }
            SleepTimerOption(
                label = stringResource(R.string.audiobook_player_sleep_timer_end_of_chapter),
                selected = timerActive && state.sleepTimerEndOfChapter,
                onClick = onSelectEndOfChapter,
            )
        }
    }
}

@Composable
private fun SleepTimerOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = nexoColors
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (selected) Icons.Rounded.Check else Icons.Rounded.Timer,
            contentDescription = null,
            tint = if (selected) colors.accentOrange else colors.textSecondary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.accentOrange else colors.textPrimary,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpeedPickerSheet(
    currentSpeed: Float,
    skipSilence: Boolean,
    volumeBoost: AudiobookVolumeBoost,
    skipBackSeconds: Int = DEFAULT_SKIP_BACK_SECONDS,
    skipForwardSeconds: Int = DEFAULT_SKIP_FORWARD_SECONDS,
    onSelectSpeed: (Float) -> Unit,
    onToggleSkipSilence: (Boolean) -> Unit,
    onSelectVolumeBoost: (AudiobookVolumeBoost) -> Unit,
    onSelectSkipBackSeconds: (Int) -> Unit = {},
    onSelectSkipForwardSeconds: (Int) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.audiobook_player_speed_menu_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = NexoIcons.Close,
                        contentDescription = stringResource(R.string.reader_settings_close),
                        tint = colors.textPrimary,
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            AUDIOBOOK_PLAYBACK_SPEEDS.forEach { speed ->
                val selected = abs(speed - currentSpeed) < 0.001f
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectSpeed(speed) }
                            .padding(horizontal = 8.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (selected) Icons.Rounded.Check else Icons.Rounded.Speed,
                        contentDescription = null,
                        tint = if (selected) colors.accentOrange else colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.audiobook_player_speed_option, formatAudiobookSpeed(speed)),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) colors.accentOrange else colors.textPrimary,
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.audiobook_player_audio_settings_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.audiobook_player_skip_silence),
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.textPrimary,
                )
                Switch(
                    checked = skipSilence,
                    onCheckedChange = onToggleSkipSilence,
                )
            }
            Text(
                text = stringResource(R.string.audiobook_player_volume_boost_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )
            AudiobookVolumeBoost.entries.forEach { level ->
                val selected = level == volumeBoost
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectVolumeBoost(level) }
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = colors.accentOrange,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Spacer(modifier = Modifier.size(20.dp))
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text =
                            stringResource(
                                when (level) {
                                    AudiobookVolumeBoost.OFF -> R.string.audiobook_player_volume_boost_off
                                    AudiobookVolumeBoost.MEDIUM -> R.string.audiobook_player_volume_boost_medium
                                    AudiobookVolumeBoost.HIGH -> R.string.audiobook_player_volume_boost_high
                                },
                            ),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) colors.accentOrange else colors.textPrimary,
                    )
                }
            }
            SkipIntervalSelector(
                title = stringResource(R.string.audiobook_player_skip_back_interval),
                selectedSeconds = skipBackSeconds,
                onSelect = onSelectSkipBackSeconds,
            )
            SkipIntervalSelector(
                title = stringResource(R.string.audiobook_player_skip_forward_interval),
                selectedSeconds = skipForwardSeconds,
                onSelect = onSelectSkipForwardSeconds,
            )
        }
    }
}

@Composable
private fun SkipIntervalSelector(
    title: String,
    selectedSeconds: Int,
    onSelect: (Int) -> Unit,
) {
    val colors = nexoColors
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = colors.textSecondary,
        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AUDIOBOOK_SKIP_INTERVAL_SECONDS.forEach { seconds ->
            val selected = seconds == selectedSeconds
            Surface(
                color = if (selected) colors.accentOrange else colors.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier =
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelect(seconds) },
            ) {
                Text(
                    text = stringResource(R.string.audiobook_player_skip_interval_seconds, seconds),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) colors.onAccentOrange else colors.textPrimary,
                    modifier = Modifier.padding(vertical = 10.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChapterListSheet(
    state: AudiobookPlaybackUiState,
    onSelectTrack: (Int) -> Unit,
    onDownloadChapter: (Int) -> Unit = {},
    onDeleteChapterDownload: (Int) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.audiobook_player_chapters),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = NexoIcons.Close,
                        contentDescription = stringResource(R.string.reader_settings_close),
                        tint = colors.textPrimary,
                    )
                }
            }
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(top = 8.dp),
            ) {
                state.tracks.forEachIndexed { index, track ->
                    ChapterRow(
                        track = track,
                        index = index,
                        current = index == state.currentTrackIndex,
                        isDownloading = track.trackIndex in state.downloadingChapterIndices,
                        onClick = { onSelectTrack(index) },
                        onDownloadChapter = { onDownloadChapter(track.trackIndex) },
                        onDeleteChapterDownload = { onDeleteChapterDownload(track.trackIndex) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ChapterRow(
    track: AudiobookTrack,
    index: Int,
    current: Boolean,
    isDownloading: Boolean = false,
    onClick: () -> Unit,
    onDownloadChapter: () -> Unit = {},
    onDeleteChapterDownload: () -> Unit = {},
) {
    val colors = nexoColors
    val hasRemote = !track.remoteUrl.isNullOrBlank()
    val isLocal = !track.localPath.isNullOrBlank()
    Surface(
        color = if (current) colors.surfaceVariant else Color.Transparent,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.audiobook_player_chapter_item, index + 1, track.title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                color = if (current) colors.accentOrange else colors.textPrimary,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (current) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = colors.accentOrange,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = formatAudiobookDuration(track.durationMs),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )
            if (hasRemote) {
                Spacer(modifier = Modifier.width(4.dp))
                when {
                    isDownloading -> {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(8.dp).size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.accentOrange,
                        )
                    }
                    !isLocal -> {
                        IconButton(
                            onClick = onDownloadChapter,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = stringResource(R.string.audiobook_player_download_chapter),
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    else -> {
                        IconButton(
                            onClick = onDeleteChapterDownload,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.audiobook_player_delete_chapter_download),
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
