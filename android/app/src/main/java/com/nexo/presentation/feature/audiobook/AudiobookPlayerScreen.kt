package com.nexo.presentation.feature.audiobook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.R
import com.nexo.domain.model.Book
import com.nexo.domain.model.formatAudiobookDuration
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.ui.components.atoms.CoverThumbnail
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.layout.withoutBottom
import com.nexo.ui.theme.nexoColors
import kotlinx.coroutines.flow.flowOf

/**
 * Minimal WU3B audiobook shell: cover, title, metadata and chapter list.
 * WU4B replaces this with the Media3 ExoPlayer and mini-player.
 */
@Composable
fun AudiobookPlayerScreen(
    contentPadding: PaddingValues,
    bookId: String,
    libraryRepository: LibraryRepository,
    activeUserProvider: ActiveUserProvider,
    onNavigateBack: () -> Unit,
) {
    val colors = nexoColors
    val userId by activeUserProvider.userId.collectAsStateWithLifecycle(initialValue = null)
    val bookFlow = remember(userId) { userId?.let { libraryRepository.observeBookById(bookId, it) } }
    val book by (bookFlow ?: flowOf<Book?>(null)).collectAsStateWithLifecycle(initialValue = null)
    val tracks by remember(bookId) { libraryRepository.observeAudiobookTracks(bookId) }.collectAsStateWithLifecycle(initialValue = emptyList())

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(contentPadding.withoutBottom()),
    ) {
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
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                val currentBook = book
                if (currentBook == null) {
                    Text(
                        text = stringResource(R.string.audiobook_player_no_book),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CoverThumbnail(
                                coverPath = currentBook.coverPath,
                                contentDescription = stringResource(R.string.library_cover_content_description),
                                modifier =
                                    Modifier
                                        .size(width = 96.dp, height = 144.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = currentBook.title,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                currentBook.author?.let { author ->
                                    Text(
                                        text = author,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Headphones,
                                        contentDescription = stringResource(R.string.library_audiobook_content_description),
                                        tint = colors.accentOrange,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    val chapters = tracks.size
                                    val meta =
                                        if (chapters > 0) {
                                            "${formatAudiobookDuration(tracks.sumOf { it.durationMs })} · " +
                                                pluralStringResource(R.plurals.library_audiobook_chapters, chapters, chapters)
                                        } else {
                                            formatAudiobookDuration(0L)
                                        }
                                    Text(
                                        text = meta,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.textSecondary,
                                    )
                                }
                            }
                        }
                        Text(
                            text = stringResource(R.string.audiobook_player_ready),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.audiobook_player_chapters),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                        )
                    }
                }
            }
            items(tracks, key = { it.id }) { track ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${track.trackIndex + 1}. ${track.title}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = formatAudiobookDuration(track.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }
}
