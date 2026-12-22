package com.nexo.presentation.viewmodel.reader.tts

/**
 * Pure, deterministic Spanish/English sentence segmenter following
 * `docs/READ-ALOUD-CONTRACT.md` §4.1.
 */
object SentenceSegmenter {
    const val DEFAULT_MAX_LENGTH = 320

    private val ABBREVIATIONS =
        setOf(
            "sr",
            "sra",
            "srta",
            "dr",
            "dra",
            "prof",
            "profa",
            "etc",
            "vs",
            "pág",
            "págs",
            "pag",
            "pags",
            "núm",
            "num",
            "cap",
            "vol",
            "fig",
            "art",
            "ud",
            "uds",
            "vd",
            "vds",
            "mr",
            "mrs",
            "ms",
            "st",
            "jr",
            "no",
            "inc",
            "ltd",
            "dept",
            "approx",
            "e.g",
            "i.e",
        )

    private val CLOSING_QUOTES_AND_BRACKETS = setOf('"', '\'', '”', '’', '»', ')', ']', '}')
    private val CLAUSE_BREAK_CHARS = charArrayOf(';', ':', ',')

    fun segment(
        text: String,
        chapterHref: String? = null,
        maxLength: Int = DEFAULT_MAX_LENGTH,
    ): List<SpokenSentence> {
        if (text.isBlank()) return emptyList()

        val rawRanges = mutableListOf<IntRange>()
        val length = text.length
        var start = 0
        var i = 0

        while (i < length) {
            val ch = text[i]
            when {
                ch == '\n' -> {
                    // Paragraph break splits sentences cleanly.
                    if (i > start) {
                        rawRanges.add(start until i)
                    }
                    while (i < length && text[i] == '\n') i++
                    start = i
                }
                isTerminalPunctuation(ch) -> {
                    // Handle ellipsis "..." as a single terminal cluster.
                    var end = i
                    if (ch == '.') {
                        while (end + 1 < length && text[end + 1] == '.') {
                            end++
                        }
                    }

                    val isEllipsis = (ch == '…') || (ch == '.' && end > i)
                    val shouldSplit =
                        if (ch == '.' && !isEllipsis) {
                            !isDecimalPoint(text, i) &&
                                !isAbbreviation(text, i) &&
                                !isSingleInitial(text, i)
                        } else {
                            true
                        }

                    if (shouldSplit) {
                        // Consume any trailing closing quotes, brackets, or stacked !/?
                        var boundary = end + 1
                        while (boundary < length &&
                            (text[boundary] in CLOSING_QUOTES_AND_BRACKETS || text[boundary] == '!' || text[boundary] == '?')
                        ) {
                            boundary++
                        }
                        // Only split if at end of text or followed by whitespace / newline / opening dialogue dash
                        if (boundary >= length || text[boundary].isWhitespace() || text[boundary] == '—' || text[boundary] == '¿' || text[boundary] == '¡') {
                            rawRanges.add(start until boundary)
                            start = boundary
                            i = boundary
                            continue
                        }
                    }
                    i = end + 1
                }
                else -> i++
            }
        }

        if (start < length) {
            rawRanges.add(start until length)
        }

        val sentences = mutableListOf<SpokenSentence>()
        val totalLen = length.coerceAtLeast(1).toDouble()

        for (range in rawRanges) {
            val trimmedRange = trimRange(text, range.first, range.last + 1) ?: continue
            val slice = text.substring(trimmedRange.first, trimmedRange.last + 1)
            if (!hasSpeakableContent(slice)) continue

            val chunks = splitIfTooLong(text, trimmedRange.first, trimmedRange.last + 1, maxLength)
            for (chunk in chunks) {
                val chunkText = text.substring(chunk.first, chunk.last + 1).replace(MULTI_SPACE, " ").trim()
                if (!hasSpeakableContent(chunkText)) continue
                val progression = (chunk.first.toDouble() / totalLen).coerceIn(0.0, 1.0)
                sentences.add(
                    SpokenSentence(
                        index = sentences.size,
                        text = chunkText,
                        charStart = chunk.first,
                        charEnd = chunk.last + 1,
                        chapterHref = chapterHref,
                        progression = progression,
                    ),
                )
            }
        }

        return sentences
    }

    private fun isTerminalPunctuation(ch: Char): Boolean = ch == '.' || ch == '!' || ch == '?' || ch == '…'

    private fun isDecimalPoint(
        text: String,
        dotIndex: Int,
    ): Boolean =
        dotIndex > 0 &&
            dotIndex + 1 < text.length &&
            text[dotIndex - 1].isDigit() &&
            text[dotIndex + 1].isDigit()

    private fun isAbbreviation(
        text: String,
        dotIndex: Int,
    ): Boolean {
        var wordStart = dotIndex - 1
        while (wordStart >= 0 && (text[wordStart].isLetter() || text[wordStart] == '.')) {
            wordStart--
        }
        val token = text.substring(wordStart + 1, dotIndex).lowercase()
        if (token.isEmpty()) return false
        return token in ABBREVIATIONS
    }

    private fun isSingleInitial(
        text: String,
        dotIndex: Int,
    ): Boolean {
        if (dotIndex <= 0) return false
        val prev = text[dotIndex - 1]
        if (!prev.isUpperCase()) return false
        val beforePrev = if (dotIndex >= 2) text[dotIndex - 2] else ' '
        if (beforePrev.isLetterOrDigit()) return false

        // Look ahead past optional whitespace: if followed by another uppercase letter (e.g. "J. K." or "J. Smith"),
        // treat as an initial rather than end of sentence.
        var next = dotIndex + 1
        while (next < text.length && text[next] == ' ') next++
        return next < text.length && text[next].isUpperCase()
    }

    private fun splitIfTooLong(
        text: String,
        start: Int,
        endExclusive: Int,
        maxLength: Int,
    ): List<IntRange> {
        if (endExclusive - start <= maxLength) {
            return listOf(start until endExclusive)
        }
        val result = mutableListOf<IntRange>()
        var cursor = start
        while (cursor < endExclusive) {
            val trimmed = trimRange(text, cursor, endExclusive) ?: break
            val curStart = trimmed.first
            val curEndExcl = trimmed.last + 1
            if (curEndExcl - curStart <= maxLength) {
                result.add(curStart until curEndExcl)
                break
            }

            val windowEnd = (curStart + maxLength).coerceAtMost(curEndExcl)
            val splitAt = findClauseSplit(text, curStart, windowEnd)
            result.add(curStart until splitAt)
            cursor = splitAt
        }
        return result
    }

    private fun findClauseSplit(
        text: String,
        start: Int,
        windowEnd: Int,
    ): Int {
        val minSplit = start + ((windowEnd - start) / 3)
        // Prefer ; then : then , from the right of the window.
        for (delim in CLAUSE_BREAK_CHARS) {
            for (pos in (windowEnd - 1) downTo minSplit) {
                if (text[pos] == delim) {
                    return pos + 1
                }
            }
        }
        // Fallback: last whitespace before windowEnd.
        for (pos in (windowEnd - 1) downTo minSplit) {
            if (text[pos].isWhitespace()) {
                return pos + 1
            }
        }
        return windowEnd
    }

    private fun trimRange(
        text: String,
        start: Int,
        endExclusive: Int,
    ): IntRange? {
        var s = start
        var e = endExclusive - 1
        while (s <= e && text[s].isWhitespace()) s++
        while (e >= s && text[e].isWhitespace()) e--
        return if (s <= e) s..e else null
    }

    private fun hasSpeakableContent(text: String): Boolean = text.any { it.isLetterOrDigit() }

    private val MULTI_SPACE = Regex("""\s+""")
}
