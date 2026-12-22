package com.nexo.presentation.viewmodel.reader.tts

import kotlin.math.ceil

/**
 * Pure, deterministic text cleaner for PDF Read Aloud (`docs/READ-ALOUD-CONTRACT.md` §6 Phase 3).
 *
 * PDF text extraction yields hard line wraps, hyphenated words split across lines,
 * standalone page numbers, and repeated running headers/footers. This cleaner normalizes
 * raw PDF page text into natural prose before [SentenceSegmenter] segments it.
 */
object PdfTextCleaner {
    private const val MAX_RUNNING_HEADER_FOOTER_LENGTH = 90
    private const val RUNNING_FREQUENCY_THRESHOLD = 0.5

    /**
     * Standalone page-number line patterns (ES & EN):
     * - Pure digits: `42`
     * - Decorated digits: `- 42 -`, `— 42 —`, `– 42 –`, `| 42 |`, `[42]`, `(42)`
     * - Labeled page numbers: `Página 42`, `Pagina 42`, `Pág. 42`, `Page 42`, `p. 42`, `pp. 42`
     *   with optional total (`de 300`, `of 300`, `/ 300`)
     * - Fractional page numbers: `42 / 300`, `42/300`
     * - Decorated Roman numerals: `- iv -`, `— XII —`
     */
    private val STANDALONE_PAGE_NUMBER_REGEX =
        Regex(
            pattern =
                """^(?:""" +
                    """\d{1,5}|""" +
                    """[-–—|\[(]\s*\d{1,5}\s*[-–—|\])]|""" +
                    """\d{1,5}\s*/\s*\d{1,5}|""" +
                    """(?:p[aá]gina|p[aá]g\.?|page|pp?\.?)\s*\d{1,5}(?:\s*(?:de|of|/)\s*\d{1,5})?|""" +
                    """[-–—]\s*[ivxlcdm]{1,7}\s*[-–—]""" +
                    """)$""",
            option = RegexOption.IGNORE_CASE,
        )

    /** Soft-hyphen across line break: `pala\u00AD\nbra` -> `palabra`. */
    private val SOFT_HYPHEN_WRAP_REGEX = Regex("""\u00AD[ \t]*\n[ \t]*""")

    /**
     * Hyphenated word split across a line wrap (`pala-\nbra` -> `palabra`).
     * Only rejoins when the next line starts with a lowercase letter so intentional
     * compound words before capitalized headings or lists stay intact.
     */
    private val HYPHEN_LINE_WRAP_REGEX = Regex("""(\p{L})[-‐‑][ \t]*\n[ \t]*(\p{Ll})""")

    private val MULTI_SPACE_REGEX = Regex("""[ \t]+""")
    private val DIGITS_REGEX = Regex("""\d+""")

    /**
     * Detects repeated running headers and footers across a multi-page PDF slice.
     *
     * Returns normalized candidate keys (lowercased, digits replaced with `#`) that
     * appear as the first or last non-blank line on at least 50% of pages (minimum 2).
     */
    fun detectRunningHeadersAndFooters(pages: List<String>): Set<String> {
        val pageLines =
            pages
                .map { raw ->
                    normalizeNewlines(raw)
                        .split('\n')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                }.filter { it.size >= 2 }

        if (pageLines.size < 2) return emptySet()

        val minOccurrences = maxOf(2, ceil(pageLines.size * RUNNING_FREQUENCY_THRESHOLD).toInt())
        val headerCounts = mutableMapOf<String, Int>()
        val footerCounts = mutableMapOf<String, Int>()

        for (lines in pageLines) {
            val first = lines.first()
            if (first.length <= MAX_RUNNING_HEADER_FOOTER_LENGTH) {
                val key = normalizeRunningKey(first)
                if (key.isNotEmpty()) {
                    headerCounts[key] = (headerCounts[key] ?: 0) + 1
                }
            }
            val last = lines.last()
            if (last.length <= MAX_RUNNING_HEADER_FOOTER_LENGTH) {
                val key = normalizeRunningKey(last)
                if (key.isNotEmpty()) {
                    footerCounts[key] = (footerCounts[key] ?: 0) + 1
                }
            }
        }

        val detected = mutableSetOf<String>()
        headerCounts.forEach { (key, count) ->
            if (count >= minOccurrences) detected.add(key)
        }
        footerCounts.forEach { (key, count) ->
            if (count >= minOccurrences) detected.add(key)
        }
        return detected
    }

    /**
     * Cleans a list of raw PDF pages, automatically detecting and stripping repeated
     * running headers and footers across the pages.
     */
    fun cleanPages(pages: List<String>): List<String> {
        if (pages.isEmpty()) return emptyList()
        val running = detectRunningHeadersAndFooters(pages)
        return pages.map { clean(it, runningHeadersFooters = running) }
    }

    /**
     * Cleans a single PDF page's raw extracted text:
     * 1. Strips matching running headers/footers from the first/last non-blank lines.
     * 2. Removes standalone page numbers.
     * 3. Rejoins hyphenated line breaks (`pala-\nbra` -> `palabra`).
     * 4. Collapses mid-sentence line wraps while preserving paragraph breaks (`\n\n`).
     */
    fun clean(
        rawText: String,
        runningHeadersFooters: Set<String> = emptySet(),
    ): String {
        if (rawText.isBlank()) return ""

        val rawLines =
            normalizeNewlines(rawText)
                .replace('\u00A0', ' ')
                .split('\n')
                .map { it.trimEnd() }
                .toMutableList()

        if (runningHeadersFooters.isNotEmpty()) {
            stripRunningHeaderAndFooter(rawLines, runningHeadersFooters)
        }

        // Remove standalone page numbers while keeping blank lines that separate paragraphs.
        val filteredLines =
            rawLines.mapNotNull { line ->
                val trimmed = line.trim()
                when {
                    trimmed.isEmpty() -> ""
                    isStandalonePageNumber(trimmed) -> null
                    else -> trimmed
                }
            }

        // Group into paragraphs separated by one or more blank lines.
        val paragraphs = mutableListOf<String>()
        val currentParagraph = mutableListOf<String>()

        fun flushParagraph() {
            if (currentParagraph.isEmpty()) return
            val joined = currentParagraph.joinToString("\n")
            val dehyphenated =
                joined
                    .replace(SOFT_HYPHEN_WRAP_REGEX, "")
                    .replace(HYPHEN_LINE_WRAP_REGEX, "$1$2")
                    .replace("\u00AD", "")
            val collapsed =
                dehyphenated
                    .replace('\n', ' ')
                    .replace(MULTI_SPACE_REGEX, " ")
                    .trim()
            if (collapsed.isNotEmpty()) {
                paragraphs.add(collapsed)
            }
            currentParagraph.clear()
        }

        for (line in filteredLines) {
            if (line.isEmpty()) {
                flushParagraph()
            } else {
                currentParagraph.add(line)
            }
        }
        flushParagraph()

        return paragraphs.joinToString("\n\n")
    }

    internal fun isStandalonePageNumber(trimmedLine: String): Boolean = STANDALONE_PAGE_NUMBER_REGEX.matches(trimmedLine)

    private fun stripRunningHeaderAndFooter(
        lines: MutableList<String>,
        runningHeadersFooters: Set<String>,
    ) {
        val firstNonBlankIdx = lines.indexOfFirst { it.isNotBlank() }
        if (firstNonBlankIdx >= 0) {
            val firstKey = normalizeRunningKey(lines[firstNonBlankIdx])
            if (firstKey in runningHeadersFooters) {
                lines[firstNonBlankIdx] = ""
            }
        }
        val lastNonBlankIdx = lines.indexOfLast { it.isNotBlank() }
        if (lastNonBlankIdx >= 0 && lastNonBlankIdx != firstNonBlankIdx) {
            val lastKey = normalizeRunningKey(lines[lastNonBlankIdx])
            if (lastKey in runningHeadersFooters) {
                lines[lastNonBlankIdx] = ""
            }
        }
    }

    private fun normalizeNewlines(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')

    private fun normalizeRunningKey(line: String): String =
        line
            .trim()
            .replace(DIGITS_REGEX, "#")
            .replace(MULTI_SPACE_REGEX, " ")
            .lowercase()
}
