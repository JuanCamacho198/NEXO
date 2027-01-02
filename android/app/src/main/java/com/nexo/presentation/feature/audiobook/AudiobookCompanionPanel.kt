package com.nexo.presentation.feature.audiobook

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Replay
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.R
import com.nexo.data.audiobook.AudiobookCue
import com.nexo.data.epub.EpubTextChapter
import com.nexo.domain.model.AudiobookHighlightRange
import com.nexo.domain.model.Book
import com.nexo.domain.model.Bookmark
import com.nexo.domain.model.Highlight
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.motion.rememberAnimationsEnabled
import com.nexo.ui.theme.nexoColors

@Composable
private fun FollowAlongPill(
    selectedTab: FollowAlongTab,
    onSelectTab: (FollowAlongTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Row(
        modifier =
            modifier
                .clip(CircleShape)
                .background(colors.surfaceVariant)
                .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FollowAlongPillTab(
            label = stringResource(R.string.audiobook_player_follow_tab_audio),
            selected = selectedTab == FollowAlongTab.AUDIO,
            onClick = { onSelectTab(FollowAlongTab.AUDIO) },
        )
        FollowAlongPillTab(
            label = stringResource(R.string.audiobook_player_follow_tab_text),
            selected = selectedTab == FollowAlongTab.TEXT,
            onClick = { onSelectTab(FollowAlongTab.TEXT) },
        )
    }
}

@Composable
private fun FollowAlongPillTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = nexoColors
    Box(
        modifier =
            Modifier
                .clip(CircleShape)
                .background(if (selected) colors.accentOrange else Color.Transparent)
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.onAccentOrange else colors.textSecondary,
        )
    }
}

@Composable
internal fun FollowAlongPeekCard(
    title: String,
    selectedTab: FollowAlongTab,
    onSelectTab: (FollowAlongTab) -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Surface(
        modifier =
            modifier
                .companionVerticalDrag(onSwipeUp = onExpand, onSwipeDown = {})
                .shadow(
                    elevation = 12.dp,
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                ),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = colors.surface,
        tonalElevation = 4.dp,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 10.dp),
        ) {
            SheetHandle()
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f).clickable(onClick = onExpand),
                )
                FollowAlongPill(selectedTab = selectedTab, onSelectTab = onSelectTab)
                IconButton(onClick = onExpand) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.audiobook_player_companion_expand),
                        tint = colors.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetHandle() {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .width(44.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(nexoColors.borderSubtle),
        )
    }
}

@Composable
internal fun CompanionPanel(
    state: AudiobookPlaybackUiState,
    controller: AudiobookPlayerController,
    selectedTab: FollowAlongTab,
    layout: CompanionLayout,
    onSelectTab: (FollowAlongTab) -> Unit,
    onLayoutChange: (CompanionLayout) -> Unit,
    transcript: LoadedTranscript?,
    transcriptPositionMs: Long,
    transcriptStatus: String?,
    transcriptSyncing: Boolean,
    canGenerateTranscript: Boolean = false,
    onLoadTranscript: () -> Unit,
    onGenerateTranscript: (modelId: String) -> Unit,
    onSeekToCue: (AudiobookCue) -> Unit,
    highlights: List<Highlight> = emptyList(),
    onHighlightSelection: (AudiobookHighlightRange, String, String) -> Unit = { _, _, _ -> },
    onAddNoteSelection: (AudiobookHighlightRange, String) -> Unit = { _, _ -> },
    onLookupSelection: (String) -> Unit = {},
    onPlayPhrase: (AudiobookCue) -> Unit = {},
    whispersyncBook: Book? = null,
    whispersyncChapters: List<EpubTextChapter> = emptyList(),
    whispersyncLoading: Boolean = false,
    whispersyncStatus: String? = null,
    whispersyncEpubs: List<Book> = emptyList(),
    playbackProgress: Float = 0f,
    onSelectEpub: (Book) -> Unit = {},
    onUnlinkEpub: () -> Unit = {},
    onSwitchToReading: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    var showEpubPicker by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = colors.surface,
            tonalElevation = 6.dp,
            shadowElevation = 12.dp,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .companionVerticalDrag(
                                onSwipeUp = { if (layout == CompanionLayout.SPLIT) onLayoutChange(CompanionLayout.FULLSCREEN) },
                                onSwipeDown = {
                                    when (layout) {
                                        CompanionLayout.FULLSCREEN -> onLayoutChange(CompanionLayout.SPLIT)
                                        CompanionLayout.SPLIT -> onLayoutChange(CompanionLayout.COLLAPSED)
                                        CompanionLayout.COLLAPSED -> Unit
                                    }
                                },
                            ).padding(horizontal = 16.dp)
                            .padding(top = 8.dp),
                ) {
                    SheetHandle()
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.audiobook_player_follow_along),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        FollowAlongPill(selectedTab = selectedTab, onSelectTab = onSelectTab)
                        IconButton(
                            onClick = {
                                onLayoutChange(
                                    if (layout == CompanionLayout.FULLSCREEN) CompanionLayout.SPLIT else CompanionLayout.FULLSCREEN,
                                )
                            },
                        ) {
                            Icon(
                                imageVector =
                                    if (layout == CompanionLayout.FULLSCREEN) {
                                        Icons.Rounded.CloseFullscreen
                                    } else {
                                        Icons.Rounded.OpenInFull
                                    },
                                contentDescription =
                                    stringResource(
                                        if (layout == CompanionLayout.FULLSCREEN) {
                                            R.string.audiobook_player_companion_collapse
                                        } else {
                                            R.string.audiobook_player_companion_fullscreen
                                        },
                                    ),
                                tint = colors.textPrimary,
                            )
                        }
                    }
                }
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp)
                            .padding(top = 8.dp)
                            .padding(bottom = if (layout == CompanionLayout.FULLSCREEN) 104.dp else 24.dp),
                ) {
                    when (selectedTab) {
                        FollowAlongTab.AUDIO -> {
                            CompanionSectionTitle(
                                icon = Icons.Rounded.QueueMusic,
                                title = stringResource(R.string.audiobook_player_chapters),
                            )
                            CompanionChaptersSection(
                                state = state,
                                onSelectTrack = { index -> controller.seekTo(index, 0L) },
                                onDownloadChapter = controller::downloadChapter,
                                onDeleteChapterDownload = controller::deleteChapterDownload,
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            CompanionSectionTitle(
                                icon = Icons.Rounded.Bookmark,
                                title = stringResource(R.string.audiobook_player_companion_bookmarks),
                            )
                            CompanionBookmarksSection(
                                state = state,
                                onOpenBookmark = controller.bookmarks::seekToBookmark,
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            ReadAlongTranscriptSection(
                                transcript = transcript,
                                positionMs = transcriptPositionMs,
                                expanded = false,
                                statusMessage = transcriptStatus,
                                syncing = transcriptSyncing,
                                canGenerateTranscript = canGenerateTranscript,
                                trackIndex = state.currentTrackIndex,
                                highlights = highlights,
                                onLoadTranscript = onLoadTranscript,
                                onGenerateTranscript = onGenerateTranscript,
                                onSeekToCue = onSeekToCue,
                                onHighlightSelection = onHighlightSelection,
                                onAddNoteSelection = onAddNoteSelection,
                                onLookupSelection = onLookupSelection,
                                onPlayPhrase = onPlayPhrase,
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            WhispersyncSection(
                                linkedBook = whispersyncBook,
                                chapters = whispersyncChapters,
                                progress = playbackProgress,
                                loadingText = whispersyncLoading,
                                statusMessage = whispersyncStatus,
                                onLinkClick = { showEpubPicker = true },
                                onUnlink = onUnlinkEpub,
                                onSwitchToReading = onSwitchToReading,
                            )
                        }

                        FollowAlongTab.TEXT -> {
                            WhispersyncSection(
                                linkedBook = whispersyncBook,
                                chapters = whispersyncChapters,
                                progress = playbackProgress,
                                loadingText = whispersyncLoading,
                                statusMessage = whispersyncStatus,
                                onLinkClick = { showEpubPicker = true },
                                onUnlink = onUnlinkEpub,
                                onSwitchToReading = onSwitchToReading,
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            ReadAlongTranscriptSection(
                                transcript = transcript,
                                positionMs = transcriptPositionMs,
                                expanded = true,
                                statusMessage = transcriptStatus,
                                syncing = transcriptSyncing,
                                canGenerateTranscript = canGenerateTranscript,
                                trackIndex = state.currentTrackIndex,
                                highlights = highlights,
                                onLoadTranscript = onLoadTranscript,
                                onGenerateTranscript = onGenerateTranscript,
                                onSeekToCue = onSeekToCue,
                                onHighlightSelection = onHighlightSelection,
                                onAddNoteSelection = onAddNoteSelection,
                                onLookupSelection = onLookupSelection,
                                onPlayPhrase = onPlayPhrase,
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            CompanionSectionTitle(
                                icon = Icons.Rounded.Bookmark,
                                title = stringResource(R.string.audiobook_player_companion_bookmarks),
                            )
                            CompanionBookmarksSection(
                                state = state,
                                onOpenBookmark = controller.bookmarks::seekToBookmark,
                            )
                        }
                    }
                }
            }
        }
        if (showEpubPicker) {
            WhispersyncPickerSheet(
                epubs = whispersyncEpubs,
                loading = false,
                onSelect = { book ->
                    onSelectEpub(book)
                    showEpubPicker = false
                },
                onDismiss = { showEpubPicker = false },
            )
        }
    }
}

@Composable
internal fun FloatingAudioBar(
    state: AudiobookPlaybackUiState,
    controller: AudiobookPlayerController,
    onCollapse: () -> Unit,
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
    Surface(
        modifier = modifier.fillMaxWidth().navigationBarsPadding(),
        shape = RoundedCornerShape(28.dp),
        color = colors.surface,
        tonalElevation = 6.dp,
        shadowElevation = 12.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
            IconButton(onClick = controller::skipBack15s) {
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
                        controller.togglePlayPause()
                    } else {
                        pendingPauseSound = false
                        uiSoundPlayer.play(UiSound.PLAY)
                        controller.togglePlayPause()
                    }
                },
                modifier = Modifier.size(44.dp),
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
                    label = "floatingPlayPauseIcon",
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
            IconButton(onClick = controller::skipForward30s) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Replay,
                        contentDescription = stringResource(R.string.audiobook_player_skip_forward_seconds_desc, state.skipForwardSeconds),
                        tint = colors.textPrimary,
                        modifier = Modifier.scale(scaleX = -1f, scaleY = 1f),
                    )
                    Text(
                        text = state.skipForwardSeconds.toString(),
                        color = colors.textPrimary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            IconButton(onClick = onCollapse) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.audiobook_player_companion_collapse),
                    tint = colors.textPrimary,
                )
            }
        }
    }
}

@Composable
private fun Modifier.companionVerticalDrag(
    onSwipeUp: () -> Unit,
    onSwipeDown: () -> Unit,
): Modifier {
    val currentOnSwipeUp by rememberUpdatedState(onSwipeUp)
    val currentOnSwipeDown by rememberUpdatedState(onSwipeDown)
    var totalDrag by remember { mutableStateOf(0f) }
    return pointerInput(Unit) {
        detectVerticalDragGestures(
            onDragStart = { totalDrag = 0f },
            onDragEnd = {
                if (totalDrag <= -COMPANION_DRAG_THRESHOLD_PX) {
                    currentOnSwipeUp()
                } else if (totalDrag >= COMPANION_DRAG_THRESHOLD_PX) {
                    currentOnSwipeDown()
                }
                totalDrag = 0f
            },
            onDragCancel = { totalDrag = 0f },
            onVerticalDrag = { change, dragAmount ->
                change.consume()
                totalDrag += dragAmount
            },
        )
    }
}
