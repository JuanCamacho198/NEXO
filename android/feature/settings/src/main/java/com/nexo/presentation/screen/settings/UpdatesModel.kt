package com.nexo.presentation.screen.settings

import com.nexo.domain.update.UpdateCandidate
import com.nexo.domain.update.UpdateDownloadError
import com.nexo.domain.update.UpdateDownloadState
import com.nexo.domain.update.UpdateUiState

/** What the update card under the header shows; one case per step of the shared spec. */
sealed interface UpdatesPanel {
    data object Hidden : UpdatesPanel

    data class Offer(
        val candidate: UpdateCandidate,
        val wifiBlocked: Boolean,
    ) : UpdatesPanel

    data class Downloading(
        val candidate: UpdateCandidate,
        val downloadedBytes: Long,
        val totalBytes: Long?,
    ) : UpdatesPanel

    data class Stalled(
        val candidate: UpdateCandidate,
    ) : UpdatesPanel

    data class Failed(
        val candidate: UpdateCandidate,
        val error: UpdateDownloadError,
    ) : UpdatesPanel

    data class Ready(
        val candidate: UpdateCandidate,
    ) : UpdatesPanel
}

fun updatesPanel(
    check: UpdateUiState,
    download: UpdateDownloadState,
    wifiBlocked: Boolean,
): UpdatesPanel {
    val candidate = (check as? UpdateUiState.Available)?.candidate ?: return UpdatesPanel.Hidden
    return when (download) {
        is UpdateDownloadState.Downloading -> UpdatesPanel.Downloading(candidate, download.downloadedBytes, download.totalBytes)
        is UpdateDownloadState.Stalled -> UpdatesPanel.Stalled(candidate)
        is UpdateDownloadState.Failed -> UpdatesPanel.Failed(candidate, download.error)
        is UpdateDownloadState.Ready -> UpdatesPanel.Ready(candidate)
        UpdateDownloadState.Idle -> UpdatesPanel.Offer(candidate, wifiBlocked)
    }
}

/** Remaining seconds, or null while the rate is not steady enough to promise one. */
fun remainingSeconds(
    downloadedBytes: Long,
    totalBytes: Long?,
    elapsedMillis: Long,
    startBytes: Long,
): Long? {
    if (totalBytes == null || elapsedMillis < MIN_ETA_SAMPLE_MS) return null
    val rate = (downloadedBytes - startBytes) * MILLIS_PER_SECOND / elapsedMillis
    if (rate <= 0) return null
    return (totalBytes - downloadedBytes).coerceAtLeast(0) / rate
}

private const val MIN_ETA_SAMPLE_MS = 3_000L
private const val MILLIS_PER_SECOND = 1_000L
