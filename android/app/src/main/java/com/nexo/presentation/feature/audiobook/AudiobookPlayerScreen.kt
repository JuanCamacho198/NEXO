package com.nexo.presentation.feature.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.R
import com.nexo.domain.model.AudiobookTrack
import com.nexo.domain.model.formatAudiobookDuration
import com.nexo.ui.components.atoms.CoverThumbnail
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.layout.withoutBottom
import com.nexo.ui.theme.nexoColors
import kotlin.math.roundToInt

private val COVER_WIDTH = 200.dp
private val COVER_HEIGHT = 280.dp
private val SLEEP_TIMER_MINUTES = listOf(15, 30, 45, 60)

@Composable
fun AudiobookPlayerScreen(
    contentPadding: PaddingValues,
    bookId: String,
    controller: AudiobookPlayerController,
    onNavigateBack: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    var requested by rememberSaveable(bookId) { mutableStateOf(false) }
    LaunchedEffect(bookId) {
        if (controller.state.value.bookId != bookId) {
            controller.playBook(bookId)
        }
        requested = true
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(nexoColors.background)
                .padding(contentPadding.withoutBottom()),
    ) {
        when {
            state.bookId != bookId && (!requested || state.isLoading) -> {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = nexoColors.accentOrange,
                )
            }

            state.bookId != bookId -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = stringResource(R.string.audiobook_player_no_book),
                        style = MaterialTheme.typography.bodyMedium,
                        color = nexoColors.textSecondary,
                    )
                }
            }

            else -> {
                AudiobookPlayerContent(
                    state = state,
                    controller = controller,
                    onNavigateBack = onNavigateBack,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudiobookPlayerContent(
    state: AudiobookPlaybackUiState,
    controller: AudiobookPlayerController,
    onNavigateBack: () -> Unit,
) {
    val colors = nexoColors
    var showSleepSheet by remember { mutableStateOf(false) }
    var showChaptersSheet by remember { mutableStateOf(false) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var scrubValue by remember(state.currentTrackIndex) { mutableStateOf<Float?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    imageVector = NexoIcons.ArrowBack,
                    contentDescription = stringResource(R.string.reader_cancel),
                    tint = colors.textPrimary,
                )
            }
            Text(
                text = stringResource(R.string.audiobook_player_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
        }

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(8.dp))
            CoverThumbnail(
                coverPath = state.coverPath,
                contentDescription = stringResource(R.string.audiobook_player_cover_description),
                modifier =
                    Modifier
                        .size(width = COVER_WIDTH, height = COVER_HEIGHT)
                        .clip(RoundedCornerShape(16.dp)),
            )
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = state.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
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
            Spacer(modifier = Modifier.height(12.dp))
            val currentTrack = state.currentTrack
            if (currentTrack != null) {
                Text(
                    text = stringResource(R.string.audiobook_player_chapter_of, state.currentTrackIndex + 1, state.tracks.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary,
                )
                Text(
                    text = currentTrack.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            val duration = state.durationMs.coerceAtLeast(0L)
            val sliderMax = duration.toFloat().coerceAtLeast(1f)
            val sliderValue = (scrubValue ?: state.positionMs.toFloat()).coerceIn(0f, sliderMax)
            Slider(
                value = sliderValue,
                onValueChange = { scrubValue = it },
                onValueChangeFinished = {
                    val target = scrubValue
                    scrubValue = null
                    if (target != null) {
                        controller.seekTo(state.currentTrackIndex, target.toLong())
                    }
                },
                valueRange = 0f..sliderMax,
                enabled = duration > 0L,
                colors =
                    androidx.compose.material3.SliderDefaults.colors(
                        thumbColor = colors.accentOrange,
                        activeTrackColor = colors.accentOrange,
                        inactiveTrackColor = colors.borderSubtle,
                    ),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = formatAudiobookClock((scrubValue ?: state.positionMs.toFloat()).toLong()),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
                Text(
                    text =
                        stringResource(
                            R.string.audiobook_player_remaining,
                            formatAudiobookClock((duration - (scrubValue ?: state.positionMs.toFloat()).toLong()).coerceAtLeast(0L)),
                        ),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { state.overallProgress },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = colors.accentOrange,
                trackColor = colors.borderSubtle,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.audiobook_player_overall_progress, (state.overallProgress * 100).roundToInt()),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )

            Spacer(modifier = Modifier.height(20.dp))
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
                        modifier = Modifier.size(32.dp),
                    )
                }
                IconButton(onClick = controller::skipBack15s) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Replay,
                            contentDescription = stringResource(R.string.audiobook_player_skip_back),
                            tint = colors.textPrimary,
                            modifier = Modifier.size(30.dp),
                        )
                        Text(
                            text = stringResource(R.string.audiobook_player_skip_back_seconds),
                            color = colors.textPrimary,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                FilledIconButton(
                    onClick = controller::togglePlayPause,
                    modifier = Modifier.size(64.dp),
                    shape = CircleShape,
                    colors =
                        IconButtonDefaults.filledIconButtonColors(
                            containerColor = colors.accentOrange,
                            contentColor = colors.onAccentOrange,
                        ),
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription =
                            stringResource(
                                if (state.isPlaying) R.string.audiobook_player_pause else R.string.audiobook_player_play,
                            ),
                        modifier = Modifier.size(36.dp),
                    )
                }
                IconButton(onClick = controller::skipForward30s) {
                    Icon(
                        imageVector = Icons.Rounded.Forward30,
                        contentDescription = stringResource(R.string.audiobook_player_skip_forward),
                        tint = colors.textPrimary,
                        modifier = Modifier.size(30.dp),
                    )
                }
                IconButton(onClick = controller::nextChapter) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = stringResource(R.string.audiobook_player_next_chapter),
                        tint = colors.textPrimary,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    FilledTonalButton(
                        onClick = { showSpeedMenu = true },
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Speed,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.audiobook_player_speed_button, formatAudiobookSpeed(state.playbackSpeed)),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                    DropdownMenu(
                        expanded = showSpeedMenu,
                        onDismissRequest = { showSpeedMenu = false },
                    ) {
                        Text(
                            text = stringResource(R.string.audiobook_player_speed_menu_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        AUDIOBOOK_PLAYBACK_SPEEDS.forEach { speed ->
                            DropdownMenuItem(
                                text = {
                                    Text(text = stringResource(R.string.audiobook_player_speed_option, formatAudiobookSpeed(speed)))
                                },
                                leadingIcon = {
                                    if (kotlin.math.abs(speed - state.playbackSpeed) < 0.001f) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = colors.accentOrange,
                                        )
                                    } else {
                                        Spacer(modifier = Modifier.size(24.dp))
                                    }
                                },
                                onClick = {
                                    controller.setPlaybackSpeed(speed)
                                    showSpeedMenu = false
                                },
                            )
                        }
                    }
                }
                FilledTonalButton(
                    onClick = { showSleepSheet = true },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Timer,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text =
                            if (state.sleepTimerRemainingMs != null) {
                                formatAudiobookClock(state.sleepTimerRemainingMs ?: 0L)
                            } else {
                                stringResource(R.string.audiobook_player_sleep_timer_short)
                            },
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            FilledTonalButton(
                onClick = { showChaptersSheet = true },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.QueueMusic,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.audiobook_player_chapters_short),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showSleepSheet) {
        SleepTimerSheet(
            state = state,
            onSelectMinutes = { minutes ->
                controller.setSleepTimer(minutes)
                showSleepSheet = false
            },
            onSelectEndOfChapter = {
                controller.setSleepTimerEndOfChapter()
                showSleepSheet = false
            },
            onTurnOff = {
                controller.clearSleepTimer()
                showSleepSheet = false
            },
            onDismiss = { showSleepSheet = false },
        )
    }

    if (showChaptersSheet) {
        ChapterListSheet(
            state = state,
            onSelectTrack = { index ->
                controller.seekTo(index, 0L)
                showChaptersSheet = false
            },
            onDismiss = { showChaptersSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepTimerSheet(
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 32.dp),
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
private fun ChapterListSheet(
    state: AudiobookPlaybackUiState,
    onSelectTrack: (Int) -> Unit,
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
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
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
            LazyColumn {
                items(state.tracks, key = { it.id }) { track ->
                    val index = state.tracks.indexOf(track)
                    ChapterRow(
                        track = track,
                        index = index,
                        current = index == state.currentTrackIndex,
                        onClick = { onSelectTrack(index) },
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
    onClick: () -> Unit,
) {
    val colors = nexoColors
    Surface(
        color = if (current) colors.surfaceVariant else colors.surface,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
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
        }
    }
}
