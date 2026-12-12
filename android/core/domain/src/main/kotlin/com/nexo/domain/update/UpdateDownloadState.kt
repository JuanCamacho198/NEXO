package com.nexo.domain.update

enum class UpdateDownloadError {
    OFFLINE,
    NO_SPACE,
    SERVER,
    CORRUPT,
}

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState

    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long?,
    ) : UpdateDownloadState

    data class Stalled(
        val downloadedBytes: Long,
        val totalBytes: Long?,
    ) : UpdateDownloadState

    data class Failed(
        val error: UpdateDownloadError,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long? = null,
    ) : UpdateDownloadState

    data class Ready(
        val fileName: String,
    ) : UpdateDownloadState
}

/** Whole percent downloaded, or null while the size is unknown. */
fun percentOf(
    downloadedBytes: Long,
    totalBytes: Long?,
): Int? = totalBytes?.takeIf { it > 0 }?.let { ((downloadedBytes * 100) / it).toInt().coerceIn(0, 100) }

val UpdateDownloadState.percent: Int?
    get() =
        when (this) {
            is UpdateDownloadState.Downloading -> percentOf(downloadedBytes, totalBytes)
            is UpdateDownloadState.Stalled -> percentOf(downloadedBytes, totalBytes)
            is UpdateDownloadState.Failed -> percentOf(downloadedBytes, totalBytes)
            is UpdateDownloadState.Ready -> 100
            UpdateDownloadState.Idle -> null
        }
