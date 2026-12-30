package com.nexo.asr.plugin

import java.util.Locale

/**
 * Formats token-level timestamps from `sherpa-onnx` Parakeet TDT or word-level
 * timestamps from TinyASR into readable WebVTT cues.
 */
object WebVttFormatter {
    const val PAUSE_THRESHOLD_SEC = 0.7f
    const val MIN_WORDS_FOR_PUNCTUATION_BREAK = 6
    const val MAX_WORDS_PER_CUE = 12
    private const val DEFAULT_TOKEN_DURATION_SEC = 0.1f
    private const val MIN_CUE_DURATION_SEC = 0.1f
    private const val MILLIS_PER_SECOND_F = 1_000f
    private const val SENTENCEPIECE_SPACE = '\u2581'

    data class TimedToken(
        val text: String,
        val startSec: Float,
        val endSec: Float,
    )

    private data class TimedWord(
        val text: String,
        val startSec: Float,
        val endSec: Float,
        val forceBreakBefore: Boolean = false,
    )

    private data class Cue(
        val startSec: Float,
        val endSec: Float,
        val text: String,
    )

    fun toTimedTokens(
        tokens: Array<String>,
        timestamps: FloatArray,
        durations: FloatArray = FloatArray(0),
        timeOffsetSec: Float = 0f,
    ): List<TimedToken> {
        val count = minOf(tokens.size, timestamps.size)
        if (count == 0) return emptyList()

        val result = ArrayList<TimedToken>(count)
        for (i in 0 until count) {
            val rawToken = tokens[i]
            if (rawToken.isEmpty()) continue

            val startSec = (timestamps[i] + timeOffsetSec).coerceAtLeast(0f)
            val duration =
                when {
                    i < durations.size && durations[i] > 0f -> durations[i]
                    i + 1 < count && timestamps[i + 1] > timestamps[i] -> timestamps[i + 1] - timestamps[i]
                    else -> DEFAULT_TOKEN_DURATION_SEC
                }
            val endSec = (startSec + duration).coerceAtLeast(startSec)
            result.add(TimedToken(text = rawToken, startSec = startSec, endSec = endSec))
        }
        return result
    }

    fun format(
        tokens: Array<String>,
        timestamps: FloatArray,
        durations: FloatArray = FloatArray(0),
    ): String = formatTimedTokens(toTimedTokens(tokens, timestamps, durations))

    fun formatTimedTokens(timedTokens: List<TimedToken>): String {
        val words = reconstructWords(timedTokens)
        return renderWords(words)
    }

    fun formatTinyAsrWords(words: List<TinyAsrWord>): String {
        if (words.isEmpty()) return "WEBVTT\n"
        val normalized = normalizeTinyAsrWords(words)
        return renderWords(normalized)
    }

    internal fun formatTimestamp(seconds: Float): String {
        val totalMillis = (seconds.coerceAtLeast(0f) * 1000.0 + 0.5).toLong()
        val hours = totalMillis / 3_600_000L
        val minutes = (totalMillis % 3_600_000L) / 60_000L
        val secs = (totalMillis % 60_000L) / 1_000L
        val millis = totalMillis % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, secs, millis)
    }

    private fun renderWords(words: List<TimedWord>): String {
        if (words.isEmpty()) return "WEBVTT\n"

        val cues = groupWordsIntoCues(words)
        if (cues.isEmpty()) return "WEBVTT\n"

        val sb = StringBuilder()
        sb.append("WEBVTT\n\n")
        cues.forEachIndexed { index, cue ->
            sb.append(formatTimestamp(cue.startSec))
            sb.append(" --> ")
            sb.append(formatTimestamp(cue.endSec))
            sb.append('\n')
            sb.append(cue.text)
            sb.append('\n')
            if (index < cues.lastIndex) {
                sb.append('\n')
            }
        }
        return sb.toString()
    }

    private fun normalizeTinyAsrWords(rawWords: List<TinyAsrWord>): List<TimedWord> {
        val result = ArrayList<TimedWord>(rawWords.size)
        var pendingParagraphBreak = false
        for (word in rawWords) {
            val raw = word.text
            val leadingBreak = raw.startsWith("\n") || raw.startsWith("\r\n")
            val trailingBreak = raw.endsWith("\n") || raw.endsWith("\r\n")
            val cleaned =
                raw
                    .replace('\r', ' ')
                    .replace('\n', ' ')
                    .trim()
            if (cleaned.isEmpty()) {
                if (leadingBreak || trailingBreak) {
                    pendingParagraphBreak = true
                }
                continue
            }

            val startSec = word.startMs.coerceAtLeast(0L) / MILLIS_PER_SECOND_F
            val endSec = maxOf(word.endMs, word.startMs).coerceAtLeast(0L) / MILLIS_PER_SECOND_F
            val breakBefore = pendingParagraphBreak || leadingBreak

            if (word.join && !breakBefore && result.isNotEmpty()) {
                val prev = result.removeAt(result.lastIndex)
                result.add(
                    prev.copy(
                        text = prev.text + cleaned,
                        endSec = maxOf(prev.endSec, endSec),
                    ),
                )
            } else {
                result.add(
                    TimedWord(
                        text = cleaned,
                        startSec = startSec,
                        endSec = endSec,
                        forceBreakBefore = breakBefore && result.isNotEmpty(),
                    ),
                )
            }
            pendingParagraphBreak = trailingBreak
        }
        return result
    }

    private fun reconstructWords(timedTokens: List<TimedToken>): List<TimedWord> {
        if (timedTokens.isEmpty()) return emptyList()

        val words = mutableListOf<TimedWord>()
        var currentText: StringBuilder? = null
        var currentStart = 0f
        var currentEnd = 0f

        fun flushWord() {
            val text = currentText?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                words.add(
                    TimedWord(
                        text = text,
                        startSec = currentStart,
                        endSec = currentEnd.coerceAtLeast(currentStart),
                    ),
                )
            }
            currentText = null
        }

        for (token in timedTokens) {
            val raw = token.text
            val startsNewWord =
                raw.startsWith(SENTENCEPIECE_SPACE) ||
                    raw.startsWith(' ') ||
                    currentText == null
            val cleaned = raw.replace(SENTENCEPIECE_SPACE, ' ').trim()
            if (cleaned.isEmpty()) continue

            val isPurePunctuation = cleaned.all { it in ".,!?;:…\"')]}»”’" }

            if (startsNewWord && !isPurePunctuation) {
                flushWord()
                currentText = StringBuilder(cleaned)
                currentStart = token.startSec
                currentEnd = token.endSec
            } else {
                if (currentText == null) {
                    currentText = StringBuilder(cleaned)
                    currentStart = token.startSec
                    currentEnd = token.endSec
                } else {
                    currentText!!.append(cleaned)
                    currentEnd = maxOf(currentEnd, token.endSec)
                }
            }
        }
        flushWord()
        return words
    }

    private fun groupWordsIntoCues(words: List<TimedWord>): List<Cue> {
        val cues = mutableListOf<Cue>()
        val bucket = mutableListOf<TimedWord>()

        fun flushBucket() {
            if (bucket.isEmpty()) return
            val start = bucket.first().startSec
            val end = maxOf(bucket.last().endSec, start + MIN_CUE_DURATION_SEC)
            val text = bucket.joinToString(" ") { it.text }
            cues.add(Cue(startSec = start, endSec = end, text = text))
            bucket.clear()
        }

        for (word in words) {
            if (bucket.isNotEmpty()) {
                val prev = bucket.last()
                val pauseSec = word.startSec - prev.endSec
                val reachedMax = bucket.size >= MAX_WORDS_PER_CUE
                val punctuationBreak =
                    bucket.size >= MIN_WORDS_FOR_PUNCTUATION_BREAK &&
                        endsWithSentencePunctuation(prev.text)

                if (word.forceBreakBefore || pauseSec > PAUSE_THRESHOLD_SEC || reachedMax || punctuationBreak) {
                    flushBucket()
                }
            }
            bucket.add(word)
        }
        flushBucket()
        return cues
    }

    private fun endsWithSentencePunctuation(word: String): Boolean {
        val trimmed = word.trimEnd('"', '\'', ')', ']', '}', '»', '”', '’')
        return trimmed.endsWith('.') ||
            trimmed.endsWith('?') ||
            trimmed.endsWith('!') ||
            trimmed.endsWith('…') ||
            trimmed.endsWith(';') ||
            trimmed.endsWith(':')
    }
}
