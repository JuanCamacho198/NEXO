package com.nexo.presentation.feature.audiobook

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.R
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.atoms.CoverThumbnail
import com.nexo.ui.motion.rememberAnimationsEnabled
import com.nexo.ui.theme.nexoColors

/**
 * Persistent mini-player rendered above the bottom navigation whenever an
 * audiobook is loaded and the full player is not on screen.
 */
@Composable
fun MiniAudiobookPlayer(
    state: AudiobookPlaybackUiState,
    onOpen: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipBack: () -> Unit,
    onClose: () -> Unit = {},
    modifier: Modifier = Modifier,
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
    val capsuleShape = RoundedCornerShape(20.dp)
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            shape = capsuleShape,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .shadow(elevation = 8.dp, shape = capsuleShape)
                    .border(1.dp, colors.borderSubtle, capsuleShape)
                    .clip(capsuleShape),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                LinearProgressIndicator(
                    progress = { state.overallProgress },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = colors.accentOrange,
                    trackColor = colors.borderSubtle,
                )
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        colors.accentOrange.copy(alpha = 0.14f),
                                        MaterialTheme.colorScheme.surfaceContainer,
                                        MaterialTheme.colorScheme.surfaceContainer,
                                    ),
                                ),
                            ).clickable(onClick = onOpen)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CoverThumbnail(
                        coverPath = state.coverPath,
                        contentDescription = stringResource(R.string.audiobook_player_cover_description),
                        modifier =
                            Modifier
                                .shadow(elevation = 6.dp, shape = RoundedCornerShape(10.dp))
                                .size(width = 44.dp, height = 44.dp)
                                .clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = state.currentTrack?.title.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onSkipBack) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Replay,
                                contentDescription = stringResource(R.string.audiobook_player_skip_back_seconds_desc, state.skipBackSeconds),
                                tint = colors.textPrimary,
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
                                onTogglePlayPause()
                            } else {
                                pendingPauseSound = false
                                uiSoundPlayer.play(UiSound.PLAY)
                                onTogglePlayPause()
                            }
                        },
                        modifier = Modifier.size(40.dp),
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
                            label = "miniPlayPauseIcon",
                        ) { playing ->
                            Icon(
                                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription =
                                    stringResource(
                                        if (playing) R.string.audiobook_player_pause else R.string.audiobook_player_play,
                                    ),
                            )
                        }
                    }
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.audiobook_player_mini_close),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}
