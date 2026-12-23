package com.nexo.domain.model

/**
 * One playable track of an audiobook, owned locally by the app. [localPath]
 * is null until the track has been downloaded; [remoteUrl] is null when the
 * track only exists on disk.
 */
data class AudiobookTrack(
    val id: String,
    val bookId: String,
    val trackIndex: Int,
    val title: String,
    val localPath: String? = null,
    val remoteUrl: String? = null,
    val durationMs: Long,
    val byteSize: Long,
)
