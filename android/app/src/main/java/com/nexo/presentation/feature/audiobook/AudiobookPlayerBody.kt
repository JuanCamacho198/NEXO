package com.nexo.presentation.feature.audiobook

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nexo.R
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.atoms.CoverLightboxDialog
import com.nexo.ui.theme.nexoColors
import kotlin.math.roundToInt

private const val RESTING_BAR_HEIGHT_FRACTION = 0.14f
private const val COVER_BLUR_ALPHA = 0.35f

@Composable
internal fun FullPlayerBody(
    state: AudiobookPlaybackUiState,
    voiceLevels: FloatArray,
    controller: AudiobookPlayerController,
    onOpenChapters: () -> Unit,
    onOpenTimer: () -> Unit,
    onOpenSpeed: () -> Unit,
    onDownloadOffline: () -> Unit,
    onCancelOfflineDownload: () -> Unit = {},
    onRemoveOfflineAudio: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val haptics = LocalHapticFeedback.current
    val uiSoundPlayer = LocalUiSoundPlayer.current
    var showCoverLightbox by remember { mutableStateOf(false) }

    Column(
        modifier =
            modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        CoverArt(
            coverPath = state.coverPath,
            width = COVER_WIDTH,
            height = COVER_HEIGHT,
            cornerRadius = 20.dp,
            onClick =
                if (!state.coverPath.isNullOrBlank()) {
                    { showCoverLightbox = true }
                } else {
                    null
                },
            modifier =
                Modifier.shadow(
                    elevation = 24.dp,
                    shape = RoundedCornerShape(20.dp),
                    ambientColor = Color.Black.copy(alpha = 0.35f),
                    spotColor = Color.Black.copy(alpha = 0.45f),
                ),
        )
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = state.title,
            style = MaterialTheme.typography.headlineSmall,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        state.author?.takeIf { it.isNotBlank() }?.let { author ->
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = author,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        state.narrator?.takeIf { it.isNotBlank() }?.let { narrator ->
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.audiobook_player_narrated_by, narrator),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        CurrentChapterSubtitle(state = state)
        Spacer(modifier = Modifier.height(14.dp))
        ScrubberSection(
            state = state,
            voiceLevels = voiceLevels,
            onSeek = { targetMs -> controller.seekTo(state.currentTrackIndex, targetMs) },
            compact = false,
        )
        Spacer(modifier = Modifier.height(8.dp))
        OverallProgressRow(state = state)
        Spacer(modifier = Modifier.height(16.dp))
        PrimaryTransportRow(state = state, controller = controller)
        Spacer(modifier = Modifier.height(16.dp))
        QuickActionRow(
            state = state,
            onChapters = onOpenChapters,
            onTimer = onOpenTimer,
            onSpeed = onOpenSpeed,
            onBookmark = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                uiSoundPlayer.play(UiSound.BOOKMARK)
                controller.bookmarks.addBookmark()
            },
        )
        if (state.hasStreamingTracks || state.isOfflineDownloaded || state.hasRemovableOfflineAudio) {
            Spacer(modifier = Modifier.height(12.dp))
            if (state.isOfflineDownloaded) {
                Text(
                    text = stringResource(R.string.audiobook_player_available_offline),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accentGreen,
                )
            } else if (state.hasStreamingTracks) {
                if (state.isDownloadingOffline) {
                    FilledTonalButton(
                        onClick = onCancelOfflineDownload,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.audiobook_player_download_cancel),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                } else {
                    FilledTonalButton(
                        onClick = onDownloadOffline,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (state.offlineDownloadError) {
                                        R.string.audiobook_player_download_failed
                                    } else {
                                        R.string.audiobook_player_download_offline
                                    },
                                ),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
            if (!state.isDownloadingOffline && state.hasRemovableOfflineAudio) {
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(
                    onClick = onRemoveOfflineAudio,
                    enabled = !state.isRemovingOfflineAudio,
                ) {
                    Text(
                        text = stringResource(R.string.audiobook_player_remove_offline_keep_streaming),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }

    if (showCoverLightbox) {
        CoverLightboxDialog(
            coverPath = state.coverPath,
            title = state.title,
            onDismiss = { showCoverLightbox = false },
        )
    }
}

@Composable
internal fun CompactPlayerBody(
    state: AudiobookPlaybackUiState,
    voiceLevels: FloatArray,
    controller: AudiobookPlayerController,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    var showCoverLightbox by remember { mutableStateOf(false) }

    Column(
        modifier =
            modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CoverArt(
                coverPath = state.coverPath,
                width = COMPACT_COVER_WIDTH,
                height = COMPACT_COVER_HEIGHT,
                cornerRadius = 16.dp,
                onClick =
                    if (!state.coverPath.isNullOrBlank()) {
                        { showCoverLightbox = true }
                    } else {
                        null
                    },
                modifier = Modifier.shadow(elevation = 12.dp, shape = RoundedCornerShape(16.dp)),
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                state.author?.takeIf { it.isNotBlank() }?.let { author ->
                    Text(
                        text = author,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                state.currentTrack?.let { track ->
                    Text(
                        text = stringResource(R.string.audiobook_player_chapter_of, state.currentTrackIndex + 1, state.tracks.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        ScrubberSection(
            state = state,
            voiceLevels = voiceLevels,
            onSeek = { targetMs -> controller.seekTo(state.currentTrackIndex, targetMs) },
            compact = true,
        )
        Spacer(modifier = Modifier.height(4.dp))
        PrimaryTransportRow(state = state, controller = controller, compact = true)
    }

    if (showCoverLightbox) {
        CoverLightboxDialog(
            coverPath = state.coverPath,
            title = state.title,
            onDismiss = { showCoverLightbox = false },
        )
    }
}

@Composable
private fun CoverArt(
    coverPath: String?,
    width: Dp,
    height: Dp,
    cornerRadius: Dp,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(cornerRadius)
    val hasCover = !coverPath.isNullOrBlank()
    val request =
        remember(context, coverPath) {
            ImageRequest
                .Builder(context)
                .data(coverPath?.takeIf { it.isNotBlank() })
                .crossfade(true)
                .build()
        }
    Box(
        modifier =
            modifier
                .size(width = width, height = height)
                .clip(shape)
                .background(nexoColors.surfaceVariant)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (hasCover) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = COVER_BLUR_ALPHA,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .scale(1.15f)
                        .then(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(20.dp) else Modifier),
            )
        }
        AsyncImage(
            model = request,
            contentDescription = stringResource(R.string.audiobook_player_cover_description),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun CurrentChapterSubtitle(state: AudiobookPlaybackUiState) {
    val colors = nexoColors
    val track = state.currentTrack ?: return
    Spacer(modifier = Modifier.height(10.dp))
    Text(
        text = stringResource(R.string.audiobook_player_chapter_of, state.currentTrackIndex + 1, state.tracks.size),
        style = MaterialTheme.typography.labelMedium,
        color = colors.textSecondary,
    )
    Text(
        text = track.title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = colors.textPrimary,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun OverallProgressRow(state: AudiobookPlaybackUiState) {
    val colors = nexoColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.audiobook_player_overall_progress, (state.overallProgress * 100).roundToInt()),
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary,
        )
        Text(
            text =
                stringResource(
                    R.string.audiobook_player_total_time,
                    formatAudiobookClock(state.totalElapsedMs),
                    formatAudiobookClock(state.totalDurationMs),
                ),
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary,
        )
    }
    Spacer(modifier = Modifier.height(4.dp))
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(colors.borderSubtle),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth(state.overallProgress)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.accentOrange),
        )
    }
}

@Composable
private fun ScrubberSection(
    state: AudiobookPlaybackUiState,
    voiceLevels: FloatArray,
    onSeek: (Long) -> Unit,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    var scrubValue by remember(state.currentTrackIndex) { mutableStateOf<Float?>(null) }
    val duration = state.durationMs.coerceAtLeast(0L)
    val sliderMax = duration.toFloat().coerceAtLeast(1f)
    val currentPosition = (scrubValue ?: state.positionMs.toFloat()).coerceIn(0f, sliderMax)
    val waveformDescription = stringResource(R.string.audiobook_player_waveform_description)
    Column(modifier = modifier.fillMaxWidth()) {
        VoiceLevelVisualizer(
            levels = voiceLevels,
            isPlaying = state.isPlaying,
            contentDescription = waveformDescription,
            modifier = Modifier.fillMaxWidth().height(if (compact) 28.dp else 44.dp),
        )
        Spacer(modifier = Modifier.height(if (compact) 2.dp else 6.dp))
        Slider(
            value = currentPosition,
            onValueChange = { scrubValue = it },
            onValueChangeFinished = {
                val target = scrubValue
                scrubValue = null
                if (target != null) {
                    onSeek(target.toLong())
                }
            },
            valueRange = 0f..sliderMax,
            enabled = duration > 0L,
            colors =
                SliderDefaults.colors(
                    thumbColor = colors.accentOrange,
                    activeTrackColor = colors.accentOrange,
                    inactiveTrackColor = colors.borderSubtle,
                ),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatAudiobookClock(currentPosition.toLong()),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )
            Text(
                text =
                    stringResource(
                        R.string.audiobook_player_remaining,
                        formatAudiobookClock((duration - currentPosition.toLong()).coerceAtLeast(0L)),
                    ),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun VoiceLevelVisualizer(
    levels: FloatArray,
    isPlaying: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val barCount = levels.size.coerceAtLeast(AudiobookVoiceLevelProcessor.DEFAULT_BAR_COUNT)
    Canvas(
        modifier =
            modifier.semantics {
                this.contentDescription = contentDescription
            },
    ) {
        val slot = size.width / barCount
        val barWidth = (slot * 0.54f).coerceAtLeast(2f)
        val centerY = size.height / 2f
        val activeColor = colors.accentOrange
        val restingColor = colors.textSecondary.copy(alpha = 0.28f)
        for (index in 0 until barCount) {
            val amplitude = if (isPlaying) levels.getOrElse(index) { 0f }.coerceIn(0f, 1f) else 0f
            val heightFraction =
                (RESTING_BAR_HEIGHT_FRACTION + amplitude * (1f - RESTING_BAR_HEIGHT_FRACTION))
                    .coerceIn(RESTING_BAR_HEIGHT_FRACTION, 1f)
            val barHeight = (size.height * heightFraction).coerceIn(3f, size.height)
            val left = index * slot + (slot - barWidth) / 2f
            val barColor =
                if (isPlaying && amplitude > 0.02f) {
                    activeColor.copy(alpha = (0.45f + amplitude * 0.55f).coerceIn(0.45f, 1f))
                } else {
                    restingColor
                }
            drawRoundRect(
                color = barColor,
                topLeft = Offset(left, centerY - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}
