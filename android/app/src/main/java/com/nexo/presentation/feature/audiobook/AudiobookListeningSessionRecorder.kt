package com.nexo.presentation.feature.audiobook

import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Mirrors the reader session recorder for audiobooks: ticks every minute while
 * playing and flushes on pause/stop with the same one-minute minimum, so
 * listening minutes count toward daily streaks and stats.
 */
internal class AudiobookListeningSessionRecorder(
    private val readingStatsRepository: ReadingStatsRepository?,
    private val activeUserProvider: ActiveUserProvider,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val tickIntervalMs: Long = LISTENING_TICK_MS,
) {
    private var tickerJob: Job? = null
    private var sessionStartMs: Long = NO_SESSION
    private var sessionBookId: String? = null

    fun onPlaybackChanged(
        bookId: String?,
        isPlaying: Boolean,
    ) {
        if (bookId.isNullOrBlank() || !isPlaying) {
            stop()
            return
        }
        if (sessionBookId != null && sessionBookId != bookId) {
            flush(minimumMinutes = 1L)
            sessionStartMs = clock()
        }
        sessionBookId = bookId
        if (sessionStartMs < 0L) {
            sessionStartMs = clock()
        }
        if (tickerJob?.isActive != true) {
            tickerJob =
                scope.launch {
                    while (isActive) {
                        delay(tickIntervalMs)
                        flush(minimumMinutes = 1L)
                    }
                }
        }
    }

    fun stop() {
        tickerJob?.cancel()
        tickerJob = null
        flush(minimumMinutes = 1L)
        sessionStartMs = NO_SESSION
        sessionBookId = null
    }

    private fun flush(minimumMinutes: Long) {
        val bookId = sessionBookId ?: return
        if (sessionStartMs < 0L) return
        val now = clock()
        val elapsed = now - sessionStartMs
        if (elapsed <= 0L) return
        val intervalStart = sessionStartMs
        sessionStartMs = now
        val repository = readingStatsRepository ?: return
        val userId = activeUserProvider.currentUserId() ?: return
        val computedMinutes = elapsed / MILLIS_PER_MINUTE
        val minutes =
            if (minimumMinutes > 0L) {
                computedMinutes.coerceAtLeast(minimumMinutes)
            } else {
                computedMinutes
            }
        if (minutes <= 0L) return
        scope.launch {
            repository.updateReadingTime(bookId, userId, minutes)
            repository.recordReadingSession(
                bookId = bookId,
                startTimeEpochMillis = intervalStart,
                durationMinutes = minutes.toInt(),
                userId = userId,
            )
        }
    }

    private companion object {
        const val MILLIS_PER_MINUTE = 60_000L
        const val NO_SESSION = -1L
    }
}

internal const val LISTENING_TICK_MS = 60_000L
