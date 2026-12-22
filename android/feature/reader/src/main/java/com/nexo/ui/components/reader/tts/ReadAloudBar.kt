package com.nexo.ui.components.reader.tts

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.feature.reader.R
import com.nexo.presentation.viewmodel.reader.SleepTimerUiState
import com.nexo.presentation.viewmodel.reader.tts.ReadAloudStatus
import com.nexo.presentation.viewmodel.reader.tts.ReadAloudUiState
import com.nexo.presentation.viewmodel.reader.tts.VoicePackCatalog
import com.nexo.ui.theme.LocalNexoColors
import java.util.Locale

/**
 * Compact floating Read Aloud player bar docked at the bottom of the reader
 * (`docs/READ-ALOUD-CONTRACT.md` §2.2).
 */
@Composable
fun ReadAloudBar(
    state: ReadAloudUiState,
    sleepTimerState: SleepTimerUiState,
    sleepTimerRemainingFormatted: String,
    onPreviousSentence: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNextSentence: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onOpenVoicePicker: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalNexoColors.current
    val isSpanish = remember { Locale.getDefault().language.equals("es", ignoreCase = true) }
    val selectedPack = remember(state.selectedPackId) { VoicePackCatalog.findById(state.selectedPackId) }
    val voiceLabel = selectedPack?.localizedTitle(isSpanish) ?: stringResource(R.string.read_aloud_voices)

    var showSpeedMenu by remember { mutableStateOf(false) }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        shape = RoundedCornerShape(18.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.borderSubtle),
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (state.errorMessage != null) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.errorSoft.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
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
                        text = state.errorMessage,
                        color = colors.errorSoft,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Top row: Voice pill + progress counter + Sleep timer + Close
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = colors.iconBackground,
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .clickable(onClick = onOpenVoicePicker),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = stringResource(R.string.read_aloud_voices),
                            tint = colors.primary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = voiceLabel,
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (state.totalSentences > 0) {
                        Text(
                            text =
                                stringResource(
                                    R.string.read_aloud_sentence_progress,
                                    (state.currentSentenceIndex + 1).coerceAtMost(state.totalSentences),
                                    state.totalSentences,
                                ),
                            color = colors.textSecondary,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                    }

                    // Sleep timer button
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (sleepTimerState.isActive) colors.backgroundYellowTransparent else colors.surfaceVariant,
                        modifier = Modifier.clickable(onClick = onOpenSleepTimer),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bedtime,
                                contentDescription = stringResource(R.string.read_aloud_sleep_timer),
                                tint = if (sleepTimerState.isActive) colors.accentYellow else colors.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                            if (sleepTimerState.isActive) {
                                Text(
                                    text = if (sleepTimerState.isEndOfChapter) "EOC" else sleepTimerRemainingFormatted,
                                    color = colors.accentYellow,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.read_aloud_close),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Bottom row: Speed selector | Prev - Play/Pause - Next | spacer balance
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.surfaceVariant,
                        modifier = Modifier.clickable { showSpeedMenu = true },
                    ) {
                        Text(
                            text = formatSpeedLabel(state.speed),
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = showSpeedMenu,
                        onDismissRequest = { showSpeedMenu = false },
                    ) {
                        VoicePackCatalog.SPEED_OPTIONS.forEach { option ->
                            val isSelected = kotlin.math.abs(option - state.speed) < 0.01f
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = formatSpeedLabel(option),
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) colors.primary else colors.textPrimary,
                                    )
                                },
                                onClick = {
                                    showSpeedMenu = false
                                    onSelectSpeed(option)
                                },
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(
                        onClick = onPreviousSentence,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = stringResource(R.string.read_aloud_prev_sentence),
                            tint = colors.textPrimary,
                            modifier = Modifier.size(24.dp),
                        )
                    }

                    Surface(
                        shape = CircleShape,
                        color = colors.primary,
                        modifier =
                            Modifier
                                .size(44.dp)
                                .clickable(enabled = state.status != ReadAloudStatus.LOADING, onClick = onTogglePlayPause),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (state.isLoading) {
                                CircularProgressIndicator(
                                    color = colors.textPrimary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(20.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription =
                                        stringResource(
                                            if (state.isPlaying) R.string.read_aloud_pause else R.string.read_aloud_play,
                                        ),
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = onNextSentence,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = stringResource(R.string.read_aloud_next_sentence),
                            tint = colors.textPrimary,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }

                // Visual balance placeholder matching the speed pill width
                Text(
                    text = "",
                    fontSize = 12.sp,
                    modifier = Modifier.width(46.dp),
                )
            }
        }
    }
}

internal fun formatSpeedLabel(speed: Float): String {
    val formatted =
        if (speed % 1f == 0f) {
            String.format(Locale.US, "%.1f", speed)
        } else if ((speed * 10f) % 1f == 0f) {
            String.format(Locale.US, "%.1f", speed)
        } else {
            String.format(Locale.US, "%.2f", speed)
        }
    return "$formatted×"
}
