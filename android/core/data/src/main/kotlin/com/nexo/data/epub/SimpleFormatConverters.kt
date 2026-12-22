package com.nexo.data.epub

import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Entities
import org.jsoup.safety.Safelist

internal object TxtConverter {
    private const val MAX_HEADING_LENGTH = 100
    private const val MIN_SETEXT_UNDERLINE_LENGTH = 3
    private const val MIN_TIER4_AVG_BODY_CHARS = 100
    private const val LARGE_TEXT_THRESHOLD_CHARS = 50_000
    private const val TARGET_CHUNK_CHARS = 45_000

    private val EXPLICIT_HEADING_REGEX =
        Regex(
            """^(Capítulo|Capitulo|Cap\.?|Chapter|Ch\.?|Parte|Part|Libro|Book|Tomo|Volumen|Vol\.?|Acto|Act|Sección|Seccion|Section)\s+(\d+|[IVXLCDM]+|Uno|Dos|Tres|Cuatro|Cinco|Seis|Siete|Ocho|Nueve|Diez|One|Two|Three|Four|Five|Six|Seven|Eight|Nine|Ten)(?:\s*[:.\-—–]\s*.*)?$""",
            RegexOption.IGNORE_CASE,
        )
    private val CJK_HEADING_REGEX = Regex("""^第[0-9零一二三四五六七八九十百千]+[章回节卷部篇册].*$""")
    private val SPECIAL_SECTION_REGEX =
        Regex(
            """^(Prólogo|Prologo|Prologue|Prefacio|Preface|Introducción|Introduccion|Introduction|Epílogo|Epilogo|Epilogue|Postfacio|Afterword|Apéndice|Apendice|Appendix|Nota del autor|Author'?s Note)(?:\s*[:.\-—–]\s*.*)?$""",
            RegexOption.IGNORE_CASE,
        )
    private val SETEXT_UNDERLINE_REGEX = Regex("""^(=+|-+)$""")
    private val BARE_NUMERAL_REGEX = Regex("""^(?:[IVXLCDM]{1,7}|\d{1,4})\.?$""")
    private val PARAGRAPH_SPLIT_REGEX = Regex("""\n\s*\n+""")

    private data class DetectedHeading(
        val headingLineIndex: Int,
        val bodyStartLineIndex: Int,
        val title: String,
    )

    fun convert(
        text: String,
        fallbackTitle: String,
    ): PackagedDocument {
        val lines = text.split('\n')
        val headings = detectHeadings(lines)
        if (headings.size >= 2) {
            return buildMultiChapterDocument(lines, headings, fallbackTitle)
        }
        if (text.length > LARGE_TEXT_THRESHOLD_CHARS) {
            return buildChunkedDocument(text, fallbackTitle)
        }
        val fileName = chapterFileName(0)
        return PackagedDocument(
            title = fallbackTitle,
            chapters = listOf(PackagedChapter(fileName, fallbackTitle, paragraphsToXhtml(text))),
            tocEntries = listOf(TocEntry(fallbackTitle, fileName)),
        )
    }

    private fun detectHeadings(lines: List<String>): List<DetectedHeading> {
        val tier1And2 = detectTier1And2Headings(lines)
        if (tier1And2.size >= 2) return tier1And2

        val tier3 = detectSetextHeadings(lines)
        if (tier3.size >= 2) return tier3

        val tier4 = detectBareNumeralHeadings(lines)
        if (tier4.size >= 2) return tier4

        return emptyList()
    }

    private fun detectTier1And2Headings(lines: List<String>): List<DetectedHeading> =
        lines.indices.mapNotNull { index ->
            val trimmed = lines[index].trim()
            val matchesPattern =
                EXPLICIT_HEADING_REGEX.matches(trimmed) ||
                    CJK_HEADING_REGEX.matches(trimmed) ||
                    SPECIAL_SECTION_REGEX.matches(trimmed)
            if (isIsolatedCandidate(lines, index, trimmed) && matchesPattern) {
                DetectedHeading(index, index + 1, trimmed)
            } else {
                null
            }
        }

    private fun detectSetextHeadings(lines: List<String>): List<DetectedHeading> =
        lines.indices.mapNotNull { index ->
            if (index + 1 >= lines.size) return@mapNotNull null
            val trimmed = lines[index].trim()
            val underline = lines[index + 1].trim()
            val isValidUnderline =
                underline.length >= MIN_SETEXT_UNDERLINE_LENGTH &&
                    SETEXT_UNDERLINE_REGEX.matches(underline)
            val precededByBlank = index == 0 || lines[index - 1].isBlank()
            val followedByBlank = index + 2 >= lines.size || lines[index + 2].isBlank()
            if (isCandidateLineText(trimmed) &&
                !SETEXT_UNDERLINE_REGEX.matches(trimmed) &&
                isValidUnderline &&
                precededByBlank &&
                followedByBlank
            ) {
                DetectedHeading(index, index + 2, trimmed)
            } else {
                null
            }
        }

    private fun detectBareNumeralHeadings(lines: List<String>): List<DetectedHeading> {
        val candidates =
            lines.indices.mapNotNull { index ->
                val trimmed = lines[index].trim()
                if (isIsolatedCandidate(lines, index, trimmed) && BARE_NUMERAL_REGEX.matches(trimmed)) {
                    DetectedHeading(index, index + 1, trimmed)
                } else {
                    null
                }
            }
        if (candidates.size < 2) return emptyList()

        val bodyLengths =
            candidates.indices.map { pos ->
                val bodyStart = candidates[pos].bodyStartLineIndex
                val bodyEnd = if (pos + 1 < candidates.size) candidates[pos + 1].headingLineIndex else lines.size
                if (bodyStart >= bodyEnd) {
                    0
                } else {
                    lines
                        .subList(bodyStart, bodyEnd)
                        .joinToString("\n")
                        .trim()
                        .length
                }
            }
        val avgBodyChars = bodyLengths.average()
        return if (avgBodyChars >= MIN_TIER4_AVG_BODY_CHARS) candidates else emptyList()
    }

    private fun isIsolatedCandidate(
        lines: List<String>,
        index: Int,
        trimmed: String,
    ): Boolean {
        if (!isCandidateLineText(trimmed)) return false
        val precededByBlank = index == 0 || lines[index - 1].isBlank()
        val followedByBlank = index + 1 >= lines.size || lines[index + 1].isBlank()
        return precededByBlank && followedByBlank
    }

    private fun isCandidateLineText(trimmed: String): Boolean =
        trimmed.isNotEmpty() &&
            trimmed.length <= MAX_HEADING_LENGTH &&
            !trimmed.endsWith(",") &&
            !trimmed.endsWith(";")

    private fun buildMultiChapterDocument(
        lines: List<String>,
        headings: List<DetectedHeading>,
        fallbackTitle: String,
    ): PackagedDocument {
        val chapters = mutableListOf<PackagedChapter>()
        val toc = mutableListOf<TocEntry>()

        val preface = lines.subList(0, headings.first().headingLineIndex).joinToString("\n").trim()
        if (preface.isNotEmpty()) {
            val fileName = chapterFileName(chapters.size)
            chapters.add(PackagedChapter(fileName, fallbackTitle, paragraphsToXhtml(preface)))
            toc.add(TocEntry(fallbackTitle, fileName))
        }

        headings.forEachIndexed { pos, heading ->
            val endLine = if (pos + 1 < headings.size) headings[pos + 1].headingLineIndex else lines.size
            val sectionBody =
                if (heading.bodyStartLineIndex < endLine) {
                    lines.subList(heading.bodyStartLineIndex, endLine).joinToString("\n")
                } else {
                    ""
                }
            val fileName = chapterFileName(chapters.size)
            val headingId = "h-${pos + 1}"
            val bodyHtml =
                buildString {
                    append("""<h1 id="$headingId">${escapeXml(heading.title)}</h1>""")
                    val paragraphs = paragraphsToXhtml(sectionBody)
                    if (paragraphs.isNotEmpty()) {
                        append('\n')
                        append(paragraphs)
                    }
                }
            chapters.add(PackagedChapter(fileName, heading.title, bodyHtml))
            toc.add(TocEntry(heading.title, "$fileName#$headingId"))
        }

        return PackagedDocument(
            title = fallbackTitle,
            chapters = chapters,
            tocEntries = toc,
        )
    }

    private fun buildChunkedDocument(
        text: String,
        fallbackTitle: String,
    ): PackagedDocument {
        val paragraphs =
            PARAGRAPH_SPLIT_REGEX
                .split(text.trim())
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        for (paragraph in paragraphs) {
            if (current.isNotEmpty() && current.length + paragraph.length + 2 > TARGET_CHUNK_CHARS) {
                chunks.add(current.toString())
                current.clear()
            }
            if (current.isNotEmpty()) current.append("\n\n")
            current.append(paragraph)
        }
        if (current.isNotEmpty()) chunks.add(current.toString())

        val chapters = mutableListOf<PackagedChapter>()
        val toc = mutableListOf<TocEntry>()
        chunks.forEachIndexed { index, chunk ->
            val fileName = chapterFileName(index)
            val chunkTitle = "$fallbackTitle (${index + 1})"
            chapters.add(PackagedChapter(fileName, chunkTitle, paragraphsToXhtml(chunk)))
            toc.add(TocEntry(chunkTitle, fileName))
        }

        return PackagedDocument(
            title = fallbackTitle,
            chapters = chapters,
            tocEntries = toc,
        )
    }

    private fun paragraphsToXhtml(text: String): String =
        PARAGRAPH_SPLIT_REGEX
            .split(text.trim())
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n") { block ->
                val content =
                    block
                        .split('\n')
                        .joinToString("<br/>\n") { line -> escapeXml(line.trimEnd()) }
                "<p>$content</p>"
            }
}

internal object MarkdownConverter {
    private val FRONTMATTER_KEY_VALUE = Regex("""^([A-Za-z0-9_-]+)\s*:\s*(.*)$""")
    private val EXTENSIONS = listOf(TablesExtension.create(), StrikethroughExtension.create())
    private val PARSER: Parser = Parser.builder().extensions(EXTENSIONS).build()
    private val RENDERER: HtmlRenderer = HtmlRenderer.builder().extensions(EXTENSIONS).build()

    fun convert(
        text: String,
        fallbackTitle: String,
    ): PackagedDocument {
        val (frontmatter, body) = extractFrontmatter(text)
        val renderedHtml = RENDERER.render(PARSER.parse(body))
        val fileName = chapterFileName(0)
        val sanitized = XhtmlSanitizer.cleanAndIndexHeadings(renderedHtml, fileName)

        val title =
            frontmatter["title"]?.takeIf { it.isNotBlank() }
                ?: sanitized.firstH1
                ?: fallbackTitle
        val author = frontmatter["author"]?.takeIf { it.isNotBlank() }
        val language = (frontmatter["language"] ?: frontmatter["lang"])?.takeIf { it.isNotBlank() }
        val description = frontmatter["description"]?.takeIf { it.isNotBlank() }

        return PackagedDocument(
            title = title,
            author = author,
            language = language,
            description = description,
            chapters = listOf(PackagedChapter(fileName, title, sanitized.bodyXhtml)),
            tocEntries = sanitized.tocEntries.ifEmpty { listOf(TocEntry(title, fileName)) },
        )
    }

    private fun extractFrontmatter(text: String): Pair<Map<String, String>, String> {
        if (!text.startsWith("---\n")) return emptyMap<String, String>() to text
        val lines = text.split('\n')
        var closingIndex = -1
        for (i in 1 until lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed == "---" || trimmed == "...") {
                closingIndex = i
                break
            }
        }
        if (closingIndex == -1) return emptyMap<String, String>() to text

        val metadata = mutableMapOf<String, String>()
        for (i in 1 until closingIndex) {
            val match = FRONTMATTER_KEY_VALUE.matchEntire(lines[i].trim()) ?: continue
            val key = match.groupValues[1].lowercase()
            val value = stripQuotes(match.groupValues[2].trim())
            if (value.isNotEmpty()) metadata[key] = value
        }
        val remaining = lines.subList(closingIndex + 1, lines.size).joinToString("\n")
        return metadata to remaining
    }

    private fun stripQuotes(value: String): String {
        if (value.length >= 2) {
            val first = value.first()
            val last = value.last()
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length - 1).trim()
            }
        }
        return value
    }
}

internal object HtmlConverter {
    fun convert(
        html: String,
        fallbackTitle: String,
    ): PackagedDocument {
        val doc = Jsoup.parse(html)
        val title = doc.title().trim().takeIf { it.isNotEmpty() } ?: fallbackTitle
        val author =
            doc
                .selectFirst("meta[name~=(?i)^author$]")
                ?.attr("content")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val description =
            doc
                .selectFirst("meta[name~=(?i)^description$]")
                ?.attr("content")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val htmlEl = doc.selectFirst("html")
        val language =
            htmlEl?.attr("lang")?.trim()?.takeIf { it.isNotEmpty() }
                ?: htmlEl?.attr("xml:lang")?.trim()?.takeIf { it.isNotEmpty() }

        val fileName = chapterFileName(0)
        val sanitized = XhtmlSanitizer.cleanAndIndexHeadings(doc.body().html(), fileName)

        return PackagedDocument(
            title = title,
            author = author,
            language = language,
            description = description,
            chapters = listOf(PackagedChapter(fileName, title, sanitized.bodyXhtml)),
            tocEntries = sanitized.tocEntries.ifEmpty { listOf(TocEntry(title, fileName)) },
        )
    }
}

internal data class SanitizedXhtml(
    val bodyXhtml: String,
    val tocEntries: List<TocEntry>,
    val firstH1: String?,
)

internal object XhtmlSanitizer {
    private val READER_SAFELIST: Safelist =
        Safelist
            .relaxed()
            .addTags("hr", "del", "s", "ins", "mark", "section", "article", "figure", "figcaption", "aside", "nav", "header", "footer")
            .addAttributes(":all", "id", "class", "lang", "dir")
            .addAttributes("a", "href", "title")
            .addAttributes("img", "src", "alt", "title", "width", "height")
            .addAttributes("td", "colspan", "rowspan")
            .addAttributes("th", "colspan", "rowspan", "scope")
            .preserveRelativeLinks(true)

    fun cleanAndIndexHeadings(
        rawBodyHtml: String,
        chapterFileName: String,
    ): SanitizedXhtml {
        val cleanedHtml = Jsoup.clean(rawBodyHtml, "https://nexo.local/", READER_SAFELIST)
        val fragmentDoc = Jsoup.parseBodyFragment(cleanedHtml)
        fragmentDoc
            .outputSettings()
            .syntax(Document.OutputSettings.Syntax.xml)
            .escapeMode(Entities.EscapeMode.xhtml)
            .charset(Charsets.UTF_8)
            .prettyPrint(false)

        val toc = mutableListOf<TocEntry>()
        var firstH1: String? = null
        var headingCounter = 0

        for (heading in fragmentDoc.body().select("h1, h2, h3")) {
            val text = heading.text().trim()
            if (heading.tagName().equals("h1", ignoreCase = true) && firstH1 == null && text.isNotEmpty()) {
                firstH1 = text
            }
            val id =
                heading.id().trim().takeIf { it.isNotEmpty() } ?: run {
                    headingCounter++
                    "h-$headingCounter".also { generated -> heading.attr("id", generated) }
                }
            if (text.isNotEmpty()) {
                toc.add(TocEntry(text, "$chapterFileName#$id"))
            }
        }

        return SanitizedXhtml(
            bodyXhtml = fragmentDoc.body().html(),
            tocEntries = toc,
            firstH1 = firstH1,
        )
    }
}
