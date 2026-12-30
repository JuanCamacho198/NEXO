package com.nexo.presentation.feature.audiobook

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import com.nexo.data.audiobook.AudiobookCue
import com.nexo.data.audiobook.AudiobookCueParser
import com.nexo.data.audiobook.AudiobookTranscriptionEngine
import com.nexo.data.audiobook.AudiobookWordTiming
import com.nexo.data.audiobook.ParakeetTranscriptionEngine
import com.nexo.data.audiobook.TinyAsrTranscriptionEngine
import com.nexo.data.audiobook.WhisperTranscriptionEngine
import com.nexo.domain.model.AudiobookHighlightRange
import com.nexo.domain.model.Highlight
import com.nexo.ui.components.molecules.hexToColor

internal const val HIGHLIGHT_BACKGROUND_ALPHA = 0.55f
internal const val SELECTION_BACKGROUND_ALPHA = 0.34f
internal const val SEARCH_MATCH_BACKGROUND_ALPHA = 0.42f
internal const val KARAOKE_UPCOMING_ALPHA = 0.55f
internal const val KARAOKE_ACTIVE_BACKGROUND_ALPHA = 0.24f

/** Pure search match inside one transcript cue. */
internal data class TranscriptSearchMatch(
    val cueIndex: Int,
    val cue: AudiobookCue,
    val ranges: List<IntRange>,
)

internal fun findTranscriptMatches(
    cues: List<AudiobookCue>,
    query: String,
): List<TranscriptSearchMatch> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return buildList {
        cues.forEachIndexed { index, cue ->
            val ranges = findMatchRanges(cue.text, needle)
            if (ranges.isNotEmpty()) {
                add(TranscriptSearchMatch(cueIndex = index, cue = cue, ranges = ranges))
            }
        }
    }
}

internal fun countTranscriptOccurrences(matches: List<TranscriptSearchMatch>): Int = matches.sumOf { it.ranges.size }

internal fun findMatchRanges(
    text: String,
    query: String,
): List<IntRange> {
    val needle = query.trim()
    if (needle.isEmpty() || text.isEmpty()) return emptyList()
    val ranges = mutableListOf<IntRange>()
    var startIndex = 0
    while (startIndex <= text.length - needle.length) {
        val found = text.indexOf(needle, startIndex = startIndex, ignoreCase = true)
        if (found < 0) break
        ranges += found until (found + needle.length)
        startIndex = found + needle.length
    }
    return ranges
}

internal fun defaultTranscriptionEngines(
    parakeetEngine: AudiobookTranscriptionEngine = ParakeetTranscriptionEngine(),
    tinyAsrEngine: AudiobookTranscriptionEngine = TinyAsrTranscriptionEngine(),
): List<AudiobookTranscriptionEngine> = listOf(WhisperTranscriptionEngine(), parakeetEngine, tinyAsrEngine)

internal fun transcriptionEngineForModel(
    engineId: String,
    parakeetEngine: AudiobookTranscriptionEngine = ParakeetTranscriptionEngine(),
    tinyAsrEngine: AudiobookTranscriptionEngine = TinyAsrTranscriptionEngine(),
): AudiobookTranscriptionEngine =
    when (engineId) {
        "parakeet" -> parakeetEngine
        "tinyasr" -> tinyAsrEngine
        else -> WhisperTranscriptionEngine()
    }

internal fun isLocalTranscriptionAvailable(
    engines: List<AudiobookTranscriptionEngine> = defaultTranscriptionEngines(),
): Boolean = engines.any { it.isAvailable() }

/** Character range currently selected inside one transcript cue. */
internal data class CueSelection(
    val cueIndex: Int,
    val startChar: Int,
    val endChar: Int,
)

/** A selection after trimming surrounding whitespace, with the text it covers. */
internal data class CueSelectedText(
    val selection: CueSelection,
    val text: String,
)

internal fun normalizeCueSelection(
    cueIndex: Int,
    rawStart: Int,
    rawEnd: Int,
    cueText: String,
): CueSelectedText? {
    val length = cueText.length
    val start = rawStart.coerceIn(0, length)
    val end = rawEnd.coerceIn(start, length)
    if (end <= start) return null
    val raw = cueText.substring(start, end)
    val leading = raw.indexOfFirst { !it.isWhitespace() }
    if (leading < 0) return null
    val trailing = raw.indexOfLast { !it.isWhitespace() }
    val trimmedStart = start + leading
    val trimmedEnd = start + trailing + 1
    return CueSelectedText(
        selection = CueSelection(cueIndex, trimmedStart, trimmedEnd),
        text = cueText.substring(trimmedStart, trimmedEnd),
    )
}

internal fun AudiobookHighlightRange.overlaps(cue: AudiobookCue): Boolean =
    startMs < cue.endMs &&
        endMs > cue.startMs ||
        (startMs == cue.startMs && endMs == cue.endMs)

internal fun buildCueAnnotatedText(
    cue: AudiobookCue,
    trackIndex: Int,
    highlights: List<Highlight>,
    selection: CueSelection?,
    selectionColor: Color,
    textColor: Color = Color.Unspecified,
    isActiveCue: Boolean = false,
    activeWordIndex: Int = -1,
    words: List<AudiobookWordTiming> = emptyList(),
    positionMs: Long = 0L,
    accentColor: Color = selectionColor,
    searchQuery: String = "",
    searchHighlightColor: Color = Color.Unspecified,
): AnnotatedString {
    val builder = AnnotatedString.Builder(cue.text)
    val textLength = cue.text.length
    val resolvedTextColor = if (textColor.isSpecified) textColor else selectionColor
    if (isActiveCue) {
        val karaokeWords = words.ifEmpty { AudiobookCueParser.resolveCueWords(cue) }
        if (karaokeWords.isNotEmpty()) {
            val spokenStyle = SpanStyle(color = resolvedTextColor.copy(alpha = 1f))
            val upcomingStyle = SpanStyle(color = resolvedTextColor.copy(alpha = KARAOKE_UPCOMING_ALPHA))
            val activeStyle =
                SpanStyle(
                    color = accentColor,
                    background = accentColor.copy(alpha = KARAOKE_ACTIVE_BACKGROUND_ALPHA),
                )
            builder.addStyle(
                SpanStyle(color = resolvedTextColor.copy(alpha = KARAOKE_UPCOMING_ALPHA)),
                0,
                textLength,
            )
            val hasActiveWord = activeWordIndex in karaokeWords.indices
            val completed = !hasActiveWord && positionMs >= karaokeWords.last().endMs
            karaokeWords.forEachIndexed { index, word ->
                val start = word.charStart.coerceIn(0, textLength)
                val end = word.charEnd.coerceIn(start, textLength)
                if (end <= start) return@forEachIndexed
                val style =
                    when {
                        hasActiveWord && index < activeWordIndex -> spokenStyle
                        hasActiveWord && index == activeWordIndex -> activeStyle
                        completed -> spokenStyle
                        else -> upcomingStyle
                    }
                builder.addStyle(style, start, end)
            }
        }
    }
    // Saved user highlights paint over the karaoke background so they stay
    // visible while keeping the per-word foreground color.
    highlights.forEach { highlight ->
        val range = AudiobookHighlightRange.decode(highlight.cfiRange) ?: return@forEach
        if (range.trackIndex != trackIndex || !range.overlaps(cue)) return@forEach
        val start = (range.charStart ?: 0).coerceIn(0, textLength)
        val end = (range.charEnd ?: textLength).coerceIn(start, textLength)
        if (end > start) {
            builder.addStyle(
                SpanStyle(background = hexToColor(highlight.color).copy(alpha = HIGHLIGHT_BACKGROUND_ALPHA)),
                start,
                end,
            )
        }
    }
    if (searchQuery.isNotBlank()) {
        val resolvedSearchColor = if (searchHighlightColor.isSpecified) searchHighlightColor else accentColor
        findMatchRanges(cue.text, searchQuery).forEach { range ->
            val start = range.first.coerceIn(0, textLength)
            val end = (range.last + 1).coerceIn(start, textLength)
            if (end > start) {
                builder.addStyle(
                    SpanStyle(
                        background = resolvedSearchColor.copy(alpha = SEARCH_MATCH_BACKGROUND_ALPHA),
                        fontWeight = FontWeight.SemiBold,
                    ),
                    start,
                    end,
                )
            }
        }
    }
    if (selection != null) {
        val start = selection.startChar.coerceIn(0, textLength)
        val end = selection.endChar.coerceIn(start, textLength)
        if (end > start) {
            builder.addStyle(
                SpanStyle(background = selectionColor.copy(alpha = SELECTION_BACKGROUND_ALPHA)),
                start,
                end,
            )
        }
    }
    return builder.toAnnotatedString()
}

/** Canonical audio range for a selection inside [cue] on [trackIndex]. */
internal fun audioRangeForSelection(
    trackIndex: Int,
    cue: AudiobookCue,
    selection: CueSelection,
): AudiobookHighlightRange =
    AudiobookHighlightRange(
        trackIndex = trackIndex,
        startMs = cue.startMs,
        endMs = cue.endMs,
        charStart = selection.startChar,
        charEnd = selection.endChar,
    )
