package com.nexo.domain.model

/** Compact human duration for audiobooks: `3h 0m`, `42m`, or `15s`. */
fun formatAudiobookDuration(durationMs: Long): String {
    val totalSeconds = (durationMs.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return when {
        hours > 0L -> "${hours}h ${minutes}m"
        minutes > 0L -> "${minutes}m"
        else -> "${seconds}s"
    }
}

/** Clock timestamp for highlight chips: `04:12` or `1:04:12` when the track passes an hour. */
fun formatAudiobookTimestamp(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
    }
}

/** Total audiobook duration in milliseconds: sum of tracks, else feed metadata. */
fun CatalogBook.totalDurationMs(): Long {
    val trackTotal = tracks.sumOf { it.durationMs }
    return if (trackTotal > 0L) trackTotal else (durationSeconds ?: 0).toLong() * 1000L
}

/** Estimated download size in bytes: sum of declared track sizes (0 when unknown). */
fun CatalogBook.estimatedDownloadBytes(): Long = tracks.sumOf { it.byteSize }

/** True when this book is an audiobook. */
fun Book.isAudiobook(): Boolean = BookFormat.fromId(format) == BookFormat.AUDIOBOOK

/** True when this catalog item is an audiobook. */
fun CatalogBook.isAudiobook(): Boolean = mediaType == CatalogMediaType.AUDIOBOOK
