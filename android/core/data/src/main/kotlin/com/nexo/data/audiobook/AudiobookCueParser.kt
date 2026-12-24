package com.nexo.data.audiobook

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale
import kotlin.math.roundToLong

data class AudiobookWordTiming(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val charStart: Int,
    val charEnd: Int,
)

data class AudiobookCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<AudiobookWordTiming> = emptyList(),
)

/**
 * Pure parser for read-along transcripts: WebVTT, JSON cue arrays, and a
 * proportional paragraph fallback for plain text files.
 */
object AudiobookCueParser {
    private const val DEFAULT_PARAGRAPH_MS = 5_000L
    private const val MILLIS_PER_SECOND = 1_000L
    private const val SECONDS_PER_MINUTE = 60L
    private const val COMMA_PAUSE_WEIGHT = 2
    private const val SENTENCE_PAUSE_WEIGHT = 4
    private const val CLOSING_PUNCTUATION = "\"'\u201D\u2019)]\u00BB"
    private val TAG_REGEX = Regex("<[^>]+>")
    private val WORD_REGEX = Regex("\\S+")
    private val INLINE_TIMESTAMP_INNER_REGEX = Regex("^\\d{1,3}:\\d{2}(?::\\d{2})?(?:[.,]\\d{1,3})?$")
    private val BLANK_LINE_REGEX = Regex("\\n\\s*\\n")
    private val ARROW = "-->"

    fun parseVtt(content: String): List<AudiobookCue> {
        val normalized = content.replace("\r\n", "\n").replace('\r', '\n')
        return normalized
            .split(BLANK_LINE_REGEX)
            .mapNotNull(::parseVttBlock)
    }

    private fun parseVttBlock(block: String): AudiobookCue? {
        val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        if (lines.first().startsWith("WEBVTT") || lines.first().startsWith("NOTE") || lines.first().startsWith("STYLE")) {
            if (lines.first().startsWith("WEBVTT") && lines.size == 1) return null
        }
        val timingIndex = lines.indexOfFirst { it.contains(ARROW) }
        if (timingIndex < 0) return null
        val timing = lines[timingIndex]
        val left = timing.substringBefore(ARROW).trim()
        val right =
            timing
                .substringAfter(ARROW)
                .trim()
                .substringBefore(' ')
                .trim()
        val startMs = parseTimestamp(left) ?: return null
        val endMs = (parseTimestamp(right) ?: startMs).coerceAtLeast(startMs)
        val rawText = lines.drop(timingIndex + 1).joinToString(" ")
        val parsed = parseVttText(rawText, startMs, endMs) ?: return null
        return AudiobookCue(
            startMs = startMs,
            endMs = endMs,
            text = parsed.text,
            words = parsed.words,
        )
    }

    private data class VttSegmentBuilder(
        val startMs: Long,
        val rawStart: Int,
        var rawEnd: Int,
    )

    private data class ParsedVttText(
        val text: String,
        val words: List<AudiobookWordTiming>,
    )

    private data class WordSpan(
        val text: String,
        val charStart: Int,
        val charEnd: Int,
    )

    private fun parseVttText(
        rawText: String,
        cueStartMs: Long,
        cueEndMs: Long,
    ): ParsedVttText? {
        val plain = StringBuilder()
        val segments = mutableListOf<VttSegmentBuilder>()
        var currentStartMs = cueStartMs
        var current: VttSegmentBuilder? = null
        var hasInlineTimestamp = false
        var cursor = 0
        for (match in TAG_REGEX.findAll(rawText)) {
            if (match.range.first > cursor) {
                val chunk = rawText.substring(cursor, match.range.first)
                val segment =
                    current ?: VttSegmentBuilder(startMs = currentStartMs, rawStart = plain.length, rawEnd = plain.length).also {
                        current = it
                        segments += it
                    }
                plain.append(chunk)
                segment.rawEnd = plain.length
            }
            val inner = rawText.substring(match.range.first + 1, match.range.last).trim()
            if (INLINE_TIMESTAMP_INNER_REGEX.matches(inner)) {
                val timestamp = parseTimestamp(inner)
                if (timestamp != null) {
                    hasInlineTimestamp = true
                    currentStartMs = timestamp
                    current = null
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < rawText.length) {
            val tail = rawText.substring(cursor)
            val segment =
                current ?: VttSegmentBuilder(startMs = currentStartMs, rawStart = plain.length, rawEnd = plain.length).also {
                    current = it
                    segments += it
                }
            plain.append(tail)
            segment.rawEnd = plain.length
        }
        val plainFull = plain.toString()
        val cleanText = plainFull.trim()
        if (cleanText.isEmpty()) return null
        if (!hasInlineTimestamp) return ParsedVttText(cleanText, emptyList())

        val leading = plainFull.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val trailingExclusive = leading + cleanText.length
        val groups = mutableListOf<Pair<Long, List<WordSpan>>>()
        for (segment in segments) {
            val start = maxOf(segment.rawStart, leading)
            val end = minOf(segment.rawEnd, trailingExclusive)
            if (end <= start) continue
            val slice = plainFull.substring(start, end)
            val spans =
                WORD_REGEX
                    .findAll(slice)
                    .map { word ->
                        val charStart = start + word.range.first - leading
                        val charEnd = start + word.range.last + 1 - leading
                        WordSpan(word.value, charStart, charEnd)
                    }.toList()
            if (spans.isNotEmpty()) {
                groups += segment.startMs.coerceIn(cueStartMs, cueEndMs) to spans
            }
        }
        if (groups.isEmpty()) return ParsedVttText(cleanText, emptyList())

        var previousStart = cueStartMs
        val monotonic =
            groups.map { (startMs, spans) ->
                val clamped = startMs.coerceAtLeast(previousStart)
                previousStart = clamped
                clamped to spans
            }
        val words = mutableListOf<AudiobookWordTiming>()
        monotonic.forEachIndexed { index, (groupStart, spans) ->
            val nextStart = monotonic.getOrNull(index + 1)?.first
            val groupEnd = (nextStart ?: cueEndMs).coerceAtMost(cueEndMs).coerceAtLeast(groupStart)
            words += distributeWords(spans, groupStart, groupEnd)
        }
        return ParsedVttText(cleanText, words)
    }

    private fun wordSpans(text: String): List<WordSpan> =
        WORD_REGEX
            .findAll(text)
            .map { word ->
                WordSpan(word.value, word.range.first, word.range.last + 1)
            }.toList()

    private fun punctuationPauseWeight(text: String): Int {
        val core = text.trimEnd { it in CLOSING_PUNCTUATION }
        return when (core.lastOrNull()) {
            ',', ';', ':' -> COMMA_PAUSE_WEIGHT
            '.', '!', '?' -> SENTENCE_PAUSE_WEIGHT
            else -> 0
        }
    }

    private fun wordWeight(text: String): Int = text.length.coerceAtLeast(1) + punctuationPauseWeight(text)

    private fun distributeWords(
        spans: List<WordSpan>,
        startMs: Long,
        endMs: Long,
    ): List<AudiobookWordTiming> {
        if (spans.isEmpty()) return emptyList()
        val weights = spans.map { wordWeight(it.text) }
        val totalWeight = weights.sum().coerceAtLeast(1)
        val safeStart = startMs
        val safeEnd = endMs.coerceAtLeast(safeStart)
        val duration = safeEnd - safeStart
        val result = ArrayList<AudiobookWordTiming>(spans.size)
        var cursor = safeStart
        var cumulative = 0
        spans.forEachIndexed { index, span ->
            cumulative += weights[index]
            val boundary =
                if (index == spans.lastIndex) {
                    safeEnd
                } else {
                    safeStart + ((duration.toDouble() * cumulative.toDouble()) / totalWeight.toDouble()).roundToLong()
                }
            val wordEnd = boundary.coerceIn(cursor, safeEnd)
            result +=
                AudiobookWordTiming(
                    text = span.text,
                    startMs = cursor,
                    endMs = wordEnd,
                    charStart = span.charStart,
                    charEnd = span.charEnd,
                )
            cursor = wordEnd
        }
        return result
    }

    /**
     * Word timings for [cue]: the parsed inline WebVTT word tags when present,
     * otherwise a deterministic proportional fallback weighted by word length
     * plus punctuation pauses across `[cue.startMs, cue.endMs]`.
     */
    fun resolveCueWords(cue: AudiobookCue): List<AudiobookWordTiming> {
        if (cue.words.isNotEmpty()) return cue.words
        val spans = wordSpans(cue.text)
        if (spans.isEmpty()) return emptyList()
        return distributeWords(spans, cue.startMs, cue.endMs.coerceAtLeast(cue.startMs))
    }

    /** Index of the word whose `[startMs, endMs)` window contains [positionMs], or -1. */
    fun findActiveWordIndex(
        words: List<AudiobookWordTiming>,
        positionMs: Long,
    ): Int {
        if (words.isEmpty()) return -1
        return words.indexOfFirst { positionMs >= it.startMs && positionMs < it.endMs }
    }

    fun parseTimestamp(raw: String): Long? {
        val cleaned = raw.trim().replace(',', '.')
        if (cleaned.isEmpty()) return null
        val parts = cleaned.split(':')
        if (parts.size !in 2..3) return null
        val seconds = parts.last().toDoubleOrNull() ?: return null
        val minutes = parts[parts.size - 2].toLongOrNull() ?: return null
        val hours = if (parts.size == 3) parts[0].toLongOrNull() ?: return null else 0L
        val totalSeconds = hours * 3600.0 + minutes * SECONDS_PER_MINUTE + seconds
        return (totalSeconds * MILLIS_PER_SECOND).roundToLong().coerceAtLeast(0L)
    }

    fun parseJson(content: String): List<AudiobookCue> {
        val root =
            runCatching { Json.parseToJsonElement(content.trim()) }.getOrNull() ?: return emptyList()
        val array =
            when (root) {
                is JsonArray -> root
                is JsonObject -> root["cues"] as? JsonArray ?: return emptyList()
                else -> return emptyList()
            }
        return array.mapNotNull(::parseJsonCue)
    }

    private fun parseJsonCue(element: JsonElement): AudiobookCue? {
        val obj = element as? JsonObject ?: return null
        val startMs = obj.longField("startMs", "start", "begin", "startTime") ?: return null
        val endMs = (obj.longField("endMs", "end", "endTime") ?: startMs).coerceAtLeast(startMs)
        val text = obj.stringField("text", "content", "sentence")?.trim().orEmpty()
        if (text.isEmpty()) return null
        return AudiobookCue(startMs = startMs, endMs = endMs, text = text)
    }

    fun fromPlainText(
        content: String,
        chapterDurationMs: Long,
    ): List<AudiobookCue> {
        val normalized = content.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (normalized.isEmpty()) return emptyList()
        var paragraphs =
            normalized
                .split(BLANK_LINE_REGEX)
                .map { it.replace('\n', ' ').trim() }
                .filter { it.isNotEmpty() }
        if (paragraphs.size == 1) {
            val lines = normalized.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size > 1) paragraphs = lines
        }
        if (paragraphs.isEmpty()) return emptyList()
        if (chapterDurationMs <= 0L) {
            return paragraphs.mapIndexed { index, paragraph ->
                AudiobookCue(
                    startMs = index * DEFAULT_PARAGRAPH_MS,
                    endMs = (index + 1) * DEFAULT_PARAGRAPH_MS,
                    text = paragraph,
                )
            }
        }
        val totalDuration = chapterDurationMs
        val totalChars = paragraphs.sumOf { it.length }.coerceAtLeast(1)
        var cursor = 0L
        return paragraphs.mapIndexed { index, paragraph ->
            val remainingDuration = (totalDuration - cursor).coerceAtLeast(0L)
            val isLast = index == paragraphs.lastIndex
            val segment =
                if (isLast) {
                    remainingDuration
                } else {
                    (totalDuration.toDouble() * paragraph.length.toDouble() / totalChars.toDouble())
                        .roundToLong()
                        .coerceAtLeast(1L)
                        .coerceAtMost(remainingDuration)
                }
            val start = cursor
            val end = (start + segment).coerceAtMost(totalDuration)
            cursor = end
            AudiobookCue(startMs = start, endMs = end, text = paragraph)
        }
    }

    fun parseAuto(
        content: String,
        fileName: String? = null,
        chapterDurationMs: Long = 0L,
    ): List<AudiobookCue> {
        val trimmed = content.trimStart()
        val extension = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return when {
            extension == "vtt" || trimmed.startsWith("WEBVTT") -> parseVtt(content)
            extension == "json" -> parseJson(content)
            trimmed.startsWith("[") || trimmed.startsWith("{") -> parseJson(content)
            else -> fromPlainText(content, chapterDurationMs)
        }
    }

    fun activeCue(
        cues: List<AudiobookCue>,
        positionMs: Long,
    ): AudiobookCue? =
        cues.firstOrNull { positionMs >= it.startMs && positionMs < it.endMs }
            ?: cues.lastOrNull { positionMs >= it.startMs }

    /** Serializes cues to canonical WebVTT for sidecar files and Supabase sync. */
    fun toVtt(cues: List<AudiobookCue>): String =
        buildString {
            append("WEBVTT\n\n")
            for (cue in cues) {
                append(formatVttTimestamp(cue.startMs))
                append(" --> ")
                append(formatVttTimestamp(cue.endMs))
                append('\n')
                append(formatVttText(cue))
                append("\n\n")
            }
        }

    private fun formatVttText(cue: AudiobookCue): String {
        val words = cue.words
        if (words.isEmpty()) {
            return cue.text
                .replace("\r\n", " ")
                .replace('\n', ' ')
                .trim()
        }
        val text = cue.text
        val builder = StringBuilder()
        var cursor = 0
        words.forEachIndexed { index, word ->
            val start = word.charStart.coerceIn(0, text.length)
            val end = word.charEnd.coerceIn(start, text.length)
            if (start > cursor) builder.append(text.substring(cursor, start))
            if (index > 0 || word.startMs > cue.startMs) {
                builder.append('<').append(formatVttTimestamp(word.startMs)).append('>')
            }
            builder.append(text.substring(start, end))
            cursor = end
        }
        if (cursor < text.length) builder.append(text.substring(cursor))
        return builder
            .toString()
            .replace("\r\n", " ")
            .replace('\n', ' ')
            .trim()
    }

    fun formatVttTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    }

    private fun JsonObject.stringField(vararg names: String): String? =
        names.firstNotNullOfOrNull { name ->
            (this[name] as? JsonPrimitive)?.contentOrNull
        }

    private fun JsonObject.longField(vararg names: String): Long? {
        for (name in names) {
            val primitive = this[name] as? JsonPrimitive ?: continue
            val raw = primitive.contentOrNull ?: continue
            raw.toLongOrNull()?.let { return it }
            raw.toDoubleOrNull()?.let { return (it * MILLIS_PER_SECOND).roundToLong() }
        }
        return null
    }
}

/** Top-level alias of [AudiobookCueParser.resolveCueWords] for pure callers. */
fun resolveCueWords(cue: AudiobookCue): List<AudiobookWordTiming> = AudiobookCueParser.resolveCueWords(cue)

/** Top-level alias of [AudiobookCueParser.findActiveWordIndex]. */
fun findActiveWordIndex(
    words: List<AudiobookWordTiming>,
    positionMs: Long,
): Int = AudiobookCueParser.findActiveWordIndex(words, positionMs)
