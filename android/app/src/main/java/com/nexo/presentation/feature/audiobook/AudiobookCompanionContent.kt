package com.nexo.presentation.feature.audiobook

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.nexo.R
import com.nexo.data.audiobook.AudiobookCue
import com.nexo.data.audiobook.AudiobookCueParser
import com.nexo.data.epub.EpubTextChapter
import com.nexo.domain.model.AudiobookHighlightRange
import com.nexo.domain.model.Book
import com.nexo.domain.model.Bookmark
import com.nexo.domain.model.Highlight
import com.nexo.domain.model.HighlightColor
import com.nexo.domain.model.formatAudiobookDuration
import com.nexo.ui.theme.nexoColors
import kotlinx.coroutines.launch

@Composable
internal fun CompanionSectionTitle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
) {
    val colors = nexoColors
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accentOrange,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
    }
}

@Composable
internal fun CompanionChaptersSection(
    state: AudiobookPlaybackUiState,
    onSelectTrack: (Int) -> Unit,
    onDownloadChapter: (Int) -> Unit = {},
    onDeleteChapterDownload: (Int) -> Unit = {},
) {
    val colors = nexoColors
    state.tracks.forEachIndexed { index, track ->
        val current = index == state.currentTrackIndex
        val hasRemote = !track.remoteUrl.isNullOrBlank()
        val isLocal = !track.localPath.isNullOrBlank()
        val isDownloading = track.trackIndex in state.downloadingChapterIndices
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (current) colors.surfaceVariant else Color.Transparent)
                    .clickable { onSelectTrack(index) }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.audiobook_player_chapter_item, index + 1, track.title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                color = if (current) colors.accentOrange else colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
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
                            modifier = Modifier.padding(6.dp).size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.accentOrange,
                        )
                    }
                    !isLocal -> {
                        IconButton(
                            onClick = { onDownloadChapter(track.trackIndex) },
                            modifier = Modifier.size(30.dp),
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
                            onClick = { onDeleteChapterDownload(track.trackIndex) },
                            modifier = Modifier.size(30.dp),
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

@Composable
internal fun CompanionBookmarksSection(
    state: AudiobookPlaybackUiState,
    onOpenBookmark: (Bookmark) -> Unit,
) {
    val colors = nexoColors
    if (state.bookmarks.isEmpty()) {
        Text(
            text = stringResource(R.string.audiobook_player_companion_no_bookmarks),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        )
        return
    }
    state.bookmarks.forEach { bookmark ->
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceVariant.copy(alpha = 0.6f))
                    .clickable { onOpenBookmark(bookmark) }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Bookmark,
                contentDescription = null,
                tint = colors.accentOrange,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = bookmark.titleOrSnippet,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun WhispersyncSection(
    linkedBook: Book?,
    chapters: List<EpubTextChapter>,
    progress: Float,
    loadingText: Boolean,
    statusMessage: String?,
    onLinkClick: () -> Unit,
    onUnlink: () -> Unit,
    onSwitchToReading: (String) -> Unit,
) {
    val colors = nexoColors
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Link,
                    contentDescription = null,
                    tint = colors.accentOrange,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.audiobook_player_whispersync_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (linkedBook == null) {
                Text(
                    text = stringResource(R.string.audiobook_player_link_epub_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                )
                Spacer(modifier = Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = onLinkClick,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.audiobook_player_link_epub),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.audiobook_player_link_epub_linked, linkedBook.title),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accentOrange,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(8.dp))
                when {
                    loadingText -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accentOrange,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.audiobook_player_whispersync_loading),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary,
                            )
                        }
                    }
                    chapters.isEmpty() -> {
                        Text(
                            text = stringResource(R.string.audiobook_player_whispersync_no_text),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                        )
                    }
                    else -> {
                        val position = whispersyncPosition(chapters, progress)
                        if (position != null) {
                            Text(
                                text = stringResource(R.string.audiobook_player_whispersync_chapter, position.chapterIndex + 1, chapters.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            val listState = rememberLazyListState()
                            LaunchedEffect(position.chapterIndex, position.paragraphIndex, chapters.size) {
                                listState.animateScrollToItem(position.paragraphIndex)
                            }
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxWidth().height(220.dp),
                            ) {
                                itemsIndexed(position.chapter.paragraphs) { index, paragraph ->
                                    val active = index == position.paragraphIndex
                                    Text(
                                        text = paragraph,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (active) colors.accentOrange else colors.textPrimary,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 2.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (active) colors.accentOrange.copy(alpha = 0.16f) else Color.Transparent)
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        onClick = { onSwitchToReading(linkedBook.id) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = stringResource(R.string.audiobook_player_switch_to_reading),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    TextButton(onClick = onUnlink) {
                        Text(
                            text = stringResource(R.string.audiobook_player_unlink_epub),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
            statusMessage?.takeIf { it.isNotBlank() }?.let { message ->
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.errorSoft,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WhispersyncPickerSheet(
    epubs: List<Book>,
    loading: Boolean,
    onSelect: (Book) -> Unit,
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
            Text(
                text = stringResource(R.string.audiobook_player_link_epub_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.audiobook_player_whispersync_library_section),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            when {
                loading -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.accentOrange,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.audiobook_player_whispersync_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                        )
                    }
                }
                epubs.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.audiobook_player_link_epub_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                    )
                }
                else -> {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                        items(epubs, key = { it.id }) { book ->
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { onSelect(book) }
                                        .padding(horizontal = 8.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = book.title,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    book.author?.takeIf { it.isNotBlank() }?.let { author ->
                                        Text(
                                            text = author,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReadAlongTranscriptSection(
    transcript: LoadedTranscript?,
    positionMs: Long,
    expanded: Boolean,
    statusMessage: String?,
    syncing: Boolean,
    canGenerateTranscript: Boolean = false,
    trackIndex: Int,
    highlights: List<Highlight>,
    onLoadTranscript: () -> Unit,
    onGenerateTranscript: () -> Unit,
    onSeekToCue: (AudiobookCue) -> Unit,
    onHighlightSelection: (AudiobookHighlightRange, String, String) -> Unit,
    onAddNoteSelection: (AudiobookHighlightRange, String) -> Unit,
    onLookupSelection: (String) -> Unit,
    onPlayPhrase: (AudiobookCue) -> Unit,
) {
    val colors = nexoColors
    val currentOnSeekToCue by rememberUpdatedState(onSeekToCue)
    val currentOnHighlightSelection by rememberUpdatedState(onHighlightSelection)
    val currentOnAddNoteSelection by rememberUpdatedState(onAddNoteSelection)
    val currentOnLookupSelection by rememberUpdatedState(onLookupSelection)
    val currentOnPlayPhrase by rememberUpdatedState(onPlayPhrase)
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var selection by remember(transcript?.name) { mutableStateOf<CueSelection?>(null) }
    var autoScrollEnabled by remember(transcript?.name) { mutableStateOf(true) }
    var searchQuery by remember(transcript?.name) { mutableStateOf("") }
    var activeMatchCursor by remember(transcript?.name, searchQuery) { mutableIntStateOf(0) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Subtitles,
                    contentDescription = null,
                    tint = colors.accentOrange,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.audiobook_player_follow_text_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (syncing) {
                    Text(
                        text = stringResource(R.string.audiobook_player_transcript_syncing),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accentOrange,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    transcript?.let { loaded ->
                        Text(
                            text = loaded.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            val cues = transcript?.cues.orEmpty()
            if (cues.isEmpty()) {
                Text(
                    text = stringResource(R.string.audiobook_player_transcript_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                )
                Spacer(modifier = Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = onLoadTranscript,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.audiobook_player_transcript_load),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                if (canGenerateTranscript) {
                    FilledTonalButton(
                        onClick = onGenerateTranscript,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.audiobook_player_transcript_generate),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.surface.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.audiobook_player_transcript_desktop_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            } else {
                val searchMatches = remember(cues, searchQuery) { findTranscriptMatches(cues, searchQuery) }
                val totalOccurrences = remember(searchMatches) { countTranscriptOccurrences(searchMatches) }
                val safeMatchCursor =
                    if (searchMatches.isEmpty()) 0 else activeMatchCursor.coerceIn(0, searchMatches.lastIndex)
                val focusedSearchCueIndex = searchMatches.getOrNull(safeMatchCursor)?.cueIndex ?: -1
                val activeCue = AudiobookCueParser.activeCue(cues, positionMs)
                val activeIndex = if (activeCue != null) cues.indexOfFirst { it === activeCue || it == activeCue } else -1
                val activeWords = remember(activeCue) { activeCue?.let { AudiobookCueParser.resolveCueWords(it) }.orEmpty() }
                val activeWordIndex =
                    remember(activeWords, positionMs) {
                        AudiobookCueParser.findActiveWordIndex(activeWords, positionMs)
                    }
                val listState = rememberLazyListState()
                val listHeight = if (expanded) 360.dp else 220.dp
                val followOffsetPx =
                    with(androidx.compose.ui.platform.LocalDensity.current) {
                        -(listHeight.toPx() * FOLLOW_VOICE_OFFSET_FRACTION).toInt()
                    }
                LaunchedEffect(searchQuery, safeMatchCursor, searchMatches.size) {
                    if (searchQuery.isNotBlank() && focusedSearchCueIndex >= 0) {
                        autoScrollEnabled = false
                        listState.animateScrollToItem(focusedSearchCueIndex)
                    }
                }
                LaunchedEffect(activeIndex, transcript?.name, autoScrollEnabled) {
                    if (autoScrollEnabled && activeIndex >= 0) {
                        listState.animateScrollToItem(activeIndex, followOffsetPx)
                    }
                }
                TranscriptSearchBar(
                    query = searchQuery,
                    onQueryChange = {
                        searchQuery = it
                        activeMatchCursor = 0
                    },
                    matchCount = searchMatches.size,
                    occurrenceCount = totalOccurrences,
                    currentMatchIndex = safeMatchCursor,
                    onPreviousMatch = {
                        if (searchMatches.isNotEmpty()) {
                            activeMatchCursor =
                                if (safeMatchCursor == 0) searchMatches.lastIndex else safeMatchCursor - 1
                        }
                    },
                    onNextMatch = {
                        if (searchMatches.isNotEmpty()) {
                            activeMatchCursor = (safeMatchCursor + 1) % searchMatches.size
                        }
                    },
                    onClear = {
                        searchQuery = ""
                        activeMatchCursor = 0
                    },
                )
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(listHeight)
                            .clip(RoundedCornerShape(8.dp)),
                ) {
                    LazyColumn(
                        state = listState,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(listHeight)
                                .detectUserScrollDrag { autoScrollEnabled = false },
                    ) {
                        itemsIndexed(cues) { index, cue ->
                            val active = index == activeIndex
                            val isFocusedSearchHit = index == focusedSearchCueIndex
                            var layoutResult by remember(cue) { mutableStateOf<TextLayoutResult?>(null) }
                            val annotated =
                                buildCueAnnotatedText(
                                    cue = cue,
                                    trackIndex = trackIndex,
                                    highlights = highlights,
                                    selection = selection?.takeIf { it.cueIndex == index },
                                    selectionColor = colors.accentOrange,
                                    textColor = colors.textPrimary,
                                    isActiveCue = active,
                                    activeWordIndex = if (active) activeWordIndex else -1,
                                    words = if (active) activeWords else emptyList(),
                                    positionMs = positionMs,
                                    accentColor = colors.accentOrange,
                                    searchQuery = searchQuery,
                                    searchHighlightColor = colors.accentOrange,
                                )
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            when {
                                                active -> colors.accentOrange.copy(alpha = 0.14f)
                                                isFocusedSearchHit -> colors.accentOrange.copy(alpha = 0.09f)
                                                else -> Color.Transparent
                                            },
                                        )
                                        .drawBehind {
                                            if (active) {
                                                drawRect(
                                                    color = colors.accentOrange.copy(alpha = 0.85f),
                                                    topLeft = Offset.Zero,
                                                    size = Size(ACTIVE_CUE_BAR_WIDTH.toPx(), size.height),
                                                )
                                            }
                                        },
                            ) {
                                Text(
                                    text = annotated,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textPrimary,
                                    onTextLayout = { layoutResult = it },
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(
                                                start = if (active) 12.dp else 8.dp,
                                                end = 8.dp,
                                                top = 8.dp,
                                                bottom = 8.dp,
                                            ).cueSelectionGestures(
                                                key = cue,
                                                layoutProvider = { layoutResult },
                                                onTap = {
                                                    if (selection != null) {
                                                        selection = null
                                                    } else {
                                                        currentOnSeekToCue(cue)
                                                    }
                                                },
                                                onSelectWord = { start, end ->
                                                    selection =
                                                        normalizeCueSelection(index, start, end, cue.text)?.selection
                                                },
                                                onExtendSelection = { _, _, start, end ->
                                                    selection =
                                                        normalizeCueSelection(index, start, end, cue.text)?.selection
                                                },
                                            ),
                                )
                            }
                        }
                    }
                    val currentSelection = selection
                    val selectedCue = currentSelection?.let { cues.getOrNull(it.cueIndex) }
                    val selectedVisibleItem =
                        currentSelection?.let { selected ->
                            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == selected.cueIndex }
                        }
                    val viewportHeight = listState.layoutInfo.viewportSize.height
                    if (
                        currentSelection != null &&
                        selectedCue != null &&
                        selectedVisibleItem != null &&
                        viewportHeight > 0
                    ) {
                        val selectedText =
                            selectedCue.text.substring(
                                currentSelection.startChar.coerceIn(0, selectedCue.text.length),
                                currentSelection.endChar.coerceIn(0, selectedCue.text.length),
                            )
                        val gapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 6.dp.roundToPx() }
                        val menuReservePx = with(androidx.compose.ui.platform.LocalDensity.current) { 64.dp.roundToPx() }
                        val below = selectedVisibleItem.offset + selectedVisibleItem.size + gapPx
                        val above = selectedVisibleItem.offset - menuReservePx - gapPx
                        val menuY =
                            when {
                                below + menuReservePx <= viewportHeight -> below
                                above >= 0 -> above
                                else -> below.coerceIn(0, maxOf(0, viewportHeight - menuReservePx))
                            }
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.TopStart)
                                    .offset { IntOffset(0, menuY) }
                                    .padding(horizontal = 2.dp)
                                    .zIndex(2f),
                        ) {
                            AudiobookSelectionMenu(
                                swatches = HighlightColor.defaultHexList(),
                                onColorSelected = { hex ->
                                    val range = audioRangeForSelection(trackIndex, selectedCue, currentSelection)
                                    currentOnHighlightSelection(range, selectedText, hex)
                                    selection = null
                                },
                                onAddNote = {
                                    val range = audioRangeForSelection(trackIndex, selectedCue, currentSelection)
                                    currentOnAddNoteSelection(range, selectedText)
                                    selection = null
                                },
                                onDictionary = {
                                    currentOnLookupSelection(selectedText)
                                    selection = null
                                },
                                onCopy = {
                                    scope.launch {
                                        clipboard.setClipEntry(
                                            ClipEntry(ClipData.newPlainText("selection", selectedText)),
                                        )
                                    }
                                    selection = null
                                },
                                onPlayPhrase = {
                                    currentOnPlayPhrase(selectedCue)
                                    selection = null
                                },
                            )
                        }
                    }
                    if (!autoScrollEnabled && activeIndex >= 0) {
                        Row(
                            modifier =
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 8.dp)
                                    .zIndex(3f)
                                    .clip(CircleShape)
                                    .background(colors.accentOrange)
                                    .clickable { autoScrollEnabled = true }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = colors.onAccentOrange,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.audiobook_player_follow_voice),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onAccentOrange,
                            )
                        }
                    }
                }
            }
            statusMessage?.takeIf { it.isNotBlank() }?.let { message ->
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.errorSoft,
                )
            }
        }
    }
}

private val ACTIVE_CUE_BAR_WIDTH = 3.dp

private const val FOLLOW_VOICE_OFFSET_FRACTION = 0.30f

@Composable
private fun TranscriptSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    matchCount: Int,
    occurrenceCount: Int,
    currentMatchIndex: Int,
    onPreviousMatch: () -> Unit,
    onNextMatch: () -> Unit,
    onClear: () -> Unit,
) {
    val colors = nexoColors
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surface.copy(alpha = 0.85f))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.audiobook_player_transcript_search_placeholder),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentOrange),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotBlank()) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text =
                    if (matchCount == 0) {
                        stringResource(R.string.audiobook_player_transcript_search_no_matches)
                    } else {
                        stringResource(
                            R.string.audiobook_player_transcript_search_count,
                            currentMatchIndex + 1,
                            matchCount,
                            occurrenceCount,
                        )
                    },
                style = MaterialTheme.typography.labelSmall,
                color = if (matchCount == 0) colors.errorSoft else colors.accentOrange,
                maxLines = 1,
            )
            if (matchCount > 1) {
                IconButton(
                    onClick = onPreviousMatch,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.audiobook_player_transcript_search_prev),
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(
                    onClick = onNextMatch,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.audiobook_player_transcript_search_next),
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            IconButton(
                onClick = onClear,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.audiobook_player_transcript_search_clear),
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
