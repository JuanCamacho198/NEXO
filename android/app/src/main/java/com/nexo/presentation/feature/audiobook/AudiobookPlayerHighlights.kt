package com.nexo.presentation.feature.audiobook

import com.nexo.domain.model.AudiobookHighlightRange
import com.nexo.domain.model.Highlight
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** Audiobook highlight persistence and observation for the read-along companion. */
internal class AudiobookPlayerHighlights(
    private val readerRepository: ReaderRepository,
    private val activeUserProvider: ActiveUserProvider,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AudiobookPlaybackUiState>,
) {
    private var observeJob: Job? = null

    fun observe(
        bookId: String,
        userId: String,
    ) {
        observeJob?.cancel()
        observeJob =
            scope.launch {
                readerRepository.observeHighlights(bookId, userId).collect { rows ->
                    val audioHighlights =
                        rows
                            .filter { it.deletedAtEpochMillis == null && AudiobookHighlightRange.decode(it.cfiRange) != null }
                            .sortedWith(
                                compareBy(
                                    { AudiobookHighlightRange.decode(it.cfiRange)?.trackIndex ?: Int.MAX_VALUE },
                                    { AudiobookHighlightRange.decode(it.cfiRange)?.startMs ?: Long.MAX_VALUE },
                                ),
                            )
                    state.update { current ->
                        if (current.bookId == bookId) current.copy(highlights = audioHighlights) else current
                    }
                }
            }
    }

    fun add(
        range: AudiobookHighlightRange,
        text: String,
        color: String,
        note: String? = null,
    ) {
        val current = state.value
        val bookId = current.bookId ?: return
        val userId = activeUserProvider.currentUserId() ?: return
        if (text.isBlank()) return
        val highlight =
            Highlight(
                id = UUID.randomUUID().toString(),
                bookId = bookId,
                cfiRange = range.encode(),
                textContent = text,
                note = note?.trim()?.takeIf { it.isNotEmpty() },
                color = color,
                updatedAtEpochMillis = readerRepository.stampNowMillis(),
                deletedAtEpochMillis = null,
            )
        scope.launch {
            readerRepository.upsertHighlight(highlight, userId)
            state.update { latest ->
                if (latest.bookId == bookId) {
                    latest.copy(
                        highlights =
                            (latest.highlights.filterNot { it.id == highlight.id } + highlight)
                                .sortedWith(
                                    compareBy(
                                        { AudiobookHighlightRange.decode(it.cfiRange)?.trackIndex ?: Int.MAX_VALUE },
                                        { AudiobookHighlightRange.decode(it.cfiRange)?.startMs ?: Long.MAX_VALUE },
                                    ),
                                ),
                    )
                } else {
                    latest
                }
            }
        }
    }
}
