package com.nexo.presentation.feature.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
