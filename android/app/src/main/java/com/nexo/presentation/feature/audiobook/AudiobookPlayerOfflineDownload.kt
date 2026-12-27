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
import kotlinx.coroutines.Job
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
    private val backgroundDownloads: AudiobookBackgroundDownloadManager? = null,
) {
    private var observeJob: Job? = null

    fun download() {
        val snapshot = state.value
        val bookId = snapshot.bookId ?: return
        if (snapshot.isDownloadingOffline || snapshot.isOfflineDownloaded) return
        val sourceItemId = snapshot.sourceItemId ?: return
        val tracks = snapshot.tracks
        if (tracks.isEmpty() || tracks.any { it.remoteUrl.isNullOrBlank() }) return
        val userId = activeUserProvider.currentUserId() ?: return
        val background = backgroundDownloads
        val directDownloader = downloader
        if (background == null && directDownloader == null) return
        val catalogBook = buildCatalogBook(sourceItemId, snapshot, tracks)
        state.update { it.copy(isDownloadingOffline = true, offlineDownloadError = false) }
        if (background != null) {
            background.enqueue(userId, catalogBook)
            observe(bookId, sourceItemId)
            return
        }
        scope.launch {
            try {
                directDownloader!!.download(userId, catalogBook).collect { result -> applyState(bookId, result) }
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

    /** Reattaches to an in-flight background download after screen/process recreation. */
    fun observeExisting() {
        val background = backgroundDownloads ?: return
        val snapshot = state.value
        val bookId = snapshot.bookId ?: return
        if (snapshot.isOfflineDownloaded) return
        val sourceItemId = snapshot.sourceItemId ?: return
        observe(bookId, sourceItemId, background)
    }

    fun cancel() {
        val snapshot = state.value
        val bookId = snapshot.bookId
        observeJob?.cancel()
        observeJob = null
        val sourceItemId = snapshot.sourceItemId
        if (backgroundDownloads != null && sourceItemId != null) {
            backgroundDownloads.cancel(sourceItemId)
        }
        state.update { current ->
            if (current.bookId == bookId) {
                current.copy(isDownloadingOffline = false, offlineDownloadError = false)
            } else {
                current
            }
        }
    }

    fun downloadChapter(trackIndex: Int) {
        val snapshot = state.value
        val bookId = snapshot.bookId ?: return
        val directDownloader = downloader ?: return
        if (trackIndex in snapshot.downloadingChapterIndices) return
        val target = snapshot.tracks.firstOrNull { it.trackIndex == trackIndex } ?: return
        if (!target.localPath.isNullOrBlank() || target.remoteUrl.isNullOrBlank()) return

        state.update { current ->
            if (current.bookId == bookId) {
                current.copy(
                    downloadingChapterIndices = current.downloadingChapterIndices + trackIndex,
                    offlineDownloadError = false,
                )
            } else {
                current
            }
        }
        scope.launch {
            try {
                val result = directDownloader.downloadChapter(bookId, trackIndex)
                if (result.isSuccess) {
                    refreshTracks(bookId, clearChapterIndex = trackIndex, hadError = false)
                } else {
                    state.update { current ->
                        if (current.bookId == bookId) {
                            current.copy(
                                downloadingChapterIndices = current.downloadingChapterIndices - trackIndex,
                                offlineDownloadError = true,
                            )
                        } else {
                            current
                        }
                    }
                }
            } catch (err: CancellationException) {
                throw err
            } catch (_: Throwable) {
                state.update { current ->
                    if (current.bookId == bookId) {
                        current.copy(
                            downloadingChapterIndices = current.downloadingChapterIndices - trackIndex,
                            offlineDownloadError = true,
                        )
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun deleteChapterDownload(trackIndex: Int) {
        val snapshot = state.value
        val bookId = snapshot.bookId ?: return
        val directDownloader = downloader ?: return
        val target = snapshot.tracks.firstOrNull { it.trackIndex == trackIndex } ?: return
        if (target.localPath.isNullOrBlank() || target.remoteUrl.isNullOrBlank()) return

        scope.launch {
            try {
                directDownloader.deleteChapterDownload(bookId, trackIndex)
                refreshTracks(bookId, hadError = false)
            } catch (err: CancellationException) {
                throw err
            } catch (_: Throwable) {
                state.update { current ->
                    if (current.bookId == bookId) {
                        current.copy(offlineDownloadError = true)
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun removeOfflineAudio() {
        val snapshot = state.value
        val bookId = snapshot.bookId ?: return
        val directDownloader = downloader ?: return
        if (snapshot.isRemovingOfflineAudio || !snapshot.hasRemovableOfflineAudio) return

        state.update { current ->
            if (current.bookId == bookId) {
                current.copy(isRemovingOfflineAudio = true, offlineDownloadError = false)
            } else {
                current
            }
        }
        scope.launch {
            try {
                directDownloader.removeOfflineAudio(bookId)
                refreshTracks(bookId, clearRemoving = true, hadError = false)
            } catch (err: CancellationException) {
                throw err
            } catch (_: Throwable) {
                state.update { current ->
                    if (current.bookId == bookId) {
                        current.copy(isRemovingOfflineAudio = false, offlineDownloadError = true)
                    } else {
                        current
                    }
                }
            }
        }
    }

    private suspend fun refreshTracks(
        bookId: String,
        clearChapterIndex: Int? = null,
        clearRemoving: Boolean = false,
        hadError: Boolean = false,
    ) {
        val updatedTracks =
            runCatching { trackDao.getTracksForBook(bookId) }
                .getOrDefault(emptyList())
                .map { it.toDomain() }
                .sortedBy { it.trackIndex }
        state.update { current ->
            if (current.bookId != bookId) {
                current
            } else {
                val effectiveTracks = updatedTracks.ifEmpty { current.tracks }
                val allOffline = effectiveTracks.isNotEmpty() && effectiveTracks.all { !it.localPath.isNullOrBlank() }
                current.copy(
                    tracks = effectiveTracks,
                    isOfflineDownloaded = allOffline,
                    offlineDownloadError = hadError,
                    downloadingChapterIndices =
                        if (clearChapterIndex != null) {
                            current.downloadingChapterIndices - clearChapterIndex
                        } else {
                            current.downloadingChapterIndices
                        },
                    isRemovingOfflineAudio = if (clearRemoving) false else current.isRemovingOfflineAudio,
                )
            }
        }
    }

    private fun observe(
        bookId: String,
        sourceItemId: String,
        background: AudiobookBackgroundDownloadManager? = backgroundDownloads,
    ) {
        val manager = background ?: return
        observeJob?.cancel()
        observeJob =
            scope.launch {
                try {
                    manager.observe(sourceItemId).collect { result ->
                        when (result) {
                            is AudiobookDownloadState.Idle -> {
                                state.update { current ->
                                    if (current.bookId == bookId && current.isDownloadingOffline) {
                                        current.copy(isDownloadingOffline = false)
                                    } else {
                                        current
                                    }
                                }
                            }
                            is AudiobookDownloadState.Downloading -> {
                                state.update { current ->
                                    if (current.bookId == bookId) {
                                        current.copy(isDownloadingOffline = true, offlineDownloadError = false)
                                    } else {
                                        current
                                    }
                                }
                            }
                            else -> applyState(bookId, result)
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

    private suspend fun applyState(
        bookId: String,
        result: AudiobookDownloadState,
    ) {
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

    private fun buildCatalogBook(
        sourceItemId: String,
        snapshot: AudiobookPlaybackUiState,
        tracks: List<com.nexo.domain.model.AudiobookTrack>,
    ): CatalogBook =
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
