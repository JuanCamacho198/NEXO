package com.nexo.domain.model

import androidx.compose.runtime.Immutable
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Output format for exporting highlights and notes.
 */
enum class HighlightExportFormat(
    val extension: String,
    val mimeType: String,
) {
    MARKDOWN("md", "text/markdown"),
    PLAIN_TEXT("txt", "text/plain"),
}

/**
 * User-configurable options for highlight export.
 */
@Immutable
data class HighlightExportOptions(
    val format: HighlightExportFormat = HighlightExportFormat.MARKDOWN,
    val includeNotes: Boolean = true,
    val includeColors: Boolean = true,
    val includeTags: Boolean = true,
)

/**
 * Single highlight normalized for export, decoupled from Room/Readium internals.
 */
@Immutable
data class ExportableHighlightItem(
    val text: String,
    val note: String?,
    val colorLabel: String?,
    val tag: String?,
    val locationLabel: String?,
    val sortOrder: Int? = null,
    val updatedAtEpochMillis: Long = 0L,
)

/**
 * A book and its exportable highlights.
 */
@Immutable
data class ExportableBookHighlights(
    val bookTitle: String,
    val author: String?,
    val highlights: List<ExportableHighlightItem>,
    val sourceUrl: String? = null,
)

/**
 * Localized labels injected by the UI layer so the formatter stays pure JVM
 * and produces output matching the user's active language.
 */
@Immutable
data class HighlightExportLabels(
    val exportTitle: String = "Subrayados",
    val noteLabel: String = "Nota",
    val sourceLabel: String = "Fuente",
    val highlightCountLabel: (Int) -> String = { count ->
        if (count == 1) "1 subrayado" else "$count subrayados"
    },
    val bookCountLabel: (Int) -> String = { count ->
        if (count == 1) "1 libro" else "$count libros"
    },
)

/**
 * Pure Kotlin formatter for exporting highlights and notes to Markdown or Plain Text.
 * Follows the shared cross-platform NEXO export format contract.
 */
object HighlightExporter {
    private const val FALLBACK_FILE_NAME = "subrayados"
    private const val MAX_FILE_NAME_LENGTH = 80
    private val INVALID_FILE_CHARS = Regex("""[\\/:*?"<>|\p{Cntrl}]""")
    private val WHITESPACE_RUN = Regex("""\s+""")

    fun format(
        books: List<ExportableBookHighlights>,
        options: HighlightExportOptions = HighlightExportOptions(),
        labels: HighlightExportLabels = HighlightExportLabels(),
        exportDate: String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE),
    ): String {
        val nonEmptyBooks =
            books
                .map { book ->
                    val cleaned =
                        book.highlights
                            .filter { it.text.isNotBlank() }
                            .let(::sortHighlights)
                    book.copy(highlights = cleaned)
                }.filter { it.highlights.isNotEmpty() }

        if (nonEmptyBooks.isEmpty()) return ""

        return when (options.format) {
            HighlightExportFormat.MARKDOWN -> formatMarkdown(nonEmptyBooks, options, labels, exportDate)
            HighlightExportFormat.PLAIN_TEXT -> formatPlainText(nonEmptyBooks, options, labels, exportDate)
        }
    }

    /**
     * Strips filesystem-invalid characters, collapses whitespace, enforces max length,
     * and falls back to [fallback] when nothing usable remains.
     */
    fun sanitizeFileName(
        raw: String,
        fallback: String = FALLBACK_FILE_NAME,
        maxLength: Int = MAX_FILE_NAME_LENGTH,
    ): String {
        val cleaned =
            raw
                .replace(INVALID_FILE_CHARS, " ")
                .replace(WHITESPACE_RUN, " ")
                .trim()
                .trim('.')
                .take(maxLength)
                .trim()
                .trim('.')
        return cleaned.ifEmpty { fallback }
    }

    fun suggestedFileName(
        books: List<ExportableBookHighlights>,
        format: HighlightExportFormat,
        defaultBaseName: String = FALLBACK_FILE_NAME,
    ): String {
        val nonEmpty = books.filter { book -> book.highlights.any { it.text.isNotBlank() } }
        val base =
            if (nonEmpty.size == 1) {
                sanitizeFileName(nonEmpty.first().bookTitle, fallback = defaultBaseName)
            } else {
                sanitizeFileName(defaultBaseName, fallback = FALLBACK_FILE_NAME)
            }
        return "$base.${format.extension}"
    }

    private fun sortHighlights(items: List<ExportableHighlightItem>): List<ExportableHighlightItem> {
        val hasExplicitOrder = items.any { it.sortOrder != null }
        return if (hasExplicitOrder) {
            items.sortedWith(compareBy(nullsLast<Int>()) { it.sortOrder })
        } else {
            items
        }
    }

    private fun formatMarkdown(
        books: List<ExportableBookHighlights>,
        options: HighlightExportOptions,
        labels: HighlightExportLabels,
        exportDate: String,
    ): String {
        val sb = StringBuilder()
        if (books.size == 1) {
            val book = books.first()
            sb.append("# ").append(book.bookTitle.trim()).append("\n\n")
            val headerParts =
                buildList {
                    book.author
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { add("*$it*") }
                    add(labels.highlightCountLabel(book.highlights.size))
                    exportDate.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            sb.append(headerParts.joinToString(" · "))
            formatMarkdownSourceLink(book.sourceUrl)?.let { sourceLink ->
                sb
                    .append("\n\n")
                    .append(labels.sourceLabel)
                    .append(": ")
                    .append(sourceLink)
            }
            sb.append("\n\n---\n\n")
            sb.append(
                book.highlights.joinToString("\n\n---\n\n") { item ->
                    formatMarkdownItem(item, options, labels)
                },
            )
        } else {
            val totalCount = books.sumOf { it.highlights.size }
            sb.append("# ").append(labels.exportTitle.trim()).append("\n\n")
            val summaryParts =
                buildList {
                    add(labels.highlightCountLabel(totalCount))
                    add(labels.bookCountLabel(books.size))
                    exportDate.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            sb.append(summaryParts.joinToString(" · ")).append("\n\n---\n\n")
            sb.append(
                books.joinToString("\n\n---\n\n") { book ->
                    buildString {
                        append("## ").append(book.bookTitle.trim())
                        book.author?.trim()?.takeIf { it.isNotEmpty() }?.let { author ->
                            append("\n\n*").append(author).append("*")
                        }
                        formatMarkdownSourceLink(book.sourceUrl)?.let { sourceLink ->
                            append("\n\n").append(labels.sourceLabel).append(": ").append(sourceLink)
                        }
                        append("\n\n")
                        append(
                            book.highlights.joinToString("\n\n---\n\n") { item ->
                                formatMarkdownItem(item, options, labels)
                            },
                        )
                    }
                },
            )
        }
        sb.append('\n')
        return sb.toString()
    }

    private fun formatMarkdownItem(
        item: ExportableHighlightItem,
        options: HighlightExportOptions,
        labels: HighlightExportLabels,
    ): String =
        buildString {
            val quoteLines = normalizeTextLines(item.text)
            append(quoteLines.joinToString("\n") { line -> if (line.isEmpty()) ">" else "> $line" })

            val note = item.note?.trim()?.takeIf { it.isNotEmpty() }
            if (options.includeNotes && note != null) {
                append("\n\n**").append(labels.noteLabel).append(":** ").append(note)
            }

            val metaParts = buildMetaParts(item, options)
            if (metaParts.isNotEmpty()) {
                append("\n\n*").append(metaParts.joinToString(" · ")).append("*")
            }
        }

    private fun formatPlainText(
        books: List<ExportableBookHighlights>,
        options: HighlightExportOptions,
        labels: HighlightExportLabels,
        exportDate: String,
    ): String {
        val sb = StringBuilder()
        if (books.size == 1) {
            val book = books.first()
            val title = book.bookTitle.trim()
            sb.append(title).append('\n')
            sb.append("=".repeat(title.length.coerceIn(3, 60))).append('\n')
            val headerParts =
                buildList {
                    book.author
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { add(it) }
                    add(labels.highlightCountLabel(book.highlights.size))
                    exportDate.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            sb.append(headerParts.joinToString(" · "))
            safeHttpsUrlOrNull(book.sourceUrl)?.let { safeUrl ->
                sb
                    .append('\n')
                    .append(labels.sourceLabel)
                    .append(": ")
                    .append(safeUrl)
            }
            sb.append("\n\n")
            sb.append(
                book.highlights.joinToString("\n\n---\n\n") { item ->
                    formatPlainTextItem(item, options, labels)
                },
            )
        } else {
            val totalCount = books.sumOf { it.highlights.size }
            val title = labels.exportTitle.trim()
            sb.append(title).append('\n')
            sb.append("=".repeat(title.length.coerceIn(3, 60))).append('\n')
            val summaryParts =
                buildList {
                    add(labels.highlightCountLabel(totalCount))
                    add(labels.bookCountLabel(books.size))
                    exportDate.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            sb.append(summaryParts.joinToString(" · ")).append("\n\n")
            sb.append(
                books.joinToString("\n\n\n") { book ->
                    buildString {
                        val bookHeading =
                            buildString {
                                append(book.bookTitle.trim())
                                book.author?.trim()?.takeIf { it.isNotEmpty() }?.let { author ->
                                    append(" — ").append(author)
                                }
                            }
                        append(bookHeading).append('\n')
                        append("=".repeat(bookHeading.length.coerceIn(3, 60)))
                        safeHttpsUrlOrNull(book.sourceUrl)?.let { safeUrl ->
                            append('\n').append(labels.sourceLabel).append(": ").append(safeUrl)
                        }
                        append("\n\n")
                        append(
                            book.highlights.joinToString("\n\n---\n\n") { item ->
                                formatPlainTextItem(item, options, labels)
                            },
                        )
                    }
                },
            )
        }
        sb.append('\n')
        return sb.toString()
    }

    private fun formatPlainTextItem(
        item: ExportableHighlightItem,
        options: HighlightExportOptions,
        labels: HighlightExportLabels,
    ): String =
        buildString {
            val cleanText = normalizeTextLines(item.text).joinToString("\n")
            append('"').append(cleanText).append('"')

            val note = item.note?.trim()?.takeIf { it.isNotEmpty() }
            if (options.includeNotes && note != null) {
                append('\n').append(labels.noteLabel).append(": ").append(note)
            }

            val metaParts = buildMetaParts(item, options)
            if (metaParts.isNotEmpty()) {
                append("\n[").append(metaParts.joinToString(" | ")).append(']')
            }
        }

    private fun buildMetaParts(
        item: ExportableHighlightItem,
        options: HighlightExportOptions,
    ): List<String> =
        buildList {
            item.locationLabel
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { add(it) }
            if (options.includeColors) {
                item.colorLabel
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { add(it) }
            }
            if (options.includeTags) {
                item.tag?.trim()?.takeIf { it.isNotEmpty() }?.let { rawTag ->
                    add(if (rawTag.startsWith("#")) rawTag else "#$rawTag")
                }
            }
        }

    private fun formatMarkdownSourceLink(sourceUrl: String?): String? {
        val safeUrl = safeHttpsUrlOrNull(sourceUrl) ?: return null
        val domain = extractSourceDomain(safeUrl) ?: safeUrl
        return "[$domain]($safeUrl)"
    }

    private fun normalizeTextLines(raw: String): List<String> =
        raw
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .trim()
            .split("\n")
            .map { it.trimEnd() }
}
