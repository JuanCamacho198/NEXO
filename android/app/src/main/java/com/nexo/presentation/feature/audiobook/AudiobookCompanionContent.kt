package com.nexo.presentation.feature.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.nexo.data.audiobook.AudiobookCue
import com.nexo.data.audiobook.AudiobookCueParser
import com.nexo.data.epub.EpubTextChapter
import com.nexo.domain.model.Book
import com.nexo.domain.model.Bookmark
import com.nexo.domain.model.formatAudiobookDuration
import com.nexo.ui.theme.nexoColors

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
) {
    val colors = nexoColors
    state.tracks.forEachIndexed { index, track ->
        val current = index == state.currentTrackIndex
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
    onLoadTranscript: () -> Unit,
    onGenerateTranscript: () -> Unit,
    onSeekToCue: (AudiobookCue) -> Unit,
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
                val activeCue = AudiobookCueParser.activeCue(cues, positionMs)
                val activeIndex = if (activeCue != null) cues.indexOfFirst { it === activeCue || it == activeCue } else -1
                val listState = rememberLazyListState()
                LaunchedEffect(activeIndex, transcript?.name) {
                    if (activeIndex >= 0) {
                        listState.animateScrollToItem(activeIndex)
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().height(if (expanded) 360.dp else 220.dp),
                ) {
                    itemsIndexed(cues) { index, cue ->
                        val active = index == activeIndex
                        Text(
                            text = cue.text,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) colors.accentOrange else colors.textPrimary,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) colors.accentOrange.copy(alpha = 0.16f) else Color.Transparent)
                                    .clickable { onSeekToCue(cue) }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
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
