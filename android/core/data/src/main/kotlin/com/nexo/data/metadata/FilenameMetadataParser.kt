package com.nexo.data.metadata

import java.util.Locale

data class ParsedFilenameMetadata(
    val title: String,
    val author: String? = null,
    val year: String? = null,
    val series: String? = null,
)

/**
 * Calibre-style smart filename parser used as a clean metadata fallback across
 * EPUB, PDF, TXT, Markdown, and HTML imports.
 */
object FilenameMetadataParser {
    private const val MAX_AUTHOR_WORDS = 4

    private val BOOK_EXTENSION_REGEX =
        Regex("""\.(?:epub|pdf|txt|md|markdown|html|htm|mobi|azw3|fb2|djvu|cbz|cbr)$""", RegexOption.IGNORE_CASE)

    private val NOISE_TAG_REGEX =
        Regex(
            """(?i)[\[(]\s*(?:""" +
                """epublibre|epl|z-?lib(?:\.org)?|zlib|libgen(?:\.[a-z]{2,4})?|""" +
                """pdfdrive(?:\.com)?|oceanofpdf(?:\.com)?|annas-archive|b-ok\.[a-z]{2,4}|1lib\.[a-z]{2,4}|""" +
                """(?:spanish|english|french|german|italian|portuguese|kindle|revised|special|illustrated)\s+edition|""" +
                """illustrated|unabridged|abridged|ebook|epub|pdf|retail|fixed|v\d+(?:\.\d+)?|""" +
                """[a-z0-9-]+\.(?:org|com|net|li|rs|cc|io|is|me|to)""" +
                """)\s*[\])]""",
        )

    private val TRAILING_VERSION_REGEX = Regex("""(?i)(?:[\s_]+v\d+(?:\.\d+)?|[\s_]+r\d+(?:\.\d+)?)+$""")
    private val SERIES_PREFIX_REGEX = Regex("""^\[([^\]]+?)]\s*(.+)$""")
    private val YEAR_REGEX = Regex("""\s*\((1[5-9]\d{2}|20\d{2})\)\s*""")
    private val SEPARATOR_REGEX = Regex("""\s+[-—–]\s+""")
    private val BY_PREFIX_REGEX = Regex("""(?i)^by\s+(.+)$""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    private val TITLE_START_ARTICLES =
        setOf(
            "the",
            "a",
            "an",
            "el",
            "la",
            "los",
            "las",
            "un",
            "una",
            "unos",
            "unas",
            "le",
            "les",
            "der",
            "die",
            "das",
        )

    fun parse(rawFilename: String): ParsedFilenameMetadata {
        val baseName =
            rawFilename
                .trim()
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .let { BOOK_EXTENSION_REGEX.replace(it, "") }

        val withoutNoise =
            NOISE_TAG_REGEX
                .replace(baseName, " ")
                .trim()
                .let { TRAILING_VERSION_REGEX.replace(it, "") }
                .replace('_', ' ')
                .replace(WHITESPACE_REGEX, " ")
                .trim()

        if (withoutNoise.isEmpty()) {
            return ParsedFilenameMetadata(title = "")
        }

        var working = withoutNoise
        var series: String? = null
        SERIES_PREFIX_REGEX.matchEntire(working)?.let { match ->
            val candidateSeries = match.groupValues[1].trim()
            val remainder = match.groupValues[2].trim()
            if (candidateSeries.isNotEmpty() && remainder.isNotEmpty()) {
                series = candidateSeries
                working = remainder
            }
        }

        var year: String? = null
        val yearMatch = YEAR_REGEX.findAll(working).lastOrNull()
        if (yearMatch != null) {
            year = yearMatch.groupValues[1]
            working =
                (working.substring(0, yearMatch.range.first) + " " + working.substring(yearMatch.range.last + 1))
                    .replace(WHITESPACE_REGEX, " ")
                    .trim()
        }

        val (title, author) = splitTitleAndAuthor(working)
        return ParsedFilenameMetadata(
            title = title.ifBlank { working },
            author = author,
            year = year,
            series = series,
        )
    }

    private fun splitTitleAndAuthor(text: String): Pair<String, String?> {
        val parts = SEPARATOR_REGEX.split(text).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size != 2) {
            return text to null
        }

        val first = parts[0]
        val second = parts[1]

        // Explicit "Title - by Author"
        BY_PREFIX_REGEX.matchEntire(second)?.let { match ->
            val author = MetadataSanitizer.normalizeAuthor(match.groupValues[1])
            if (author != null) return first to author
        }

        // Explicit "Last, First" on either side strongly identifies the author.
        if (looksLikeInvertedAuthor(first)) {
            val author = MetadataSanitizer.normalizeAuthor(first)
            if (author != null) return second to author
        }
        if (looksLikeInvertedAuthor(second)) {
            val author = MetadataSanitizer.normalizeAuthor(second)
            if (author != null) return first to author
        }

        // "The Great Gatsby - F. Scott Fitzgerald" -> Title - Author
        if (startsWithTitleArticle(first) && looksLikePersonName(second)) {
            val author = MetadataSanitizer.normalizeAuthor(second)
            if (author != null) return first to author
        }

        // Standard Calibre convention: "Author - Title"
        if (looksLikePersonName(first)) {
            val author = MetadataSanitizer.normalizeAuthor(first)
            if (author != null) return second to author
        }

        // Fallback: if only the second part looks like a person name, treat as "Title - Author"
        if (looksLikePersonName(second)) {
            val author = MetadataSanitizer.normalizeAuthor(second)
            if (author != null) return first to author
        }

        return text to null
    }

    private fun looksLikeInvertedAuthor(segment: String): Boolean {
        if (segment.count { it == ',' } != 1) return false
        val left = segment.substringBefore(',').trim()
        val right = segment.substringAfter(',').trim()
        return left.isNotEmpty() && right.isNotEmpty() && !segment.any { it.isDigit() }
    }

    private fun startsWithTitleArticle(segment: String): Boolean {
        val firstWord = segment.substringBefore(' ').lowercase(Locale.ROOT)
        return firstWord in TITLE_START_ARTICLES
    }

    private fun looksLikePersonName(segment: String): Boolean {
        if (segment.any { it.isDigit() }) return false
        if (segment.contains(':') || segment.contains('?') || segment.contains('!')) return false
        val words = segment.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > MAX_AUTHOR_WORDS) return false
        if (startsWithTitleArticle(segment)) return false
        return MetadataSanitizer.normalizeAuthor(segment) != null
    }
}
