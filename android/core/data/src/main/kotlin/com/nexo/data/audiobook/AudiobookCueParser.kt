package com.nexo.data.audiobook

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.roundToLong

data class AudiobookCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/**
 * Pure parser for read-along transcripts: WebVTT, JSON cue arrays, and a
 * proportional paragraph fallback for plain text files.
 */
object AudiobookCueParser {
    private const val DEFAULT_PARAGRAPH_MS = 5_000L
    private const val MILLIS_PER_SECOND = 1_000L
    private const val SECONDS_PER_MINUTE = 60L
    private val TAG_REGEX = Regex("<[^>]+>")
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
        val text =
            lines
                .drop(timingIndex + 1)
                .joinToString(" ")
                .replace(TAG_REGEX, "")
                .trim()
        if (text.isEmpty()) return null
        return AudiobookCue(startMs = startMs, endMs = endMs, text = text)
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
