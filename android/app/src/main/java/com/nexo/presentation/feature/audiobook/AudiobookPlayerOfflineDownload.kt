package com.nexo.presentation.feature.audiobook

import com.nexo.data.audiobook.AudiobookDownloadState
import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.data.local.dao.AudiobookTrackDao
import com.nexo.data.local.entity.AudiobookTrackEntity
import com.nexo.domain.model.AudiobookTrack
import com.nexo.domain.model.CatalogAudioTrack
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogMediaType
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Downloads the currently streamed audiobook chapters for offline use. */
internal class AudiobookPlayerOfflineDownload(
    private val downloader: AudiobookDownloader?,
    private val activeUserProvider: ActiveUserProvider,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AudiobookPlaybackUiState>,
    private val trackDao: AudiobookTrackDao,
) {
    fun download() {
        val downloader = downloader ?: return
        val snapshot = state.value
        val bookId = snapshot.bookId ?: return
        if (snapshot.isDownloadingOffline || snapshot.isOfflineDownloaded) return
        val sourceItemId = snapshot.sourceItemId ?: return
        val tracks = snapshot.tracks
        if (tracks.isEmpty() || tracks.any { it.remoteUrl.isNullOrBlank() }) return
        val userId = activeUserProvider.currentUserId() ?: return
        val catalogBook =
            CatalogBook(
                id = sourceItemId,
                provider = snapshot.bookProvider.orEmpty(),
                title = snapshot.title,
                authors = listOfNotNull(snapshot.author?.takeIf { it.isNotBlank() }),
                coverUrl = snapshot.coverPath?.takeIf { it.startsWith("http://") || it.startsWith("https://") },
                languages = emptyList(),
                subjects = emptyList(),
                downloadUrl = null,
                mediaType = CatalogMediaType.AUDIOBOOK,
                chapterCount = tracks.size,
                tracks =
                    tracks.mapIndexed { index, track ->
                        CatalogAudioTrack(
                            index = index,
                            title = track.title,
                            remoteUrl = track.remoteUrl.orEmpty(),
                            durationMs = track.durationMs,
                            byteSize = track.byteSize,
                        )
                    },
            )
        state.update { it.copy(isDownloadingOffline = true, offlineDownloadError = false) }
        scope.launch {
            try {
                downloader.download(userId, catalogBook).collect { result ->
                    when (result) {
                        is AudiobookDownloadState.Success -> {
                            val updatedTracks =
                                runCatching { trackDao.getTracksForBook(bookId) }
                                    .getOrDefault(emptyList())
                                    .map { it.toDomain() }
                            state.update { current ->
                                if (current.bookId != bookId) {
                                    current
                                } else {
                                    current.copy(
                                        isDownloadingOffline = false,
                                        isOfflineDownloaded = true,
                                        offlineDownloadError = false,
                                        tracks = updatedTracks.ifEmpty { current.tracks },
                                    )
                                }
                            }
                        }

                        is AudiobookDownloadState.Failure -> {
                            state.update { current ->
                                if (current.bookId == bookId) {
                                    current.copy(isDownloadingOffline = false, offlineDownloadError = true)
                                } else {
                                    current
                                }
                            }
                        }

                        AudiobookDownloadState.Idle,
                        is AudiobookDownloadState.Downloading,
                        -> Unit
                    }
                }
            } catch (err: CancellationException) {
                throw err
            } catch (_: Throwable) {
                state.update { current ->
                    if (current.bookId == bookId) {
                        current.copy(isDownloadingOffline = false, offlineDownloadError = true)
                    } else {
                        current
                    }
                }
            }
        }
    }
}

private fun AudiobookTrackEntity.toDomain(): AudiobookTrack =
    AudiobookTrack(
        id = id,
        bookId = bookId,
        trackIndex = trackIndex,
        title = title,
        localPath = localPath,
        remoteUrl = remoteUrl,
        durationMs = durationMs,
        byteSize = byteSize,
    )
