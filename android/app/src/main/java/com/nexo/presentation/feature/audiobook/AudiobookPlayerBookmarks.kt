package com.nexo.presentation.feature.audiobook

import com.nexo.domain.model.Bookmark
import com.nexo.domain.model.ReadingPosition
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** Audio bookmark creation, observation and navigation for the audiobook player. */
internal class AudiobookPlayerBookmarks(
    private val readerRepository: ReaderRepository,
    private val activeUserProvider: ActiveUserProvider,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AudiobookPlaybackUiState>,
    private val events: MutableSharedFlow<AudiobookPlayerEvent>,
    private val seekTo: (Int, Long) -> Unit,
) {
    private var observeJob: Job? = null

    fun observe(
        bookId: String,
        userId: String,
    ) {
        observeJob?.cancel()
        observeJob =
            scope.launch {
                readerRepository.observeBookmarks(bookId, userId).collect { rows ->
                    val audioBookmarks =
                        rows
                            .filter { it.deletedAtEpochMillis == null && ReadingPosition.decode(it.cfiLocation) is ReadingPosition.AudioPosition }
                            .sortedByDescending { it.updatedAtEpochMillis }
                    state.update { current -> if (current.bookId == bookId) current.copy(bookmarks = audioBookmarks) else current }
                }
            }
    }

    fun addBookmark() {
        val current = state.value
        val bookId = current.bookId ?: return
        val track = current.currentTrack ?: return
        val userId = activeUserProvider.currentUserId() ?: return
        val position = ReadingPosition.AudioPosition(current.currentTrackIndex, current.positionMs)
        val bookmark =
            Bookmark(
                id = UUID.randomUUID().toString(),
                bookId = bookId,
                cfiLocation = position.encode(),
                titleOrSnippet = "${track.title} · ${formatAudiobookClock(current.positionMs)}",
                updatedAtEpochMillis = readerRepository.stampNowMillis(),
                deletedAtEpochMillis = null,
            )
        scope.launch {
            readerRepository.upsertBookmark(bookmark, userId)
            state.update { latest ->
                if (latest.bookId == bookId) {
                    latest.copy(bookmarks = listOf(bookmark) + latest.bookmarks.filterNot { it.id == bookmark.id })
                } else {
                    latest
                }
            }
            events.tryEmit(AudiobookPlayerEvent.BookmarkSaved(bookmark.id))
        }
    }

    fun seekToBookmark(bookmark: Bookmark) {
        val position = ReadingPosition.decode(bookmark.cfiLocation) as? ReadingPosition.AudioPosition ?: return
        seekTo(position.trackIndex, position.positionMs)
    }
}
