package com.nexo.presentation.feature.audiobook

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.R
import com.nexo.domain.model.Bookmark
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.motion.rememberAnimationsEnabled
import com.nexo.ui.theme.nexoColors

@Composable
internal fun PrimaryTransportRow(
    state: AudiobookPlaybackUiState,
    controller: AudiobookPlayerController,
    compact: Boolean = false,
) {
    val colors = nexoColors
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val animationsEnabled = rememberAnimationsEnabled()
    var pendingPauseSound by remember { mutableStateOf(false) }
    LaunchedEffect(state.isPlaying) {
        if (!state.isPlaying && pendingPauseSound) {
            pendingPauseSound = false
            uiSoundPlayer.play(UiSound.PAUSE)
        }
    }
    val playSize = if (compact) 52.dp else 72.dp
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = controller::previousChapter) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = stringResource(R.string.audiobook_player_previous_chapter),
                tint = colors.textPrimary,
                modifier = Modifier.size(if (compact) 26.dp else 32.dp),
            )
        }
        IconButton(onClick = controller::skipBack15s) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Replay,
                    contentDescription = stringResource(R.string.audiobook_player_skip_back_seconds_desc, state.skipBackSeconds),
                    tint = colors.textPrimary,
                    modifier = Modifier.size(if (compact) 26.dp else 30.dp),
                )
                Text(
                    text = state.skipBackSeconds.toString(),
                    color = colors.textPrimary,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        FilledIconButton(
            onClick = {
                if (state.isPlaying) {
                    pendingPauseSound = true
                    controller.togglePlayPause()
                } else {
                    pendingPauseSound = false
                    uiSoundPlayer.play(UiSound.PLAY)
                    controller.togglePlayPause()
                }
            },
            modifier = Modifier.size(playSize),
            shape = CircleShape,
            colors =
                IconButtonDefaults.filledIconButtonColors(
                    containerColor = colors.accentOrange,
                    contentColor = colors.onAccentOrange,
                ),
        ) {
            AnimatedContent(
                targetState = state.isPlaying,
                transitionSpec = {
                    if (animationsEnabled) {
                        (scaleIn(tween(160), initialScale = 0.85f) + fadeIn(tween(160)))
                            .togetherWith(fadeOut(tween(120)))
                    } else {
                        fadeIn(tween(0)).togetherWith(fadeOut(tween(0)))
                    }
                },
                label = "transportPlayPauseIcon",
            ) { playing ->
                Icon(
                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription =
                        stringResource(
                            if (playing) R.string.audiobook_player_pause else R.string.audiobook_player_play,
                        ),
                    modifier = Modifier.size(if (compact) 28.dp else 40.dp),
                )
            }
        }
        IconButton(onClick = controller::skipForward30s) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Replay,
                    contentDescription = stringResource(R.string.audiobook_player_skip_forward_seconds_desc, state.skipForwardSeconds),
                    tint = colors.textPrimary,
                    modifier =
                        Modifier
                            .size(if (compact) 26.dp else 30.dp)
                            .scale(scaleX = -1f, scaleY = 1f),
                )
                Text(
                    text = state.skipForwardSeconds.toString(),
                    color = colors.textPrimary,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        IconButton(onClick = controller::nextChapter) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = stringResource(R.string.audiobook_player_next_chapter),
                tint = colors.textPrimary,
                modifier = Modifier.size(if (compact) 26.dp else 32.dp),
            )
        }
    }
}

@Composable
internal fun QuickActionRow(
    state: AudiobookPlaybackUiState,
    onChapters: () -> Unit,
    onTimer: () -> Unit,
    onSpeed: () -> Unit,
    onBookmark: () -> Unit,
) {
    val colors = nexoColors
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surface.copy(alpha = 0.72f),
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuickActionItem(
                icon = Icons.Rounded.QueueMusic,
                label = stringResource(R.string.audiobook_player_quick_chapters),
                value = "${state.currentTrackIndex + 1}/${state.tracks.size}",
                onClick = onChapters,
                modifier = Modifier.weight(1f),
            )
            QuickActionDivider()
            QuickActionItem(
                icon = Icons.Rounded.Timer,
                label = stringResource(R.string.audiobook_player_quick_timer),
                value = state.sleepTimerRemainingMs?.let { formatAudiobookClock(it) },
                onClick = onTimer,
                modifier = Modifier.weight(1f),
            )
            QuickActionDivider()
            QuickActionItem(
                icon = Icons.Rounded.Speed,
                label = stringResource(R.string.audiobook_player_quick_speed),
                value = stringResource(R.string.audiobook_player_speed_button, formatAudiobookSpeed(state.playbackSpeed)),
                onClick = onSpeed,
                modifier = Modifier.weight(1f),
            )
            QuickActionDivider()
            QuickActionItem(
                icon = Icons.Rounded.Bookmark,
                label = stringResource(R.string.audiobook_player_quick_bookmark),
                value = null,
                onClick = onBookmark,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun QuickActionDivider() {
    Box(
        modifier =
            Modifier
                .width(1.dp)
                .height(28.dp)
                .background(nexoColors.borderSubtle),
    )
}

@Composable
private fun QuickActionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Column(
        modifier =
            modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accentOrange,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (value != null) {
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
