package com.nexo.data.epub

import com.nexo.data.metadata.IsbnExtractor
import com.nexo.data.metadata.MetadataSanitizer
import org.jsoup.Jsoup
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

class ZipEpubParserService : EpubParserService {
    override suspend fun extractMetadata(inputStream: InputStream): Result<EpubMetadata> =
        runCatching {
            val zipBytes = inputStream.use { it.readBytes() }
            val rootFilePath =
                readRootFilePath(zipBytes)
                    ?: throw IllegalArgumentException("Invalid EPUB: missing rootfile in container.xml")

            val packageDocument =
                readZipEntryBytes(zipBytes, rootFilePath)
                    ?: throw IllegalArgumentException("Invalid EPUB: missing OPF package document")

            val parsed = parsePackageDocument(packageDocument)
            val coverBytes =
                parsed.coverHref
                    ?.let { href ->
                        resolvePath(rootFilePath, href)
                    }?.let { coverPath -> readZipEntryBytes(zipBytes, coverPath) }

            // ── Page estimation ──────────────────────────────────────
            val estimatedPageCount =
                estimatePages(
                    zipBytes = zipBytes,
                    rootFilePath = rootFilePath,
                    spineItemRefs = parsed.spineItemRefs,
                    manifestById = parsed.manifestById,
                )

            // ── ISBN: OPF dc:identifier first, else first 3 spine chapters ─
            val isbn13 =
                parsed.isbn13
                    ?: extractIsbnFromFirstChapters(
                        zipBytes = zipBytes,
                        rootFilePath = rootFilePath,
                        spineItemRefs = parsed.spineItemRefs,
                        manifestById = parsed.manifestById,
                    )

            val tags = buildTagsWithSeries(parsed.subjects, parsed.series, parsed.seriesIndex)

            EpubMetadata(
                // Blank, not an error: Internet Archive EPUBs may ship without dc:title and
                // the importer falls back to the catalog title or the file name.
                title = parsed.title.orEmpty(),
                author = parsed.author?.takeIf { it.isNotBlank() },
                description = parsed.description?.takeIf { it.isNotBlank() },
                chapterCount = parsed.spineItemCount,
                estimatedPageCount = estimatedPageCount,
                coverImageBytes = coverBytes,
                language = parsed.language?.takeIf { it.isNotBlank() },
                publisher = parsed.publisher?.takeIf { it.isNotBlank() },
                tags = tags,
                publishedDate = parsed.publishedDate?.takeIf { it.isNotBlank() },
                isbn13 = isbn13,
                series = parsed.series,
                seriesIndex = parsed.seriesIndex,
                isGeneratedCover = parsed.isGeneratedCover,
            )
        }

    /** Reading-order entries as ZIP paths, in spine order; empty when the package cannot be read. */
    fun readSpineHrefs(zipBytes: ByteArray): List<String> =
        runCatching {
            val rootFilePath = readRootFilePath(zipBytes) ?: return emptyList()
            val packageDocument = readZipEntryBytes(zipBytes, rootFilePath) ?: return emptyList()
            val parsed = parsePackageDocument(packageDocument)
            parsed.spineItemRefs.mapNotNull { idref -> parsed.manifestById[idref]?.let { resolvePath(rootFilePath, it) } }
        }.getOrDefault(emptyList())

    private fun readRootFilePath(zipBytes: ByteArray): String? {
        val containerXml = readZipEntryBytes(zipBytes, CONTAINER_XML_PATH) ?: return null
        val document = parseXml(containerXml)
        val rootFiles = document.getElementsByTagName("*")
        for (index in 0 until rootFiles.length) {
            val node = rootFiles.item(index)
            if (node is Element && node.localTagName() == "rootfile") {
                return node.getAttribute("full-path").takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    private fun parsePackageDocument(opfBytes: ByteArray): ParsedPackageDocument {
        val document = parseXml(opfBytes)
        val rawTitle = firstElementTextByLocalName(document, "title")
        val title = rawTitle?.trim()?.takeIf { !MetadataSanitizer.isJunkTitle(it) }
        val refinesMap = collectRefinesMetadata(document)
        val author = extractPreferredAuthor(document, refinesMap)
        val description = MetadataSanitizer.cleanDescription(firstElementTextByLocalName(document, "description"))
        val language = firstElementTextByLocalName(document, "language")
        val publisher = firstElementTextByLocalName(document, "publisher")
        val publishedDate = firstElementTextByLocalName(document, "date")
        val isbn13 = extractIsbnFromPackage(document)
        val (series, seriesIndex) = extractSeriesMetadata(document, refinesMap)
        // All dc:subject matches become tags; commas inside a subject are
        // stripped so the comma-separated encoding cannot be corrupted.
        val subjects =
            allElementsTextByLocalName(document, "subject")
                .map { it.replace(",", "").trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        val manifestById = mutableMapOf<String, String>()
        val allElements = document.getElementsByTagName("*")
        var coverItemId: String? = null
        var coverItemHref: String? = null
        var coverImageHref: String? = null
        var isGeneratedCover = false
        val guideCoverHrefs = mutableListOf<String>()
        val imageHrefs = mutableListOf<String>()
        val spineItemRefs = mutableListOf<String>()

        for (index in 0 until allElements.length) {
            val node = allElements.item(index)
            if (node !is Element) continue

            when (node.localTagName()) {
                "meta" -> {
                    // EPUB2: <meta name="cover" content="cover-id"/>; content may
                    // also carry the href directly.
                    if (node.getAttribute("name") == "cover") {
                        val content = node.getAttribute("content").takeIf { it.isNotBlank() }
                        if (content != null) {
                            coverItemId = content
                            if (content.contains('/') || content.contains('.')) {
                                coverItemHref = content
                            }
                        }
                    }
                    // NEXO simple-format packager marker for auto-generated fallback covers.
                    if (node.getAttribute("name") == "nexo:generated-cover" &&
                        node.getAttribute("content").trim().equals("true", ignoreCase = true)
                    ) {
                        isGeneratedCover = true
                    }
                    // EPUB3: <meta property="cover"> (rare legacy variant).
                    if (node.getAttribute("property") == "cover" && coverItemId == null) {
                        val content = node.textContent?.trim()?.takeIf { it.isNotBlank() }
                        coverItemId = content
                        if (content != null && (content.contains('/') || content.contains('.'))) {
                            coverItemHref = content
                        }
                    }
                }
                "item" -> {
                    val id = node.getAttribute("id").takeIf { it.isNotBlank() }
                    val href = node.getAttribute("href").takeIf { it.isNotBlank() }
                    if (id != null && href != null) {
                        manifestById[id] = href
                    }
                    // EPUB3 cover declared via item properties.
                    if (node.getAttribute("properties").splitWhitespace().contains("cover-image")) {
                        if (coverImageHref == null) coverImageHref = href
                    }
                    val mediaType = node.getAttribute("media-type")
                    if (href != null && mediaType.startsWith("image/")) {
                        imageHrefs.add(href)
                    }
                }
                "reference" -> {
                    val type = node.getAttribute("type")
                    if (type.equals("cover", ignoreCase = true)) {
                        node.getAttribute("href").takeIf { it.isNotBlank() }?.let(guideCoverHrefs::add)
                    }
                }
                "itemref" -> {
                    val idref = node.getAttribute("idref").takeIf { it.isNotBlank() }
                    if (idref != null) spineItemRefs.add(idref)
                }
            }
        }

        // Ordered chain mirroring desktop's `resolve_cover`:
        // EPUB3 cover-image → EPUB2 meta name=cover (id, then href fallback) →
        // guide reference type=cover → heuristic (named image, else first image).
        val coverHref =
            coverImageHref
                ?: coverItemId?.let(manifestById::get)
                ?: coverItemHref
                ?: guideCoverHrefs.firstOrNull()
                ?: heuristicCoverHref(imageHrefs)

        return ParsedPackageDocument(
            title = title,
            author = author,
            description = description,
            language = language,
            publisher = publisher,
            subjects = subjects,
            publishedDate = publishedDate,
            isbn13 = isbn13,
            series = series,
            seriesIndex = seriesIndex,
            coverHref = coverHref,
            isGeneratedCover = isGeneratedCover,
            spineItemCount = spineItemRefs.size,
            spineItemRefs = spineItemRefs,
            manifestById = manifestById,
        )
    }

    /**
     * Indexes EPUB 3 `<meta refines="#targetId" property="...">value</meta>`
     * declarations by target ID (without leading `#`) and property name.
     */
    private fun collectRefinesMetadata(document: Document): Map<String, Map<String, String>> {
        val result = mutableMapOf<String, MutableMap<String, String>>()
        val allElements = document.getElementsByTagName("*")
        for (index in 0 until allElements.length) {
            val node = allElements.item(index)
            if (node !is Element || node.localTagName() != "meta") continue
            val refines = node.getAttribute("refines").trim().removePrefix("#")
            val property = node.getAttribute("property").trim().lowercase(Locale.ROOT)
            val value = node.textContent?.trim()
            if (refines.isNotEmpty() && property.isNotEmpty() && !value.isNullOrBlank()) {
                result.getOrPut(refines) { mutableMapOf() }[property] = value
            }
        }
        return result
    }

    /**
     * Selects the primary author(s) from `<dc:creator>` elements, preferring
     * explicit `aut` roles (`opf:role="aut"` or EPUB 3 `refines` `role=aut`)
     * over unroled creators and deprioritizing secondary roles (`trl`, `ill`,
     * `edt`, etc.). Every candidate is normalized via [MetadataSanitizer].
     */
    private fun extractPreferredAuthor(
        document: Document,
        refinesMap: Map<String, Map<String, String>>,
    ): String? {
        val primaryAuthors = mutableListOf<String>()
        val unroledCreators = mutableListOf<String>()
        val otherCreators = mutableListOf<String>()
        val secondaryCreators = mutableListOf<String>()

        val allElements = document.getElementsByTagName("*")
        for (index in 0 until allElements.length) {
            val node = allElements.item(index)
            if (node !is Element || node.localTagName() != "creator") continue

            val normalized = MetadataSanitizer.normalizeAuthor(node.textContent) ?: continue
            val id = node.getAttribute("id").trim()
            val role =
                (attributeByLocalName(node, "role") ?: refinesMap[id]?.get("role"))
                    ?.trim()
                    ?.lowercase(Locale.ROOT)
                    ?.takeIf { it.isNotEmpty() }

            when {
                role == ROLE_AUTHOR -> primaryAuthors.add(normalized)
                role == null -> unroledCreators.add(normalized)
                role in SECONDARY_CREATOR_ROLES -> secondaryCreators.add(normalized)
                else -> otherCreators.add(normalized)
            }
        }

        val chosen =
            when {
                primaryAuthors.isNotEmpty() -> primaryAuthors
                unroledCreators.isNotEmpty() -> unroledCreators
                otherCreators.isNotEmpty() -> otherCreators
                else -> secondaryCreators
            }
        return chosen.distinct().takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    /**
     * Extracts series/collection metadata from EPUB 3 `belongs-to-collection`
     * + `group-position` or legacy Calibre `calibre:series` + `calibre:series_index`.
     */
    private fun extractSeriesMetadata(
        document: Document,
        refinesMap: Map<String, Map<String, String>>,
    ): Pair<String?, String?> {
        var epub3Series: String? = null
        var epub3Index: String? = null
        var epub3IsExplicitSeries = false
        var calibreSeries: String? = null
        var calibreIndex: String? = null

        val allElements = document.getElementsByTagName("*")
        for (index in 0 until allElements.length) {
            val node = allElements.item(index)
            if (node !is Element || node.localTagName() != "meta") continue

            val property = node.getAttribute("property").trim().lowercase(Locale.ROOT)
            if (property == "belongs-to-collection") {
                val value = node.textContent?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val id = node.getAttribute("id").trim()
                val refines = refinesMap[id]
                val collectionType = refines?.get("collection-type")?.trim()?.lowercase(Locale.ROOT)
                val position = normalizeSeriesIndex(refines?.get("group-position"))
                val isSeries = collectionType == "series"
                if (epub3Series == null || (isSeries && !epub3IsExplicitSeries)) {
                    epub3Series = value
                    epub3Index = position
                    epub3IsExplicitSeries = isSeries
                }
            }

            val name = node.getAttribute("name").trim().lowercase(Locale.ROOT)
            if (name == "calibre:series" && calibreSeries == null) {
                calibreSeries = node.getAttribute("content").trim().takeIf { it.isNotEmpty() }
            } else if (name == "calibre:series_index" && calibreIndex == null) {
                calibreIndex = normalizeSeriesIndex(node.getAttribute("content"))
            }
        }

        return if (epub3Series != null) {
            epub3Series to epub3Index
        } else {
            calibreSeries to calibreIndex
        }
    }

    /**
     * Extracts ISBN-13 from `<dc:identifier>` elements, prioritizing elements
     * explicitly marked with `opf:scheme="ISBN"`, `urn:isbn:`, or an ISBN id.
     */
    private fun extractIsbnFromPackage(document: Document): String? {
        val prioritized = mutableListOf<String>()
        val fallback = mutableListOf<String>()
        val allElements = document.getElementsByTagName("*")
        for (index in 0 until allElements.length) {
            val node = allElements.item(index)
            if (node !is Element || node.localTagName() != "identifier") continue
            val value = node.textContent?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val scheme = attributeByLocalName(node, "scheme")?.trim().orEmpty()
            val id = node.getAttribute("id").trim()
            val isExplicitIsbn =
                scheme.equals("isbn", ignoreCase = true) ||
                    id.contains("isbn", ignoreCase = true) ||
                    value.contains("isbn", ignoreCase = true)
            if (isExplicitIsbn) {
                prioritized.add(value)
            } else {
                fallback.add(value)
            }
        }
        return IsbnExtractor.extractFromIdentifiers(prioritized + fallback)
    }

    /**
     * First-pages ISBN fallback: scans up to the first 3 spine chapters
     * (capped at [IsbnExtractor.DEFAULT_SCAN_CHAR_LIMIT] chars of stripped text).
     */
    private fun extractIsbnFromFirstChapters(
        zipBytes: ByteArray,
        rootFilePath: String,
        spineItemRefs: List<String>,
        manifestById: Map<String, String>,
    ): String? {
        if (spineItemRefs.isEmpty()) return null
        val textBuffer = StringBuilder()
        for (idref in spineItemRefs.take(FIRST_PAGES_CHAPTER_SCAN_LIMIT)) {
            if (textBuffer.length >= IsbnExtractor.DEFAULT_SCAN_CHAR_LIMIT) break
            val href = manifestById[idref] ?: continue
            val resolvedPath = resolvePath(rootFilePath, href)
            val entryBytes = readZipEntryBytes(zipBytes, resolvedPath) ?: continue
            val plainText = Jsoup.parse(String(entryBytes, Charsets.UTF_8)).text()
            if (plainText.isNotBlank()) {
                if (textBuffer.isNotEmpty()) textBuffer.append('\n')
                textBuffer.append(plainText)
            }
        }
        return IsbnExtractor.extractFromText(textBuffer.toString())
    }

    private fun buildTagsWithSeries(
        subjects: List<String>,
        series: String?,
        seriesIndex: String?,
    ): List<String> {
        val cleanSeries = series?.replace(",", "")?.trim()?.takeIf { it.isNotEmpty() } ?: return subjects
        val seriesTag = if (seriesIndex != null) "$cleanSeries #$seriesIndex" else cleanSeries
        return (subjects + seriesTag).distinct()
    }

    private fun attributeByLocalName(
        element: Element,
        attrLocalName: String,
    ): String? {
        val attrs = element.attributes
        for (i in 0 until attrs.length) {
            val attr = attrs.item(i)
            val local = attr.localName ?: attr.nodeName.substringAfter(':', attr.nodeName)
            if (local.equals(attrLocalName, ignoreCase = true)) {
                return attr.nodeValue?.trim()?.takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    /**
     * Desktop's cover heuristic: prefer an image whose name hints at a cover
     * (`cover`/`portada`/`cubierta`), else the FIRST image in the manifest.
     * Returns null when the book ships no image at all — a cover-less book must
     * stay blank rather than be given an arbitrary image.
     */
    private fun heuristicCoverHref(imageHrefs: List<String>): String? {
        val named =
            imageHrefs.firstOrNull { href ->
                val lower = href.lowercase()
                lower.contains("cover") || lower.contains("portada") || lower.contains("cubierta")
            }
        return named ?: imageHrefs.firstOrNull()
    }

    private fun String.splitWhitespace(): List<String> = trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun readZipEntryBytes(
        zipBytes: ByteArray,
        entryPath: String,
    ): ByteArray? {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                if (entry.name == entryPath) {
                    return zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return null
    }

    private fun resolvePath(
        basePath: String,
        relativePath: String,
    ): String {
        if (!relativePath.contains("../")) {
            val baseDir = basePath.substringBeforeLast('/', "")
            return if (baseDir.isBlank()) relativePath else "$baseDir/$relativePath"
        }

        val baseParts =
            basePath
                .substringBeforeLast('/', "")
                .split('/')
                .filter { it.isNotBlank() }
                .toMutableList()
        val relativeParts = relativePath.split('/').filter { it.isNotBlank() }

        relativeParts.forEach { part ->
            when (part) {
                "." -> Unit
                ".." -> if (baseParts.isNotEmpty()) baseParts.removeAt(baseParts.lastIndex)
                else -> baseParts.add(part)
            }
        }

        return baseParts.joinToString("/")
    }

    private fun parseXml(bytes: ByteArray): Document {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                // setFeature may throw on Android depending on the XML parser implementation
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    private fun firstElementTextByLocalName(
        document: Document,
        localName: String,
    ): String? {
        val allElements = document.getElementsByTagName("*")
        for (index in 0 until allElements.length) {
            val node = allElements.item(index)
            if (node is Element && node.localTagName() == localName) {
                val value = node.textContent?.trim()
                if (!value.isNullOrBlank()) {
                    return value
                }
            }
        }
        return null
    }

    private fun allElementsTextByLocalName(
        document: Document,
        localName: String,
    ): List<String> {
        val allElements = document.getElementsByTagName("*")
        val values = mutableListOf<String>()
        for (index in 0 until allElements.length) {
            val node = allElements.item(index)
            if (node is Element && node.localTagName() == localName) {
                val value = node.textContent?.trim()
                if (!value.isNullOrBlank()) {
                    values.add(value)
                }
            }
        }
        return values
    }

    private fun Node.localTagName(): String = localName ?: nodeName.substringAfter(':', nodeName)

    private data class ParsedPackageDocument(
        val title: String?,
        val author: String?,
        val description: String? = null,
        val language: String? = null,
        val publisher: String? = null,
        val subjects: List<String> = emptyList(),
        val publishedDate: String? = null,
        val isbn13: String? = null,
        val series: String? = null,
        val seriesIndex: String? = null,
        val coverHref: String?,
        val isGeneratedCover: Boolean = false,
        val spineItemCount: Int = 0,
        val spineItemRefs: List<String> = emptyList(),
        val manifestById: Map<String, String> = emptyMap(),
    )

    /**
     * Estimates page count for an EPUB by summing raw byte size of each
     * spine-referenced manifest entry, then applying:
     * ~5 chars/word, ~250 words/page.
     */
    private fun estimatePages(
        zipBytes: ByteArray,
        rootFilePath: String,
        spineItemRefs: List<String>,
        manifestById: Map<String, String>,
    ): Int? {
        if (spineItemRefs.isEmpty()) return null
        var totalChars = 0
        for (idref in spineItemRefs) {
            val href = manifestById[idref] ?: continue
            val resolvedPath = resolvePath(rootFilePath, href)
            val entryBytes = readZipEntryBytes(zipBytes, resolvedPath) ?: continue
            totalChars += entryBytes.size
        }
        if (totalChars == 0) return null
        val estimatedWords = totalChars / AVG_BYTES_PER_WORD
        val estimatedPages = estimatedWords / WORDS_PER_PAGE
        return estimatedPages.coerceAtLeast(1)
    }

    private companion object {
        const val CONTAINER_XML_PATH = "META-INF/container.xml"
        const val AVG_BYTES_PER_WORD = 5
        const val WORDS_PER_PAGE = 250
        const val FIRST_PAGES_CHAPTER_SCAN_LIMIT = 3
        const val ROLE_AUTHOR = "aut"
        val SECONDARY_CREATOR_ROLES = setOf("trl", "ill", "edt", "pbl", "bkd", "cov", "mrk", "prt", "ths")
    }
}
