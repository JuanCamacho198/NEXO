package com.nexo.domain.model

/**
 * Canonical audio range stored in `highlights.cfi_range` for an audiobook highlight:
 * `audio:<trackIndex>:<startMs>-<endMs>` for a whole cue, or
 * `audio:<trackIndex>:<startMs>-<endMs>:<charStart>-<charEnd>` for a sub-range inside a cue.
 */
data class AudiobookHighlightRange(
    val trackIndex: Int,
    val startMs: Long,
    val endMs: Long,
    val charStart: Int? = null,
    val charEnd: Int? = null,
) {
    init {
        require(trackIndex >= 0) { "trackIndex must be non-negative" }
        require(startMs >= 0L) { "startMs must be non-negative" }
        require(endMs >= startMs) { "endMs must be >= startMs" }
        require((charStart == null) == (charEnd == null)) { "charStart and charEnd must be provided together" }
        if (charStart != null && charEnd != null) {
            require(charStart >= 0) { "charStart must be non-negative" }
            require(charEnd >= charStart) { "charEnd must be >= charStart" }
        }
    }

    fun encode(): String =
        if (charStart != null && charEnd != null) {
            "$AUDIO_PREFIX$trackIndex:$startMs-$endMs:$charStart-$charEnd"
        } else {
            "$AUDIO_PREFIX$trackIndex:$startMs-$endMs"
        }

    companion object {
        private const val AUDIO_PREFIX = "audio:"
        private val RANGE_RE = Regex("^audio:(\\d+):(\\d+)-(\\d+)(?::(\\d+)-(\\d+))?$")

        fun decode(stored: String): AudiobookHighlightRange? {
            val match = RANGE_RE.matchEntire(stored) ?: return null
            val trackIndex = match.groupValues[1].toIntOrNull() ?: return null
            val startMs = match.groupValues[2].toLongOrNull() ?: return null
            val endMs = match.groupValues[3].toLongOrNull() ?: return null
            if (endMs < startMs) return null
            val hasCharStart = match.groupValues[4].isNotEmpty()
            val hasCharEnd = match.groupValues[5].isNotEmpty()
            if (hasCharStart != hasCharEnd) return null
            val charStart = if (hasCharStart) match.groupValues[4].toIntOrNull() ?: return null else null
            val charEnd = if (hasCharEnd) match.groupValues[5].toIntOrNull() ?: return null else null
            if (charStart != null && charEnd != null && charEnd < charStart) return null
            return AudiobookHighlightRange(
                trackIndex = trackIndex,
                startMs = startMs,
                endMs = endMs,
                charStart = charStart,
                charEnd = charEnd,
            )
        }
    }
}
