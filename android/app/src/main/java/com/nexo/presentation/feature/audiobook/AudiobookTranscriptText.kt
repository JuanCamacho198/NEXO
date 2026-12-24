package com.nexo.presentation.feature.audiobook

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import com.nexo.data.audiobook.AudiobookCue
import com.nexo.domain.model.AudiobookHighlightRange
import com.nexo.domain.model.Highlight
import com.nexo.ui.components.molecules.hexToColor

internal const val HIGHLIGHT_BACKGROUND_ALPHA = 0.55f
internal const val SELECTION_BACKGROUND_ALPHA = 0.34f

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
): AnnotatedString {
    val builder = AnnotatedString.Builder(cue.text)
    val textLength = cue.text.length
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
