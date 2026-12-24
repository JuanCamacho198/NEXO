package com.nexo.presentation.feature.audiobook

import java.math.BigDecimal
import java.util.Locale

private const val SECONDS_PER_HOUR = 3600L

/** `M:SS` or `H:MM:SS` for player scrubber labels. */
fun formatAudiobookClock(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / SECONDS_PER_HOUR
    val minutes = (totalSeconds % SECONDS_PER_HOUR) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

/** Multiplier label with at least one decimal: `1.0`, `0.75`, `1.5`, `2.0`. */
fun formatAudiobookSpeed(speed: Float): String {
    val plain =
        BigDecimal
            .valueOf(speed.toDouble())
            .stripTrailingZeros()
            .toPlainString()
    return if (plain.contains('.')) plain else "$plain.0"
}
