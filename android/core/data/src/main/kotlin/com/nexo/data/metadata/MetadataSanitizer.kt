package com.nexo.data.metadata

import org.jsoup.Jsoup
import java.util.Locale

/**
 * Shared metadata normalization and anti-junk rules used across EPUB, PDF,
 * TXT, Markdown, and HTML extraction pipelines.
 */
object MetadataSanitizer {
    private const val MAX_SURNAME_WORDS = 3

    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val EMAIL_REGEX = Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$""")
    private val WINDOWS_PATH_REGEX = Regex("""^[A-Za-z]:\\|^\\\\""")
    private val UNIX_PATH_REGEX = Regex("""^/(?:Users|home|var|tmp|mnt|storage|sdcard|data)/""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("""</?[a-zA-Z][^>]*>""")
    private val HTML_ENTITY_REGEX = Regex("""&(?:#\d+|#x[0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]+);""")
    private val BLOCK_BREAK_TAG_REGEX = Regex("""(?i)<br\s*/?>|</(?:p|div|li|h[1-6]|blockquote)>""")

    private val JUNK_AUTHORS =
        setOf(
            "unknown",
            "unknown author",
            "desconocido",
            "autor desconocido",
            "anonymous",
            "anon",
            "anónimo",
            "calibre",
            "admin",
            "administrator",
            "administrador",
            "user",
            "usuario",
            "author",
            "autor",
            "none",
            "n/a",
            "na",
            "null",
            "untitled",
            "default",
            "microsoft",
            "adobe",
            "owner",
            "pc",
            "hp",
            "dell",
            "lenovo",
        )

    private val NAME_SUFFIXES =
        setOf(
            "jr",
            "jr.",
            "sr",
            "sr.",
            "ii",
            "iii",
            "iv",
            "v",
            "phd",
            "ph.d.",
            "md",
            "m.d.",
            "esq",
            "esq.",
            "ed",
            "ed.",
        )

    private val JUNK_TITLES =
        setOf(
            "untitled",
            "untitled document",
            "document",
            "document1",
            "doc1",
            "book",
            "ebook",
            "unknown",
            "powerpoint presentation",
            "presentation",
            "presentation1",
            "slide 1",
            "microsoft word",
            "new document",
            "sin título",
            "sin titulo",
            "documento",
            "documento1",
        )

    private val JUNK_TITLE_PREFIXES =
        listOf(
            "microsoft word -",
            "microsoft powerpoint -",
            "microsoft excel -",
            "powerpoint presentation",
            "untitled -",
            "untitled document",
        )

    private val RAW_DOCUMENT_EXTENSIONS =
        listOf(
            ".docx",
            ".doc",
            ".indd",
            ".tex",
            ".pptx",
            ".ppt",
            ".xlsx",
            ".xls",
            ".rtf",
            ".odt",
            ".pages",
            ".qxd",
            ".fm",
            ".pdf",
            ".epub",
            ".txt",
            ".md",
            ".markdown",
            ".html",
            ".htm",
        )

    /**
     * Normalizes an author string: collapses whitespace, rejects junk values
     * (placeholders, emails, filesystem paths), and converts `"Last, First"`
     * into `"First Last"` while preserving name suffixes like `Jr.`, `Sr.`, `III`.
     */
    fun normalizeAuthor(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val collapsed = raw.trim().replace(WHITESPACE_REGEX, " ")
        if (collapsed.isEmpty()) return null

        if (collapsed.contains(';')) {
            val normalizedParts =
                collapsed
                    .split(';')
                    .mapNotNull(::normalizeSingleAuthor)
                    .distinct()
            return normalizedParts.takeIf { it.isNotEmpty() }?.joinToString(", ")
        }

        return normalizeSingleAuthor(collapsed)
    }

    /**
     * Returns true when [raw] is blank or matches common placeholder/export-junk
     * titles (e.g. `"Microsoft Word - ..."`, `"Untitled"`, `"Document1"`, raw
     * `.docx`/`.indd`/`.tex` filenames, or filesystem paths).
     */
    fun isJunkTitle(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return true
        val trimmed = raw.trim().replace(WHITESPACE_REGEX, " ")
        if (trimmed.isEmpty()) return true

        if (WINDOWS_PATH_REGEX.containsMatchIn(trimmed) || UNIX_PATH_REGEX.containsMatchIn(trimmed)) {
            return true
        }

        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in JUNK_TITLES) return true
        if (JUNK_TITLE_PREFIXES.any { lower.startsWith(it) }) return true
        if (RAW_DOCUMENT_EXTENSIONS.any { lower.endsWith(it) }) return true

        return false
    }

    /**
     * Strips HTML markup and decodes HTML/XML entities in a book description,
     * returning `null` when the resulting text is blank.
     */
    fun cleanDescription(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        val containsMarkupOrEntity =
            HTML_TAG_REGEX.containsMatchIn(trimmed) || HTML_ENTITY_REGEX.containsMatchIn(trimmed)
        val cleaned =
            if (containsMarkupOrEntity) {
                val spaced = BLOCK_BREAK_TAG_REGEX.replace(trimmed, " ")
                Jsoup.parse(spaced).text()
            } else {
                trimmed
            }
        return cleaned
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun normalizeSingleAuthor(raw: String): String? {
        val trimmed = raw.trim().replace(WHITESPACE_REGEX, " ")
        if (trimmed.isEmpty()) return null
        if (isJunkAuthor(trimmed)) return null

        val commaCount = trimmed.count { it == ',' }
        if (commaCount == 1) {
            val left = trimmed.substringBefore(',').trim()
            val right = trimmed.substringAfter(',').trim()
            if (left.isNotEmpty() && right.isNotEmpty()) {
                val rightLower = right.lowercase(Locale.ROOT)
                val isSuffix = rightLower in NAME_SUFFIXES
                val leftWordCount = left.split(' ').count { it.isNotBlank() }
                if (!isSuffix && leftWordCount <= MAX_SURNAME_WORDS) {
                    return "$right $left".replace(WHITESPACE_REGEX, " ").trim()
                }
            }
        }
        return trimmed
    }

    private fun isJunkAuthor(trimmed: String): Boolean {
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in JUNK_AUTHORS) return true
        if (EMAIL_REGEX.matches(trimmed)) return true
        if (WINDOWS_PATH_REGEX.containsMatchIn(trimmed) || UNIX_PATH_REGEX.containsMatchIn(trimmed)) return true
        if (!trimmed.any { it.isLetter() }) return true
        return false
    }
}
