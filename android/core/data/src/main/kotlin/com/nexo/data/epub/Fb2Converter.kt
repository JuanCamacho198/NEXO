package com.nexo.data.epub

import com.nexo.data.metadata.IsbnExtractor
import com.nexo.data.metadata.MetadataSanitizer
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Converts FictionBook 2 (`.fb2` and `.fb2.zip`) payloads into a [PackagedDocument]
 * ready for canonical EPUB 3 assembly.
 */
internal object Fb2Converter {
    private const val MAX_UNCOMPRESSED_BYTES = 100L * 1024L * 1024L
    private const val ZIP_BUFFER_SIZE = 8192
    private const val PROLOG_SCAN_BYTES = 512
    private const val UTF8_BOM_0 = 0xEF
    private const val UTF8_BOM_1 = 0xBB
    private const val UTF8_BOM_2 = 0xBF
    private const val UTF16_BOM_FE = 0xFE
    private const val UTF16_BOM_FF = 0xFF
    private const val BYTE_MASK = 0xFF
    private const val ZIP_MAGIC_0 = 0x50
    private const val ZIP_MAGIC_1 = 0x4B
    private const val ZIP_MAGIC_2 = 0x03
    private const val ZIP_MAGIC_3 = 0x04

    private val XML_ENCODING_REGEX =
        Regex("""encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""", RegexOption.IGNORE_CASE)

    fun convert(
        input: ByteArray,
        isZip: Boolean,
        fallbackTitle: String,
    ): PackagedDocument {
        val xmlBytes =
            if (isZip || hasZipMagic(input)) {
                extractFb2FromZip(input)
            } else {
                input
            }
        val xmlText = decodeFb2Xml(xmlBytes)
        val doc = Jsoup.parse(xmlText, "", Parser.xmlParser())
        val root = findRootElement(doc) ?: throw IllegalArgumentException("Invalid FB2 document: missing root element")

        val binaries = Fb2BinaryStore.parseBinaries(root)
        val meta = extractMetadata(root, binaries, fallbackTitle)

        val bodies = root.children().filter { it.localTagName() == "body" }
        val notesBody = bodies.firstOrNull { isNotesBody(it) }
        val mainBodies = bodies.filterNot { isNotesBody(it) }

        val notesMap = collectNoteSectionIds(notesBody)
        val renderer = Fb2BodyRenderer(binaries, notesMap)

        val chapters = mutableListOf<PackagedChapter>()
        val tocEntries = mutableListOf<TocEntry>()

        renderMainBodies(mainBodies, meta.title, renderer, chapters, tocEntries)
        if (notesBody != null) {
            renderNotesBody(notesBody, renderer, chapters, tocEntries)
        }

        if (chapters.isEmpty()) {
            val fileName = chapterFileName(0)
            chapters.add(PackagedChapter(fileName, meta.title, "<p></p>"))
            tocEntries.add(TocEntry(meta.title, fileName))
        }

        return PackagedDocument(
            title = meta.title,
            author = meta.author,
            language = meta.language,
            description = meta.description,
            isbn13 = meta.isbn13,
            series = meta.series,
            seriesIndex = meta.seriesIndex,
            chapters = chapters,
            tocEntries = tocEntries,
            assets = binaries.usedAssets(),
            cover = meta.cover,
        )
    }

    private fun hasZipMagic(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            (bytes[0].toInt() and BYTE_MASK) == ZIP_MAGIC_0 &&
            (bytes[1].toInt() and BYTE_MASK) == ZIP_MAGIC_1 &&
            (bytes[2].toInt() and BYTE_MASK) == ZIP_MAGIC_2 &&
            (bytes[3].toInt() and BYTE_MASK) == ZIP_MAGIC_3

    private fun extractFb2FromZip(zipBytes: ByteArray): ByteArray {
        var fallbackXml: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val entryName = entry.name.lowercase(Locale.US)
                if (!entry.isDirectory && !entryName.startsWith("__macosx/")) {
                    if (entryName.endsWith(".fb2")) {
                        return readBoundedEntry(zis)
                    } else if (fallbackXml == null && entryName.endsWith(".xml")) {
                        fallbackXml = readBoundedEntry(zis)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return fallbackXml
            ?: throw IllegalArgumentException("No .fb2 document found inside ZIP archive")
    }

    private fun readBoundedEntry(zis: ZipInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(ZIP_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = zis.read(buffer)
            if (read <= 0) break
            total += read
            if (total > MAX_UNCOMPRESSED_BYTES) {
                throw IllegalArgumentException("FB2 archive exceeds 100 MB safety limit")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    internal fun decodeFb2Xml(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        detectBomCharset(bytes)?.let { (charset, offset) ->
            return String(bytes, offset, bytes.size - offset, charset)
                .removePrefix("\uFEFF")
                .replace("\r\n", "\n")
                .replace("\r", "\n")
        }

        val prologLen = minOf(bytes.size, PROLOG_SCAN_BYTES)
        val asciiProlog = String(bytes, 0, prologLen, Charsets.ISO_8859_1)
        val declaredName =
            XML_ENCODING_REGEX
                .find(asciiProlog)
                ?.groupValues
                ?.get(1)
                ?.trim()
        if (!declaredName.isNullOrEmpty()) {
            val charset = runCatching { Charset.forName(declaredName) }.getOrNull()
            if (charset != null) {
                return String(bytes, charset)
                    .removePrefix("\uFEFF")
                    .replace("\r\n", "\n")
                    .replace("\r", "\n")
            }
        }
        return decodeTextWithFallback(bytes)
    }

    private fun detectBomCharset(bytes: ByteArray): Pair<Charset, Int>? {
        val b0 = bytes[0].toInt() and BYTE_MASK
        val b1 = if (bytes.size >= 2) bytes[1].toInt() and BYTE_MASK else -1
        val b2 = if (bytes.size >= 3) bytes[2].toInt() and BYTE_MASK else -1
        return when {
            bytes.size >= 3 && b0 == UTF8_BOM_0 && b1 == UTF8_BOM_1 && b2 == UTF8_BOM_2 ->
                Charsets.UTF_8 to 3
            bytes.size >= 2 && b0 == UTF16_BOM_FF && b1 == UTF16_BOM_FE ->
                Charsets.UTF_16LE to 2
            bytes.size >= 2 && b0 == UTF16_BOM_FE && b1 == UTF16_BOM_FF ->
                Charsets.UTF_16BE to 2
            else -> null
        }
    }

    private fun findRootElement(doc: Document): Element? =
        doc.children().firstOrNull { it.localTagName() == "fictionbook" }
            ?: doc.children().firstOrNull()

    private fun isNotesBody(body: Element): Boolean {
        val name = body.attr("name").trim().lowercase(Locale.US)
        return name == "notes" || name == "comments"
    }

    private fun collectNoteSectionIds(notesBody: Element?): Set<String> {
        if (notesBody == null) return emptySet()
        val ids = linkedSetOf<String>()
        for (el in notesBody.allElements) {
            if (el.localTagName() == "section") {
                val id = el.attr("id").trim()
                if (id.isNotEmpty()) ids.add(id)
            }
        }
        return ids
    }

    private fun extractMetadata(
        root: Element,
        binaries: Fb2BinaryStore,
        fallbackTitle: String,
    ): Fb2Metadata {
        val description = root.firstDirectChild("description")
        val titleInfo = description?.firstDirectChild("title-info")
        val publishInfo = description?.firstDirectChild("publish-info")

        val rawTitle = titleInfo?.firstDirectChild("book-title")?.text()?.trim()
        val title = rawTitle?.takeIf { !MetadataSanitizer.isJunkTitle(it) } ?: fallbackTitle

        val authors =
            titleInfo
                ?.directChildren("author")
                ?.mapNotNull { formatAuthor(it) }
                ?.distinct()
                .orEmpty()
        val author = authors.takeIf { it.isNotEmpty() }?.joinToString(", ")

        val annotation =
            titleInfo
                ?.firstDirectChild("annotation")
                ?.text()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        val language =
            titleInfo
                ?.firstDirectChild("lang")
                ?.text()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        val rawIsbn = publishInfo?.firstDirectChild("isbn")?.text()?.trim()
        val isbn13 = rawIsbn?.let { IsbnExtractor.extractFromIdentifiers(listOf(it)) }

        val sequenceEl =
            titleInfo
                ?.directChildren("sequence")
                ?.firstOrNull { el ->
                    el
                        .attr("name")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                        .isNotEmpty()
                }
        val series =
            sequenceEl
                ?.attr("name")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val seriesIndex =
            if (series != null) {
                normalizeSeriesIndex(sequenceEl.attr("number"))
            } else {
                null
            }

        val coverRef =
            titleInfo
                ?.firstDirectChild("coverpage")
                ?.allElements
                ?.firstOrNull { it.localTagName() == "image" }
                ?.fb2Href()
        val cover = coverRef?.let { binaries.resolveCover(it) }

        return Fb2Metadata(
            title = title,
            author = author,
            description = annotation,
            language = language,
            isbn13 = isbn13,
            series = series,
            seriesIndex = seriesIndex,
            cover = cover,
        )
    }

    private fun formatAuthor(authorEl: Element): String? {
        val first =
            authorEl
                .firstDirectChild("first-name")
                ?.text()
                ?.trim()
                .orEmpty()
        val middle =
            authorEl
                .firstDirectChild("middle-name")
                ?.text()
                ?.trim()
                .orEmpty()
        val last =
            authorEl
                .firstDirectChild("last-name")
                ?.text()
                ?.trim()
                .orEmpty()
        val combined = listOf(first, middle, last).filter { it.isNotEmpty() }.joinToString(" ")
        val candidate =
            combined.ifEmpty {
                authorEl
                    .firstDirectChild("nickname")
                    ?.text()
                    ?.trim()
                    .orEmpty()
            }
        return candidate.takeIf { it.isNotEmpty() }
    }

    private fun renderMainBodies(
        mainBodies: List<Element>,
        bookTitle: String,
        renderer: Fb2BodyRenderer,
        chapters: MutableList<PackagedChapter>,
        tocEntries: MutableList<TocEntry>,
    ) {
        for (body in mainBodies) {
            val sections = body.directChildren("section")
            val leadingNodes = body.children().filter { it.localTagName() != "section" }
            val leadingHtml =
                if (leadingNodes.isNotEmpty()) {
                    buildString {
                        leadingNodes.forEach { renderer.renderBlock(it, this, headingDepth = 0) }
                    }.trim()
                } else {
                    ""
                }

            if (sections.isEmpty()) {
                if (leadingHtml.isNotEmpty()) {
                    val fileName = chapterFileName(chapters.size)
                    chapters.add(PackagedChapter(fileName, bookTitle, leadingHtml))
                    tocEntries.add(TocEntry(bookTitle, fileName))
                }
                continue
            }

            sections.forEachIndexed { index, section ->
                val fileName = chapterFileName(chapters.size)
                val chapterTitle =
                    extractSectionTitle(section)
                        ?: if (sections.size == 1 && chapters.isEmpty()) bookTitle else "Chapter ${chapters.size + 1}"
                val subHeadings = mutableListOf<TocEntry>()
                val bodyHtml =
                    buildString {
                        if (index == 0 && leadingHtml.isNotEmpty()) {
                            appendLine(leadingHtml)
                        }
                        renderer.renderSection(section, this, headingDepth = 0, fileName = fileName, subToc = subHeadings)
                    }.trim()
                if (bodyHtml.isNotEmpty()) {
                    chapters.add(PackagedChapter(fileName, chapterTitle, bodyHtml))
                    tocEntries.add(TocEntry(chapterTitle, fileName))
                    tocEntries.addAll(subHeadings)
                }
            }
        }
    }

    private fun renderNotesBody(
        notesBody: Element,
        renderer: Fb2BodyRenderer,
        chapters: MutableList<PackagedChapter>,
        tocEntries: MutableList<TocEntry>,
    ) {
        val notesTitle = extractSectionTitle(notesBody) ?: "Notes"
        val noteSections = notesBody.directChildren("section")
        val html =
            buildString {
                append("<h1>").append(escapeXml(notesTitle)).appendLine("</h1>")
                if (noteSections.isNotEmpty()) {
                    for (section in noteSections) {
                        val id = section.attr("id").trim()
                        val idAttr = if (id.isNotEmpty()) """ id="${escapeXmlAttr(id)}"""" else ""
                        append("""<aside epub:type="footnote"$idAttr>""").appendLine()
                        for (child in section.children()) {
                            renderer.renderBlock(child, this, headingDepth = 2)
                        }
                        appendLine("</aside>")
                    }
                } else {
                    for (child in notesBody.children()) {
                        if (child.localTagName() != "title") {
                            renderer.renderBlock(child, this, headingDepth = 1)
                        }
                    }
                }
            }.trim()

        if (html.isNotEmpty()) {
            chapters.add(PackagedChapter(NOTES_FILE_NAME, notesTitle, html))
            tocEntries.add(TocEntry(notesTitle, NOTES_FILE_NAME))
        }
    }

    private fun extractSectionTitle(element: Element): String? =
        element
            .firstDirectChild("title")
            ?.text()
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private data class Fb2Metadata(
        val title: String,
        val author: String?,
        val description: String?,
        val language: String?,
        val isbn13: String?,
        val series: String?,
        val seriesIndex: String?,
        val cover: PackagedCover?,
    )

    internal const val NOTES_FILE_NAME = "notes.xhtml"
}

private class Fb2BinaryStore(
    private val binariesById: Map<String, DecodedBinary>,
) {
    private val registeredById = linkedMapOf<String, PackagedAsset>()
    private val orderedAssets = mutableListOf<PackagedAsset>()

    fun resolveCover(rawHref: String): PackagedCover? {
        val binary = lookup(rawHref) ?: return null
        return PackagedCover(
            extension = binary.extension,
            mediaType = binary.mediaType,
            bytes = binary.bytes,
        )
    }

    fun resolveInlineAsset(rawHref: String): PackagedAsset? {
        val key = rawHref.trim().removePrefix("#")
        if (key.isEmpty()) return null
        registeredById[key]?.let { return it }
        val binary = binariesById[key] ?: return null
        val index = orderedAssets.size + 1
        val asset =
            PackagedAsset(
                id = String.format(Locale.US, "img-%03d", index),
                href = String.format(Locale.US, "images/img-%03d.%s", index, binary.extension),
                mediaType = binary.mediaType,
                bytes = binary.bytes,
            )
        registeredById[key] = asset
        orderedAssets.add(asset)
        return asset
    }

    fun usedAssets(): List<PackagedAsset> = orderedAssets.toList()

    private fun lookup(rawHref: String): DecodedBinary? {
        val key = rawHref.trim().removePrefix("#")
        return if (key.isEmpty()) null else binariesById[key]
    }

    data class DecodedBinary(
        val id: String,
        val extension: String,
        val mediaType: String,
        val bytes: ByteArray,
    )

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")

        fun parseBinaries(root: Element): Fb2BinaryStore {
            val map = linkedMapOf<String, DecodedBinary>()
            for (el in root.directChildren("binary")) {
                val id = el.attr("id").trim()
                if (id.isEmpty()) continue
                val rawBase64 = el.wholeText().replace(WHITESPACE_REGEX, "")
                if (rawBase64.isEmpty()) continue
                val bytes =
                    runCatching { Base64.getMimeDecoder().decode(rawBase64) }
                        .getOrNull()
                        ?.takeIf { it.isNotEmpty() }
                        ?: continue
                val contentType = el.attr("content-type").trim().lowercase(Locale.US)
                val (ext, mediaType) = detectImageType(contentType, bytes) ?: continue
                map[id] = DecodedBinary(id = id, extension = ext, mediaType = mediaType, bytes = bytes)
            }
            return Fb2BinaryStore(map)
        }

        private fun detectImageType(
            declaredMime: String,
            bytes: ByteArray,
        ): Pair<String, String>? {
            sniffImageMime(bytes)?.let { return it }
            return when {
                declaredMime.contains("png") -> "png" to "image/png"
                declaredMime.contains("jpeg") || declaredMime.contains("jpg") -> "jpg" to "image/jpeg"
                declaredMime.contains("gif") -> "gif" to "image/gif"
                declaredMime.contains("webp") -> "webp" to "image/webp"
                declaredMime.contains("svg") -> "svg" to "image/svg+xml"
                else -> null
            }
        }
    }
}

private class Fb2BodyRenderer(
    private val binaries: Fb2BinaryStore,
    private val noteIds: Set<String>,
) {
    private var headingCounter = 0

    fun renderSection(
        section: Element,
        out: StringBuilder,
        headingDepth: Int,
        fileName: String,
        subToc: MutableList<TocEntry>,
    ) {
        val secId = section.attr("id").trim()
        val idAttr = if (secId.isNotEmpty()) """ id="${escapeXmlAttr(secId)}"""" else ""
        out.append("<section").append(idAttr).appendLine(">")
        for (child in section.children()) {
            when (child.localTagName()) {
                "section" -> {
                    val nestedDepth = (headingDepth + 1).coerceAtMost(MAX_HEADING_LEVEL - 1)
                    val nestedTitle =
                        child
                            .firstDirectChild("title")
                            ?.text()
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    val nestedId =
                        child.attr("id").trim().takeIf { it.isNotEmpty() } ?: run {
                            headingCounter++
                            "sec-$headingCounter"
                        }
                    if (nestedTitle != null && nestedDepth <= 2) {
                        subToc.add(TocEntry(nestedTitle, "$fileName#$nestedId"))
                    }
                    renderNestedSection(child, nestedId, out, nestedDepth, fileName, subToc)
                }
                else -> renderBlock(child, out, headingDepth)
            }
        }
        out.appendLine("</section>")
    }

    private fun renderNestedSection(
        section: Element,
        sectionId: String,
        out: StringBuilder,
        headingDepth: Int,
        fileName: String,
        subToc: MutableList<TocEntry>,
    ) {
        out.append("""<section id="${escapeXmlAttr(sectionId)}">""").appendLine()
        for (child in section.children()) {
            if (child.localTagName() == "section") {
                val nextDepth = (headingDepth + 1).coerceAtMost(MAX_HEADING_LEVEL - 1)
                val nextId =
                    child.attr("id").trim().takeIf { it.isNotEmpty() } ?: run {
                        headingCounter++
                        "sec-$headingCounter"
                    }
                renderNestedSection(child, nextId, out, nextDepth, fileName, subToc)
            } else {
                renderBlock(child, out, headingDepth)
            }
        }
        out.appendLine("</section>")
    }

    fun renderBlock(
        el: Element,
        out: StringBuilder,
        headingDepth: Int,
    ) {
        when (el.localTagName()) {
            "title" -> renderTitle(el, out, headingDepth)
            "subtitle" -> renderTaggedBlock(el, "h3", """ class="fb2-subtitle"""", out)
            "p" -> renderParagraph(el, out)
            "empty-line" -> out.appendLine("""<p class="fb2-empty">&#160;</p>""")
            "epigraph" -> renderContainer(el, "blockquote", """ class="fb2-epigraph"""", out, headingDepth)
            "cite" -> renderContainer(el, "blockquote", """ class="fb2-cite"""", out, headingDepth)
            "annotation" -> renderContainer(el, "div", """ class="fb2-annotation"""", out, headingDepth)
            "text-author" -> {
                out.append("""<p class="fb2-text-author"><em>""")
                renderInlineChildren(el, out)
                out.appendLine("</em></p>")
            }
            "poem" -> renderPoem(el, out, headingDepth)
            "image" -> renderBlockImage(el, out)
            "table" -> renderTable(el, out)
            else -> {
                if (el.children().isNotEmpty()) {
                    el.children().forEach { renderBlock(it, out, headingDepth) }
                } else {
                    val text = el.text().trim()
                    if (text.isNotEmpty()) {
                        out.append("<p>").append(escapeXml(text)).appendLine("</p>")
                    }
                }
            }
        }
    }

    private fun renderTitle(
        el: Element,
        out: StringBuilder,
        headingDepth: Int,
    ) {
        val level = (headingDepth + 1).coerceIn(1, MAX_HEADING_LEVEL)
        val parts = el.children().filter { it.localTagName() == "p" }
        out.append("<h").append(level).append(">")
        if (parts.isNotEmpty()) {
            parts.forEachIndexed { idx, p ->
                if (idx > 0) out.append("<br/>")
                renderInlineChildren(p, out)
            }
        } else {
            renderInlineChildren(el, out)
        }
        out.append("</h").append(level).appendLine(">")
    }

    private fun renderTaggedBlock(
        el: Element,
        tag: String,
        attrs: String,
        out: StringBuilder,
    ) {
        out
            .append("<")
            .append(tag)
            .append(attrs)
            .append(">")
        renderInlineChildren(el, out)
        out.append("</").append(tag).appendLine(">")
    }

    private fun renderParagraph(
        el: Element,
        out: StringBuilder,
    ) {
        val id = el.attr("id").trim()
        val idAttr = if (id.isNotEmpty()) """ id="${escapeXmlAttr(id)}"""" else ""
        out.append("<p").append(idAttr).append(">")
        renderInlineChildren(el, out)
        out.appendLine("</p>")
    }

    private fun renderContainer(
        el: Element,
        tag: String,
        attrs: String,
        out: StringBuilder,
        headingDepth: Int,
    ) {
        out
            .append("<")
            .append(tag)
            .append(attrs)
            .appendLine(">")
        el.children().forEach { renderBlock(it, out, headingDepth + 1) }
        out.append("</").append(tag).appendLine(">")
    }

    private fun renderPoem(
        el: Element,
        out: StringBuilder,
        headingDepth: Int,
    ) {
        out.appendLine("""<div class="fb2-poem">""")
        for (child in el.children()) {
            if (child.localTagName() == "stanza") {
                out.append("""<p class="fb2-stanza">""")
                val verses = child.children().filter { it.localTagName() == "v" }
                verses.forEachIndexed { idx, v ->
                    if (idx > 0) out.append("<br/>")
                    renderInlineChildren(v, out)
                }
                out.appendLine("</p>")
            } else {
                renderBlock(child, out, headingDepth + 1)
            }
        }
        out.appendLine("</div>")
    }

    private fun renderBlockImage(
        el: Element,
        out: StringBuilder,
    ) {
        val href = el.fb2Href() ?: return
        val asset = binaries.resolveInlineAsset(href) ?: return
        val alt = el.attr("alt").trim()
        val title = el.attr("title").trim()
        out.append("""<figure class="fb2-image"><img src="${escapeXmlAttr(asset.href)}" alt="${escapeXmlAttr(alt)}"/>""")
        if (title.isNotEmpty()) {
            out.append("<figcaption>").append(escapeXml(title)).append("</figcaption>")
        }
        out.appendLine("</figure>")
    }

    private fun renderTable(
        el: Element,
        out: StringBuilder,
    ) {
        out.appendLine("<table>")
        for (row in el.directChildren("tr")) {
            out.append("<tr>")
            for (cell in row.children()) {
                val cellTag = if (cell.localTagName() == "th") "th" else "td"
                val colspan = cell.attr("colspan").trim().takeIf { it.isNotEmpty() }
                val rowspan = cell.attr("rowspan").trim().takeIf { it.isNotEmpty() }
                out.append("<").append(cellTag)
                if (colspan != null) out.append(""" colspan="${escapeXmlAttr(colspan)}"""")
                if (rowspan != null) out.append(""" rowspan="${escapeXmlAttr(rowspan)}"""")
                out.append(">")
                renderInlineChildren(cell, out)
                out.append("</").append(cellTag).append(">")
            }
            out.appendLine("</tr>")
        }
        out.appendLine("</table>")
    }

    private fun renderInlineChildren(
        parent: Element,
        out: StringBuilder,
    ) {
        for (node in parent.childNodes()) {
            renderInlineNode(node, out)
        }
    }

    private fun renderInlineNode(
        node: Node,
        out: StringBuilder,
    ) {
        when (node) {
            is TextNode -> out.append(escapeXml(node.wholeText))
            is Element -> {
                when (node.localTagName()) {
                    "emphasis" -> wrapInline("em", node, out)
                    "strong" -> wrapInline("strong", node, out)
                    "strikethrough" -> wrapInline("del", node, out)
                    "sub" -> wrapInline("sub", node, out)
                    "sup" -> wrapInline("sup", node, out)
                    "code" -> wrapInline("code", node, out)
                    "style" -> wrapInline("span", node, out)
                    "a" -> renderLink(node, out)
                    "image" -> renderInlineImage(node, out)
                    else -> renderInlineChildren(node, out)
                }
            }
        }
    }

    private fun wrapInline(
        tag: String,
        el: Element,
        out: StringBuilder,
    ) {
        out.append("<").append(tag).append(">")
        renderInlineChildren(el, out)
        out.append("</").append(tag).append(">")
    }

    private fun renderLink(
        el: Element,
        out: StringBuilder,
    ) {
        val rawHref = el.fb2Href()?.trim().orEmpty()
        val isNoteType = el.attr("type").equals("note", ignoreCase = true)
        val fragment = rawHref.removePrefix("#")
        when {
            rawHref.startsWith("#") && (isNoteType || fragment in noteIds) -> {
                val target = "${Fb2Converter.NOTES_FILE_NAME}#$fragment"
                out.append("""<a epub:type="noteref" href="${escapeXmlAttr(target)}">""")
                renderInlineChildren(el, out)
                out.append("</a>")
            }
            rawHref.startsWith("#") -> {
                out.append("""<a href="${escapeXmlAttr(rawHref)}">""")
                renderInlineChildren(el, out)
                out.append("</a>")
            }
            isSafeExternalHref(rawHref) -> {
                out.append("""<a href="${escapeXmlAttr(rawHref)}">""")
                renderInlineChildren(el, out)
                out.append("</a>")
            }
            else -> renderInlineChildren(el, out)
        }
    }

    private fun renderInlineImage(
        el: Element,
        out: StringBuilder,
    ) {
        val href = el.fb2Href() ?: return
        val asset = binaries.resolveInlineAsset(href) ?: return
        val alt = el.attr("alt").trim()
        out.append("""<img src="${escapeXmlAttr(asset.href)}" alt="${escapeXmlAttr(alt)}"/>""")
    }

    private fun isSafeExternalHref(href: String): Boolean {
        val lower = href.lowercase(Locale.US)
        return lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")
    }

    private companion object {
        const val MAX_HEADING_LEVEL = 6
    }
}

internal fun sniffImageMime(bytes: ByteArray): Pair<String, String>? {
    if (bytes.size < 4) return null
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF
    val b2 = bytes[2].toInt() and 0xFF
    val b3 = bytes[3].toInt() and 0xFF
    return when {
        b0 == PNG_0 && b1 == PNG_1 && b2 == PNG_2 && b3 == PNG_3 -> "png" to "image/png"
        b0 == JPEG_0 && b1 == JPEG_1 && b2 == JPEG_2 -> "jpg" to "image/jpeg"
        b0 == GIF_0 && b1 == GIF_1 && b2 == GIF_2 -> "gif" to "image/gif"
        bytes.size >= WEBP_MIN_BYTES &&
            b0 == RIFF_0 &&
            b1 == RIFF_1 &&
            b2 == RIFF_2 &&
            b3 == RIFF_3 &&
            String(bytes, WEBP_MARKER_OFFSET, 4, Charsets.US_ASCII) == "WEBP" -> "webp" to "image/webp"
        else -> null
    }
}

private const val PNG_0 = 0x89
private const val PNG_1 = 0x50
private const val PNG_2 = 0x4E
private const val PNG_3 = 0x47
private const val JPEG_0 = 0xFF
private const val JPEG_1 = 0xD8
private const val JPEG_2 = 0xFF
private const val GIF_0 = 0x47
private const val GIF_1 = 0x49
private const val GIF_2 = 0x46
private const val RIFF_0 = 0x52
private const val RIFF_1 = 0x49
private const val RIFF_2 = 0x46
private const val RIFF_3 = 0x46
private const val WEBP_MIN_BYTES = 12
private const val WEBP_MARKER_OFFSET = 8

private fun Element.localTagName(): String = tagName().substringAfter(':').lowercase(Locale.US)

private fun Element.directChildren(localName: String): List<Element> = children().filter { it.localTagName() == localName }

private fun Element.firstDirectChild(localName: String): Element? = children().firstOrNull { it.localTagName() == localName }

private fun Element.fb2Href(): String? =
    attributes()
        .asList()
        .firstOrNull { attr ->
            val key = attr.key.substringAfter(':').lowercase(Locale.US)
            key == "href"
        }?.value
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
