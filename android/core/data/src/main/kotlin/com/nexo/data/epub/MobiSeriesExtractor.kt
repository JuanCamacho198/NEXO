package com.nexo.data.epub

import org.jsoup.parser.Parser
import java.util.Locale

/**
 * Extracts series name and normalized series index from MOBI/AZW3 EXTH 105
 * subject tags, HTML `<head><meta>` declarations (`calibre:series` / `series`),
 * or common title/subtitle patterns.
 */
internal object MobiSeriesExtractor {
    private const val MIN_SERIES_NAME_LEN = 2
    private const val MAX_SERIES_NAME_LEN = 80
    private val TRAILING_SEPARATORS = charArrayOf(',', '-', '–', '—', ':')

    private val EXPLICIT_SERIES_PREFIXES =
        listOf(
            "series:",
            "serie:",
        )

    private val SERIES_NUM_REGEX =
        Regex(
            """(?i)^(.+?)(?:,?\s*(?:#|book|vol\.?|volume|libro|tomo|parte|part|no\.?|n[úu]m\.?|n°)\s*|\s+)(\d+(?:\.\d+)?)$""",
        )

    private val HEAD_REGEX = Regex("""(?is)<head\b[^>]*>(.*?)</head>""")
    private val META_REGEX = Regex("""(?is)<meta\b[^>]*>""")
    private val META_NAME_REGEX = Regex("""(?i)\bname\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val META_CONTENT_REGEX = Regex("""(?i)\bcontent\s*=\s*(?:"([^"]*)"|'([^']*)')""")

    // e.g. "Dune Messiah (Dune Chronicles, Book 2)" or "Foundation (Foundation #1)"
    private val PAREN_SERIES_REGEX =
        Regex(
            """(?i)[\(\[]\s*([^\(\)\[\]]+?)(?:,\s*|\s+)(?:#|book|vol\.?|volume|libro|tomo|parte|part|no\.?|n[úu]m\.?|n°)\s*(\d+(?:\.\d+)?)\s*[\)\]]\s*$""",
        )

    // e.g. "[Foundation 01] Foundation" or "Foundation [Foundation 01]"
    private val BRACKET_PREFIX_REGEX =
        Regex("""(?i)\[\s*([^\[\]]+?)\s+(?:#\s*)?(\d+(?:\.\d+)?)\s*]""")

    // e.g. "Dune Messiah: Dune Chronicles, Book 2"
    private val SUBTITLE_SERIES_REGEX =
        Regex(
            """(?i):\s*([^:]+?)(?:,\s*|\s+)(?:#|book|vol\.?|volume|libro|tomo|parte|part)\s*(\d+(?:\.\d+)?)\s*$""",
        )

    // e.g. "The Eye of the World: Book 1 of The Wheel of Time" / "Libro 1 de ..."
    private val SUBTITLE_OF_REGEX =
        Regex(
            """(?i)(?::|\()\s*(?:book|vol\.?|volume|libro|tomo)\s+(\d+(?:\.\d+)?)\s+(?:of|de)\s+([^\)\(:]+?)\s*\)?\s*$""",
        )

    fun parseExplicitSeriesTag(raw: String): Pair<String, String?>? {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase(Locale.US)
        val matchedPrefix = EXPLICIT_SERIES_PREFIXES.firstOrNull { lower.startsWith(it) } ?: return null
        val rest = trimmed.substring(matchedPrefix.length).trim()
        if (rest.isEmpty()) return null
        return splitSeriesNameAndIndex(rest)
    }

    fun extractFromHtmlHead(rawHtml: String): Pair<String, String?>? {
        val head = HEAD_REGEX.find(rawHtml)?.groupValues?.get(1) ?: return null
        var series: String? = null
        var seriesIndex: String? = null

        for (match in META_REGEX.findAll(head)) {
            val tag = match.value
            val name =
                META_NAME_REGEX
                    .find(tag)
                    ?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                    ?.trim()
                    ?.lowercase(Locale.US)
            val content =
                META_CONTENT_REGEX
                    .find(tag)
                    ?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                    ?.let { Parser.unescapeEntities(it, true).trim() }
                    ?.takeIf { it.isNotEmpty() }

            if (content == null) continue
            when (name) {
                "calibre:series", "series" -> if (series == null) series = content
                "calibre:series_index", "series_index" ->
                    if (seriesIndex == null) {
                        seriesIndex = normalizeSeriesIndex(content)
                    }
            }
        }

        return series?.let { it to seriesIndex }
    }

    fun extractFromTitle(title: String): Pair<String, String?>? {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return null

        matchNameThenIndex(PAREN_SERIES_REGEX, trimmed)?.let { return it }

        SUBTITLE_OF_REGEX.find(trimmed)?.let { match ->
            val idx = normalizeSeriesIndex(match.groupValues[1])
            val name = cleanSeriesName(match.groupValues[2])
            if (isValidSeriesName(name)) {
                return name to idx
            }
        }

        matchNameThenIndex(SUBTITLE_SERIES_REGEX, trimmed)?.let { return it }
        matchNameThenIndex(BRACKET_PREFIX_REGEX, trimmed)?.let { return it }
        return null
    }

    private fun matchNameThenIndex(
        regex: Regex,
        title: String,
    ): Pair<String, String?>? {
        val match = regex.find(title) ?: return null
        val name = cleanSeriesName(match.groupValues[1])
        val idx = normalizeSeriesIndex(match.groupValues[2])
        return if (isValidSeriesName(name)) name to idx else null
    }

    private fun splitSeriesNameAndIndex(raw: String): Pair<String, String?>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val match = SERIES_NUM_REGEX.find(trimmed)
        if (match != null) {
            val name = cleanSeriesName(match.groupValues[1])
            val idx = normalizeSeriesIndex(match.groupValues[2])
            if (name.isNotEmpty()) {
                return name to idx
            }
        }
        return trimmed to null
    }

    private fun cleanSeriesName(raw: String): String = raw.trim().trimEnd(*TRAILING_SEPARATORS).trim()

    private fun isValidSeriesName(name: String): Boolean {
        if (name.length !in MIN_SERIES_NAME_LEN..MAX_SERIES_NAME_LEN) return false
        val lower = name.lowercase(Locale.US)
        val isVersionToken = lower.startsWith("v") && name.drop(1).all { it in '0'..'9' || it == '.' }
        val isRejected =
            lower.contains("edition") ||
                lower.contains("edición") ||
                lower.contains("edicion") ||
                isVersionToken ||
                name.all { it in '0'..'9' }
        return !isRejected && name.any { it.isLetter() }
    }
}
