package com.nexo.data.epub

import com.nexo.data.metadata.IsbnExtractor
import com.nexo.data.metadata.MetadataSanitizer
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.safety.Safelist
import java.io.File
import java.util.Locale

internal data class GutenbergResult(
    val body: String,
    val title: String? = null,
    val author: String? = null,
    val language: String? = null,
)

internal object GutenbergPreprocessor {
    private val START_MARKER =
        Regex("""\*\*\*\s*START OF (?:THE|THIS) PROJECT GUTENBERG EBOOK[^*]*\*\*\*""", RegexOption.IGNORE_CASE)
    private val END_MARKER =
        Regex("""\*\*\*\s*END OF (?:THE|THIS) PROJECT GUTENBERG EBOOK[^*]*\*\*\*""", RegexOption.IGNORE_CASE)
    private val TITLE_LINE = Regex("""^Title\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val AUTHOR_LINE = Regex("""^Author\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val LANGUAGE_LINE = Regex("""^Language\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)

    private val LANGUAGE_MAP =
        mapOf(
            "english" to "en",
            "spanish" to "es",
            "español" to "es",
            "french" to "fr",
            "français" to "fr",
            "german" to "de",
            "deutsch" to "de",
            "italian" to "it",
            "italiano" to "it",
            "portuguese" to "pt",
            "português" to "pt",
            "dutch" to "nl",
            "russian" to "ru",
            "japanese" to "ja",
            "chinese" to "zh",
            "latin" to "la",
        )

    fun preprocess(text: String): GutenbergResult {
        val startMatch = START_MARKER.find(text)
        val preamble = if (startMatch != null) text.substring(0, startMatch.range.first) else ""
        val afterStartIndex = if (startMatch != null) startMatch.range.last + 1 else 0
        val endMatch = END_MARKER.find(text, startIndex = afterStartIndex)

        var title: String? = null
        var author: String? = null
        var language: String? = null

        if (preamble.isNotEmpty()) {
            for (line in preamble.split('\n')) {
                val trimmed = line.trim()
                if (title == null) {
                    TITLE_LINE.matchEntire(trimmed)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        title = it
                    }
                }
                if (author == null) {
                    AUTHOR_LINE.matchEntire(trimmed)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        author = it
                    }
                }
                if (language == null) {
                    LANGUAGE_LINE.matchEntire(trimmed)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        language = normalizeLanguage(it)
                    }
                }
            }
        }

        val sliced =
            if (startMatch != null || endMatch != null) {
                val endIndex = endMatch?.range?.first ?: text.length
                text.substring(afterStartIndex, endIndex).trim()
            } else {
                ""
            }

        val finalBody = if (sliced.isNotEmpty()) sliced else text
        return GutenbergResult(
            body = finalBody,
            title = title,
            author = author,
            language = language,
        )
    }

    private fun normalizeLanguage(raw: String): String {
        val cleaned = raw.substringBefore(',').substringBefore(';').trim()
        val mapped = LANGUAGE_MAP[cleaned.lowercase(Locale.US)]
        return mapped ?: cleaned
    }
}

internal object TxtParagraphFormatter {
    private const val HARD_WRAP_MIN_LENGTH = 50
    private const val HARD_WRAP_MAX_LENGTH = 85
    private const val HARD_WRAP_RATIO_THRESHOLD = 0.45
    private const val SHORT_INTENTIONAL_LINE_LIMIT = 45

    private val PARAGRAPH_SPLIT_REGEX = Regex("""\n\s*\n+""")
    private val SCENE_BREAK_REGEX = Regex("""^\s*(?:\*(?:\s*\*){2,}|-(?:\s*-){2,}|~(?:\s*~){2,})\s*$""")
    private val SENTENCE_END_CHARS = setOf('.', '?', '!', ':', '»', '”', '"')
    private val DIALOGUE_START_CHARS = setOf('—', '-', '"', '«', '“', '–')

    fun isHardWrapped(text: String): Boolean {
        val blocks = PARAGRAPH_SPLIT_REGEX.split(text.trim())
        var totalNonFinal = 0
        var hardWrappedCount = 0

        for (block in blocks) {
            val lines = block.split('\n').filter { it.isNotBlank() }
            if (lines.size < 2) continue
            for (i in 0 until lines.lastIndex) {
                val line = lines[i].trimEnd()
                totalNonFinal++
                val endsWithSentencePunctuation = line.isNotEmpty() && line.last() in SENTENCE_END_CHARS
                if (line.length in HARD_WRAP_MIN_LENGTH..HARD_WRAP_MAX_LENGTH && !endsWithSentencePunctuation) {
                    hardWrappedCount++
                }
            }
        }

        return totalNonFinal > 0 &&
            (hardWrappedCount.toDouble() / totalNonFinal.toDouble()) >= HARD_WRAP_RATIO_THRESHOLD
    }

    fun formatBlocksToXhtml(
        text: String,
        reflowHardWraps: Boolean,
    ): String =
        PARAGRAPH_SPLIT_REGEX
            .split(text.trim())
            .map { it.trim('\n', '\r') }
            .filter { it.isNotBlank() }
            .joinToString("\n") { block ->
                if (SCENE_BREAK_REGEX.matches(block.trim())) {
                    """<hr class="scene-break"/>"""
                } else {
                    renderParagraphBlock(block, reflowHardWraps)
                }
            }

    private fun renderParagraphBlock(
        block: String,
        reflowHardWraps: Boolean,
    ): String {
        val rawLines = block.split('\n')
        if (!reflowHardWraps) {
            val content = rawLines.joinToString("<br/>\n") { line -> escapeXml(line.trimEnd()) }
            return "<p>$content</p>"
        }

        val rendered = StringBuilder()
        for (i in rawLines.indices) {
            val curr = rawLines[i].trimEnd()
            if (i == 0) {
                rendered.append(escapeXml(curr))
                continue
            }
            val prev = rawLines[i - 1].trimEnd()
            if (shouldPreserveLineBreak(prev, curr)) {
                rendered.append("<br/>\n")
                rendered.append(escapeXml(curr))
            } else {
                rendered.append(' ')
                rendered.append(escapeXml(curr.trimStart()))
            }
        }
        return "<p>$rendered</p>"
    }

    private fun shouldPreserveLineBreak(
        prevLine: String,
        currLine: String,
    ): Boolean {
        val currTrimmedStart = currLine.trimStart()
        val startsWithDialogue = currTrimmedStart.isNotEmpty() && currTrimmedStart.first() in DIALOGUE_START_CHARS
        val currIndented = isIndentedLine(currLine)
        val prevIndented = isIndentedLine(prevLine)
        val prevIsShort = prevLine.trim().length < SHORT_INTENTIONAL_LINE_LIMIT
        return startsWithDialogue || currIndented || prevIndented || prevIsShort
    }

    private fun isIndentedLine(line: String): Boolean = line.startsWith("  ") || line.startsWith("\t")
}

internal object TxtConverter {
    private const val MAX_HEADING_LENGTH = 100
    private const val MIN_SETEXT_UNDERLINE_LENGTH = 3
    private const val MIN_AVG_BODY_CHARS = 100
    private const val LARGE_TEXT_THRESHOLD_CHARS = 50_000
    private const val TARGET_CHUNK_CHARS = 45_000

    private val TEMPLATE_A_REGEX =
        Regex("""^(\p{L}[\p{L}.]{0,20})\s+(\d+|[IVXLCDMivxlcdm]+)(?:\s*[:.\-—–]\s*.*)?$""")
    private val TEMPLATE_B_REGEX =
        Regex("""^(\p{L})\s*(\d+|[零〇一二三四五六七八九十百千]+)\s*(\p{L})(?:\s*[:.\-—–：]?\s*.*)?$""")
    private val STRICT_ROMAN_REGEX =
        Regex("""^M{0,3}(?:CM|CD|D?C{0,3})(?:XC|XL|L?X{0,3})(?:IX|IV|V?I{0,3})$""")
    private val SETEXT_UNDERLINE_REGEX = Regex("""^(=+|-+)$""")
    private val BARE_NUMERAL_REGEX = Regex("""^(?:[IVXLCDM]{1,7}|\d{1,4})\.?$""")
    private val PARAGRAPH_SPLIT_REGEX = Regex("""\n\s*\n+""")

    private data class DetectedHeading(
        val headingLineIndex: Int,
        val bodyStartLineIndex: Int,
        val title: String,
    )

    private data class StructuralMatch(
        val key: String,
        val number: Int,
        val heading: DetectedHeading,
    )

    fun convert(
        text: String,
        fallbackTitle: String,
    ): PackagedDocument {
        val gutenberg = GutenbergPreprocessor.preprocess(text)
        val body = gutenberg.body
        val effectiveTitle =
            gutenberg.title?.trim()?.takeIf { !MetadataSanitizer.isJunkTitle(it) }
                ?: fallbackTitle
        val reflowHardWraps = TxtParagraphFormatter.isHardWrapped(body)

        val lines = body.split('\n')
        val headings = detectHeadings(lines)
        val baseDoc =
            when {
                headings.size >= 2 -> buildMultiChapterDocument(lines, headings, effectiveTitle, reflowHardWraps)
                body.length > LARGE_TEXT_THRESHOLD_CHARS -> buildChunkedDocument(body, effectiveTitle, reflowHardWraps)
                else -> {
                    val fileName = chapterFileName(0)
                    val bodyXhtml = TxtParagraphFormatter.formatBlocksToXhtml(body, reflowHardWraps)
                    PackagedDocument(
                        title = effectiveTitle,
                        chapters = listOf(PackagedChapter(fileName, effectiveTitle, bodyXhtml)),
                        tocEntries = listOf(TocEntry(effectiveTitle, fileName)),
                    )
                }
            }
        return baseDoc.copy(
            author = MetadataSanitizer.normalizeAuthor(gutenberg.author),
            language = gutenberg.language,
            isbn13 = IsbnExtractor.extractFromText(text),
        )
    }

    private fun detectHeadings(lines: List<String>): List<DetectedHeading> {
        val tier1 = detectStructuralSequenceHeadings(lines)
        if (tier1.size >= 2) return tier1

        val tier2 = detectSetextHeadings(lines)
        if (tier2.size >= 2) return tier2

        val tier3 = detectBareNumeralHeadings(lines)
        if (tier3.size >= 2) return tier3

        return emptyList()
    }

    private fun detectStructuralSequenceHeadings(lines: List<String>): List<DetectedHeading> {
        val groups = linkedMapOf<String, MutableList<StructuralMatch>>()

        for (index in lines.indices) {
            val trimmed = lines[index].trim()
            if (!isIsolatedCandidate(lines, index, trimmed)) continue

            val match = matchStructuralTemplate(index, trimmed) ?: continue
            groups.getOrPut(match.key) { mutableListOf() }.add(match)
        }

        val validHeadings = mutableListOf<DetectedHeading>()
        for (matches in groups.values) {
            if (matches.size < 2) continue
            if (!isMonotonicIncreasing(matches.map { it.number })) continue
            val groupHeadings = matches.map { it.heading }
            if (!hasSubstantialAverageBody(lines, groupHeadings)) continue
            validHeadings.addAll(groupHeadings)
        }

        return validHeadings.sortedBy { it.headingLineIndex }
    }

    private fun matchStructuralTemplate(
        lineIndex: Int,
        trimmed: String,
    ): StructuralMatch? {
        TEMPLATE_A_REGEX.matchEntire(trimmed)?.let { result ->
            val prefix = result.groupValues[1].lowercase(Locale.ROOT)
            val number = parseRomanOrArabic(result.groupValues[2]) ?: return null
            return StructuralMatch(
                key = "A:$prefix",
                number = number,
                heading = DetectedHeading(lineIndex, lineIndex + 1, trimmed),
            )
        }

        TEMPLATE_B_REGEX.matchEntire(trimmed)?.let { result ->
            val prefix = result.groupValues[1].lowercase(Locale.ROOT)
            val number = parseCjkOrArabic(result.groupValues[2]) ?: return null
            val suffix = result.groupValues[3].lowercase(Locale.ROOT)
            return StructuralMatch(
                key = "B:$prefix:$suffix",
                number = number,
                heading = DetectedHeading(lineIndex, lineIndex + 1, trimmed),
            )
        }

        return null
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
                if (!isIsolatedCandidate(lines, index, trimmed) || !BARE_NUMERAL_REGEX.matches(trimmed)) {
                    return@mapNotNull null
                }
                val number = parseRomanOrArabic(trimmed.removeSuffix(".")) ?: return@mapNotNull null
                number to DetectedHeading(index, index + 1, trimmed)
            }
        if (candidates.size < 2) return emptyList()

        val numbers = candidates.map { it.first }
        if (!isStrictlyIncreasing(numbers)) return emptyList()

        val headings = candidates.map { it.second }
        return if (hasSubstantialAverageBody(lines, headings)) headings else emptyList()
    }

    private fun isMonotonicIncreasing(numbers: List<Int>): Boolean {
        if (numbers.size < 2) return false
        var hasIncrease = false
        for (i in 1 until numbers.size) {
            if (numbers[i] < numbers[i - 1]) return false
            if (numbers[i] > numbers[i - 1]) hasIncrease = true
        }
        return hasIncrease
    }

    private fun isStrictlyIncreasing(numbers: List<Int>): Boolean {
        if (numbers.size < 2) return false
        for (i in 1 until numbers.size) {
            if (numbers[i] <= numbers[i - 1]) return false
        }
        return true
    }

    private fun hasSubstantialAverageBody(
        lines: List<String>,
        headings: List<DetectedHeading>,
    ): Boolean {
        if (headings.isEmpty()) return false
        val avgBodyChars =
            headings.indices
                .map { pos ->
                    val bodyStart = headings[pos].bodyStartLineIndex
                    val bodyEnd = if (pos + 1 < headings.size) headings[pos + 1].headingLineIndex else lines.size
                    if (bodyStart >= bodyEnd) {
                        0
                    } else {
                        lines
                            .subList(bodyStart, bodyEnd)
                            .joinToString("\n")
                            .trim()
                            .length
                    }
                }.average()
        return avgBodyChars >= MIN_AVG_BODY_CHARS
    }

    private fun parseRomanOrArabic(token: String): Int? = token.toIntOrNull()?.takeIf { it >= 0 } ?: parseRoman(token)

    private fun parseRoman(raw: String): Int? {
        val upper = raw.uppercase(Locale.US)
        if (upper.isEmpty() || !STRICT_ROMAN_REGEX.matches(upper)) return null
        var total = 0
        var prev = 0
        for (i in upper.lastIndex downTo 0) {
            val value =
                when (upper[i]) {
                    'I' -> 1
                    'V' -> 5
                    'X' -> 10
                    'L' -> 50
                    'C' -> 100
                    'D' -> 500
                    'M' -> 1000
                    else -> return null
                }
            if (value < prev) {
                total -= value
            } else {
                total += value
                prev = value
            }
        }
        return total.takeIf { it > 0 }
    }

    private fun parseCjkOrArabic(token: String): Int? {
        token.toIntOrNull()?.takeIf { it >= 0 }?.let { return it }
        if (token.isEmpty()) return null

        val hasUnit = token.any { it == '十' || it == '百' || it == '千' }
        if (!hasUnit) {
            var value = 0
            for (ch in token) {
                val digit = cjkDigit(ch) ?: return null
                value = value * 10 + digit
            }
            return value
        }

        var total = 0
        var current = 0
        for (ch in token) {
            val digit = cjkDigit(ch)
            if (digit != null) {
                current = digit
            } else {
                val unit =
                    when (ch) {
                        '十' -> 10
                        '百' -> 100
                        '千' -> 1000
                        else -> return null
                    }
                val factor = if (current == 0) 1 else current
                total += factor * unit
                current = 0
            }
        }
        return total + current
    }

    private fun cjkDigit(ch: Char): Int? =
        when (ch) {
            '零', '〇' -> 0
            '一' -> 1
            '二' -> 2
            '三' -> 3
            '四' -> 4
            '五' -> 5
            '六' -> 6
            '七' -> 7
            '八' -> 8
            '九' -> 9
            else -> null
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
        title: String,
        reflowHardWraps: Boolean,
    ): PackagedDocument {
        val chapters = mutableListOf<PackagedChapter>()
        val toc = mutableListOf<TocEntry>()

        val preface = lines.subList(0, headings.first().headingLineIndex).joinToString("\n").trim()
        if (preface.isNotEmpty()) {
            val fileName = chapterFileName(chapters.size)
            val xhtml = TxtParagraphFormatter.formatBlocksToXhtml(preface, reflowHardWraps)
            chapters.add(PackagedChapter(fileName, title, xhtml))
            toc.add(TocEntry(title, fileName))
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
                    val paragraphs = TxtParagraphFormatter.formatBlocksToXhtml(sectionBody, reflowHardWraps)
                    if (paragraphs.isNotEmpty()) {
                        append('\n')
                        append(paragraphs)
                    }
                }
            chapters.add(PackagedChapter(fileName, heading.title, bodyHtml))
            toc.add(TocEntry(heading.title, "$fileName#$headingId"))
        }

        return PackagedDocument(
            title = title,
            chapters = chapters,
            tocEntries = toc,
        )
    }

    private fun buildChunkedDocument(
        text: String,
        title: String,
        reflowHardWraps: Boolean,
    ): PackagedDocument {
        val paragraphs =
            PARAGRAPH_SPLIT_REGEX
                .split(text.trim())
                .map { it.trim('\n', '\r') }
                .filter { it.isNotBlank() }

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
            val chunkTitle = "$title (${index + 1})"
            val xhtml = TxtParagraphFormatter.formatBlocksToXhtml(chunk, reflowHardWraps)
            chapters.add(PackagedChapter(fileName, chunkTitle, xhtml))
            toc.add(TocEntry(chunkTitle, fileName))
        }

        return PackagedDocument(
            title = title,
            chapters = chapters,
            tocEntries = toc,
        )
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
        baseDir: File? = null,
    ): PackagedDocument {
        val (frontmatter, body) = extractFrontmatter(text)
        val renderedHtml = RENDERER.render(PARSER.parse(body))
        val fragmentDoc = XhtmlSanitizer.parseCleanedBody(renderedHtml)
        val bodyEl = fragmentDoc.body()

        val embedder = SimpleFormatImageEmbedder(baseDir)
        val cover = extractMarkdownCover(frontmatter, bodyEl, embedder)
        embedder.embedImagesInElement(bodyEl)

        val firstH1 =
            bodyEl
                .selectFirst("h1")
                ?.text()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val title =
            frontmatter["title"]?.trim()?.takeIf { !MetadataSanitizer.isJunkTitle(it) }
                ?: firstH1?.takeIf { !MetadataSanitizer.isJunkTitle(it) }
                ?: fallbackTitle
        val author = MetadataSanitizer.normalizeAuthor(frontmatter["author"])
        val language = (frontmatter["language"] ?: frontmatter["lang"])?.takeIf { it.isNotBlank() }
        val description = MetadataSanitizer.cleanDescription(frontmatter["description"])
        val isbn13 =
            IsbnExtractor.extractFromIdentifiers(
                listOfNotNull(
                    frontmatter["isbn"],
                    frontmatter["isbn13"],
                    frontmatter["isbn-13"],
                    frontmatter["isbn10"],
                    frontmatter["isbn-10"],
                ),
            ) ?: IsbnExtractor.extractFromText(body)

        val topLevelH1Count = bodyEl.children().count { it.tagName().equals("h1", ignoreCase = true) }
        val (chapters, tocEntries) =
            if (topLevelH1Count >= 2) {
                splitByTopLevelH1(bodyEl, title)
            } else {
                val fileName = chapterFileName(0)
                val indexed = XhtmlSanitizer.indexHeadingsInBody(bodyEl, fileName)
                listOf(PackagedChapter(fileName, title, indexed.bodyXhtml)) to
                    indexed.tocEntries.ifEmpty { listOf(TocEntry(title, fileName)) }
            }

        return PackagedDocument(
            title = title,
            author = author,
            language = language,
            description = description,
            isbn13 = isbn13,
            chapters = chapters,
            tocEntries = tocEntries,
            assets = embedder.assets,
            cover = cover,
        )
    }

    private fun extractMarkdownCover(
        frontmatter: Map<String, String>,
        bodyEl: Element,
        embedder: SimpleFormatImageEmbedder,
    ): PackagedCover? {
        embedder.resolveCover(frontmatter["cover"])?.let { return it }

        val firstChild = bodyEl.children().firstOrNull() ?: return null
        val topImg =
            when {
                firstChild.tagName().equals("img", ignoreCase = true) -> firstChild
                firstChild.tagName().equals("p", ignoreCase = true) &&
                    firstChild.text().isBlank() &&
                    firstChild.select("img").size == 1 -> firstChild.selectFirst("img")
                else -> null
            }
        return topImg?.let { embedder.resolveCover(it.attr("src")) }
    }

    private fun splitByTopLevelH1(
        bodyEl: Element,
        documentTitle: String,
    ): Pair<List<PackagedChapter>, List<TocEntry>> {
        val preambleNodes = mutableListOf<Node>()
        val sections = mutableListOf<Pair<String, MutableList<Node>>>()

        for (node in bodyEl.childNodes().toList()) {
            val isH1 = node is Element && node.tagName().equals("h1", ignoreCase = true)
            if (isH1) {
                val headingTitle = (node as Element).text().trim().ifEmpty { documentTitle }
                sections.add(headingTitle to mutableListOf(node))
            } else if (sections.isEmpty()) {
                preambleNodes.add(node)
            } else {
                sections.last().second.add(node)
            }
        }

        val chapters = mutableListOf<PackagedChapter>()
        val toc = mutableListOf<TocEntry>()

        if (hasMeaningfulContent(preambleNodes)) {
            val fileName = chapterFileName(chapters.size)
            val sectionDoc = XhtmlSanitizer.createEmptyBodyDocument()
            preambleNodes.forEach { sectionDoc.body().appendChild(it.clone()) }
            val indexed = XhtmlSanitizer.indexHeadingsInBody(sectionDoc.body(), fileName)
            chapters.add(PackagedChapter(fileName, documentTitle, indexed.bodyXhtml))
            toc.add(TocEntry(documentTitle, fileName))
            toc.addAll(indexed.tocEntries)
        }

        for ((headingTitle, nodes) in sections) {
            val fileName = chapterFileName(chapters.size)
            val sectionDoc = XhtmlSanitizer.createEmptyBodyDocument()
            nodes.forEach { sectionDoc.body().appendChild(it.clone()) }
            val indexed = XhtmlSanitizer.indexHeadingsInBody(sectionDoc.body(), fileName, linkFirstH1ToFile = true)
            chapters.add(PackagedChapter(fileName, headingTitle, indexed.bodyXhtml))
            toc.addAll(indexed.tocEntries.ifEmpty { listOf(TocEntry(headingTitle, fileName)) })
        }

        return chapters to toc
    }

    private fun hasMeaningfulContent(nodes: List<Node>): Boolean =
        nodes.any { node ->
            when (node) {
                is TextNode -> node.text().isNotBlank()
                is Element -> true
                else -> false
            }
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
            val key = match.groupValues[1].lowercase(Locale.US)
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
    private val COVER_HINT_KEYWORDS = listOf("cover", "portada", "cubierta")
    private val PG_TITLE_PREFIX = Regex("""^The\s+Project\s+Gutenberg\s+eBook\s+of\s+""", RegexOption.IGNORE_CASE)
    private val PG_TITLE_SUFFIX = Regex("""\s*[|\-–—]\s*Project\s+Gutenberg\s*$""", RegexOption.IGNORE_CASE)
    private val PG_AUTHOR_LINE = Regex("""^Author\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val HTML_BR_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)

    fun convert(
        html: String,
        fallbackTitle: String,
        baseDir: File? = null,
    ): PackagedDocument {
        val doc = Jsoup.parse(html)
        val title = cleanHtmlTitle(doc.title()).takeIf { !MetadataSanitizer.isJunkTitle(it) } ?: fallbackTitle
        val author = extractHtmlAuthor(doc)
        val description =
            MetadataSanitizer.cleanDescription(
                doc
                    .selectFirst("meta[name~=(?i)^description$]")
                    ?.attr("content"),
            )
        val htmlIsbnCandidates =
            listOfNotNull(
                doc.selectFirst("meta[name~=(?i)^isbn(?:-?(?:13|10))?$]")?.attr("content"),
                doc.selectFirst("meta[property~=(?i)^book:isbn$]")?.attr("content"),
                doc.selectFirst("meta[name~=(?i)^dc\\.identifier$]")?.attr("content"),
            )
        val htmlEl = doc.selectFirst("html")
        val language =
            htmlEl?.attr("lang")?.trim()?.takeIf { it.isNotEmpty() }
                ?: htmlEl?.attr("xml:lang")?.trim()?.takeIf { it.isNotEmpty() }

        doc.select("#pg-header, #pg-footer, .pg-boilerplate").remove()

        val isbn13 =
            IsbnExtractor.extractFromIdentifiers(htmlIsbnCandidates)
                ?: IsbnExtractor.extractFromText(doc.body().text())

        val embedder = SimpleFormatImageEmbedder(baseDir)
        val cover = extractHtmlCover(doc, embedder)

        val fragmentDoc = XhtmlSanitizer.parseCleanedBody(doc.body().html())
        val bodyEl = fragmentDoc.body()
        embedder.embedImagesInElement(bodyEl)

        val fileName = chapterFileName(0)
        val sanitized = XhtmlSanitizer.indexHeadingsInBody(bodyEl, fileName)

        return PackagedDocument(
            title = title,
            author = author,
            language = language,
            description = description,
            isbn13 = isbn13,
            chapters = listOf(PackagedChapter(fileName, title, sanitized.bodyXhtml)),
            tocEntries = sanitized.tocEntries.ifEmpty { listOf(TocEntry(title, fileName)) },
            assets = embedder.assets,
            cover = cover,
        )
    }

    private fun cleanHtmlTitle(rawTitle: String): String =
        rawTitle
            .trim()
            .replace(PG_TITLE_PREFIX, "")
            .replace(PG_TITLE_SUFFIX, "")
            .trim()

    private fun extractHtmlAuthor(doc: Document): String? {
        MetadataSanitizer
            .normalizeAuthor(doc.selectFirst("meta[name~=(?i)^author$]")?.attr("content"))
            ?.let { return it }

        MetadataSanitizer
            .normalizeAuthor(doc.selectFirst("meta[name~=(?i)^dc\\.creator$]")?.attr("content"))
            ?.let { return it }

        return MetadataSanitizer.normalizeAuthor(extractPgHeaderAuthor(doc))
    }

    private fun extractPgHeaderAuthor(doc: Document): String? {
        val pgHeader = doc.selectFirst("#pg-header") ?: return null
        for (block in pgHeader.select("p, li, tr, dd")) {
            val match = PG_AUTHOR_LINE.matchEntire(block.text().trim())
            val candidate =
                match
                    ?.groupValues
                    ?.get(1)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            if (candidate != null) return candidate
        }
        val normalizedText =
            Jsoup
                .parseBodyFragment(pgHeader.html().replace(HTML_BR_REGEX, "\n"))
                .body()
                .wholeText()
        for (line in normalizedText.split('\n')) {
            val match = PG_AUTHOR_LINE.matchEntire(line.trim())
            val candidate =
                match
                    ?.groupValues
                    ?.get(1)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            if (candidate != null) return candidate
        }
        return null
    }

    private fun extractHtmlCover(
        doc: Document,
        embedder: SimpleFormatImageEmbedder,
    ): PackagedCover? {
        val ogImage =
            doc
                .selectFirst("meta[property~=(?i)^og:image$]")
                ?.attr("content")
        embedder.resolveCover(ogImage)?.let { return it }

        val metaCover =
            doc
                .selectFirst("meta[name~=(?i)^cover$]")
                ?.attr("content")
        embedder.resolveCover(metaCover)?.let { return it }

        for (img in doc.body().select("img[src]")) {
            val hints =
                listOf(
                    img.attr("alt"),
                    img.attr("src"),
                    img.attr("class"),
                    img.attr("id"),
                ).joinToString(" ").lowercase(Locale.US)
            if (COVER_HINT_KEYWORDS.any { keyword -> hints.contains(keyword) }) {
                embedder.resolveCover(img.attr("src"))?.let { return it }
            }
        }
        return null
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
            .addProtocols("img", "src", "data")
            .addAttributes("td", "colspan", "rowspan")
            .addAttributes("th", "colspan", "rowspan", "scope")
            .preserveRelativeLinks(true)

    fun parseCleanedBody(rawBodyHtml: String): Document {
        val cleanedHtml = Jsoup.clean(rawBodyHtml, "https://nexo.local/", READER_SAFELIST)
        return Jsoup.parseBodyFragment(cleanedHtml).apply {
            configureXhtmlOutput(this)
        }
    }

    fun createEmptyBodyDocument(): Document =
        Jsoup.parseBodyFragment("").apply {
            configureXhtmlOutput(this)
        }

    fun indexHeadingsInBody(
        body: Element,
        chapterFileName: String,
        linkFirstH1ToFile: Boolean = false,
    ): SanitizedXhtml {
        val toc = mutableListOf<TocEntry>()
        var firstH1: String? = null
        var linkedFirstH1 = false
        var headingCounter = 0

        for (heading in body.select("h1, h2, h3")) {
            val text = heading.text().trim()
            val isH1 = heading.tagName().equals("h1", ignoreCase = true)
            if (isH1 && firstH1 == null && text.isNotEmpty()) {
                firstH1 = text
            }
            val id =
                heading.id().trim().takeIf { it.isNotEmpty() } ?: run {
                    headingCounter++
                    "h-$headingCounter".also { generated -> heading.attr("id", generated) }
                }
            if (text.isNotEmpty()) {
                val href =
                    if (linkFirstH1ToFile && isH1 && !linkedFirstH1) {
                        linkedFirstH1 = true
                        chapterFileName
                    } else {
                        "$chapterFileName#$id"
                    }
                toc.add(TocEntry(text, href))
            }
        }

        return SanitizedXhtml(
            bodyXhtml = body.html(),
            tocEntries = toc,
            firstH1 = firstH1,
        )
    }

    private fun configureXhtmlOutput(document: Document) {
        document
            .outputSettings()
            .syntax(Document.OutputSettings.Syntax.xml)
            .escapeMode(Entities.EscapeMode.xhtml)
            .charset(Charsets.UTF_8)
            .prettyPrint(false)
    }
}
