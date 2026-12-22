package com.nexo.data.pdf

import com.nexo.data.metadata.IsbnExtractor
import com.nexo.data.metadata.MetadataSanitizer
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

internal data class ExtractedPdfMetadata(
    val title: String? = null,
    val author: String? = null,
    val description: String? = null,
    val language: String? = null,
    val tags: List<String> = emptyList(),
    val isbn13: String? = null,
)

/**
 * Extracts embedded XMP (`<x:xmpmeta>...</x:xmpmeta>`) and legacy PDF `/Info`
 * dictionary metadata directly from PDF bytes, applying [MetadataSanitizer]
 * anti-junk filtering and [IsbnExtractor] checksum validation.
 */
internal object PdfXmpMetadataExtractor {
    private const val HEAD_SCAN_BYTES = 512 * 1024
    private const val TAIL_SCAN_BYTES = 128 * 1024
    private const val MAX_FULL_READ_BYTES = HEAD_SCAN_BYTES + TAIL_SCAN_BYTES
    private const val UTF16BE_BOM_0 = 0xFE.toByte()
    private const val UTF16BE_BOM_1 = 0xFF.toByte()
    private const val HEX_RADIX = 16

    private val XMP_START_MARKERS = listOf("<x:xmpmeta", "<rdf:RDF")
    private val XMP_END_MARKERS = listOf("</x:xmpmeta>", "</rdf:RDF>")

    fun extract(file: File): ExtractedPdfMetadata =
        runCatching {
            val bytes = readScanSlice(file)
            extract(bytes)
        }.getOrDefault(ExtractedPdfMetadata())

    fun extract(pdfBytes: ByteArray): ExtractedPdfMetadata {
        if (pdfBytes.isEmpty()) return ExtractedPdfMetadata()

        val xmp = extractXmpMetadata(pdfBytes)
        val info = extractInfoDictMetadata(pdfBytes)

        val cleanTitle =
            xmp.title?.trim()?.takeIf { !MetadataSanitizer.isJunkTitle(it) }
                ?: info.title?.trim()?.takeIf { !MetadataSanitizer.isJunkTitle(it) }

        val cleanAuthor =
            MetadataSanitizer.normalizeAuthor(xmp.author)
                ?: MetadataSanitizer.normalizeAuthor(info.author)

        val cleanDescription =
            MetadataSanitizer.cleanDescription(xmp.description)
                ?: MetadataSanitizer.cleanDescription(info.description)

        val language = xmp.language?.trim()?.takeIf { it.isNotEmpty() }

        val tags =
            (xmp.tags + info.tags)
                .map { it.replace(",", "").trim() }
                .filter { it.isNotEmpty() }
                .distinct()

        val isbn13 =
            xmp.isbn13
                ?: info.isbn13
                ?: IsbnExtractor.extractFromText(cleanDescription)

        return ExtractedPdfMetadata(
            title = cleanTitle,
            author = cleanAuthor,
            description = cleanDescription,
            language = language,
            tags = tags,
            isbn13 = isbn13,
        )
    }

    private fun readScanSlice(file: File): ByteArray {
        val length = file.length()
        if (length <= 0L) return ByteArray(0)
        if (length <= MAX_FULL_READ_BYTES) {
            return file.readBytes()
        }
        val head = ByteArray(HEAD_SCAN_BYTES)
        val tail = ByteArray(TAIL_SCAN_BYTES)
        RandomAccessFile(file, "r").use { raf ->
            raf.readFully(head)
            raf.seek(length - TAIL_SCAN_BYTES)
            raf.readFully(tail)
        }
        return head + tail
    }

    private fun extractXmpMetadata(pdfBytes: ByteArray): ExtractedPdfMetadata {
        val xmpBytes = locateXmpPacketBytes(pdfBytes) ?: return ExtractedPdfMetadata()
        val document = runCatching { parseXml(xmpBytes) }.getOrNull() ?: return ExtractedPdfMetadata()

        val title = firstRdfValue(document, "title")
        val author = firstRdfValue(document, "creator")
        val description = firstRdfValue(document, "description")
        val language = firstRdfValue(document, "language")
        val subjects = allRdfValues(document, "subject")

        val isbnCandidates = mutableListOf<String>()
        isbnCandidates.addAll(allRdfValues(document, "isbn"))
        isbnCandidates.addAll(allRdfValues(document, "identifier"))
        isbnCandidates.addAll(allAttributeValues(document, "isbn"))
        val isbn13 = IsbnExtractor.extractFromIdentifiers(isbnCandidates)

        return ExtractedPdfMetadata(
            title = title,
            author = author,
            description = description,
            language = language,
            tags = subjects,
            isbn13 = isbn13,
        )
    }

    private fun locateXmpPacketBytes(pdfBytes: ByteArray): ByteArray? {
        val latin1 = String(pdfBytes, Charsets.ISO_8859_1)
        for (i in XMP_START_MARKERS.indices) {
            val startIdx = latin1.indexOf(XMP_START_MARKERS[i])
            if (startIdx < 0) continue
            val endTag = XMP_END_MARKERS[i]
            val endIdx = latin1.indexOf(endTag, startIndex = startIdx)
            if (endIdx < 0) continue
            val endExclusive = endIdx + endTag.length
            return pdfBytes.copyOfRange(startIdx, endExclusive)
        }
        return null
    }

    private fun extractInfoDictMetadata(pdfBytes: ByteArray): ExtractedPdfMetadata {
        val latin1 = String(pdfBytes, Charsets.ISO_8859_1)
        val title = extractPdfDictString(latin1, "/Title")
        val author = extractPdfDictString(latin1, "/Author")
        val subject = extractPdfDictString(latin1, "/Subject")
        val keywords = extractPdfDictString(latin1, "/Keywords")

        val tags =
            keywords
                ?.split(',', ';')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()

        val isbn13 =
            IsbnExtractor.extractFromText(subject)
                ?: IsbnExtractor.extractFromText(keywords)

        return ExtractedPdfMetadata(
            title = title,
            author = author,
            description = subject,
            tags = tags,
            isbn13 = isbn13,
        )
    }

    private fun extractPdfDictString(
        latin1: String,
        key: String,
    ): String? {
        var searchFrom = 0
        while (searchFrom < latin1.length) {
            val keyIndex = latin1.indexOf(key, startIndex = searchFrom)
            if (keyIndex < 0) return null
            var pos = keyIndex + key.length
            // Ensure key is not a prefix of another PDF name (e.g. /TitleFoo)
            if (pos < latin1.length && latin1[pos].isLetterOrDigit()) {
                searchFrom = pos
                continue
            }
            while (pos < latin1.length && latin1[pos].isWhitespace()) pos++
            if (pos >= latin1.length) return null

            val parsed =
                when (latin1[pos]) {
                    '(' -> parsePdfLiteralString(latin1, pos + 1)
                    '<' -> if (pos + 1 < latin1.length && latin1[pos + 1] != '<') parsePdfHexString(latin1, pos + 1) else null
                    else -> null
                }
            if (!parsed.isNullOrBlank()) return parsed.trim()
            searchFrom = pos + 1
        }
        return null
    }

    private fun parsePdfLiteralString(
        latin1: String,
        startPos: Int,
    ): String? {
        val out = ArrayList<Byte>()
        var depth = 1
        var i = startPos
        while (i < latin1.length && depth > 0) {
            val ch = latin1[i]
            when (ch) {
                '\\' -> {
                    i++
                    if (i < latin1.length) {
                        val escaped =
                            when (val next = latin1[i]) {
                                'n' -> '\n'.code.toByte()
                                'r' -> '\r'.code.toByte()
                                't' -> '\t'.code.toByte()
                                '(', ')', '\\' -> next.code.toByte()
                                else -> next.code.toByte()
                            }
                        out.add(escaped)
                    }
                }
                '(' -> {
                    depth++
                    out.add('('.code.toByte())
                }
                ')' -> {
                    depth--
                    if (depth > 0) out.add(')'.code.toByte())
                }
                else -> out.add(ch.code.toByte())
            }
            i++
        }
        return decodePdfStringBytes(out.toByteArray())
    }

    private fun parsePdfHexString(
        latin1: String,
        startPos: Int,
    ): String? {
        val endPos = latin1.indexOf('>', startIndex = startPos)
        if (endPos < 0) return null
        val hex = latin1.substring(startPos, endPos).filter { !it.isWhitespace() }
        if (hex.isEmpty() || hex.length % 2 != 0) return null
        val bytes =
            runCatching {
                ByteArray(hex.length / 2) { idx ->
                    hex.substring(idx * 2, idx * 2 + 2).toInt(HEX_RADIX).toByte()
                }
            }.getOrNull() ?: return null
        return decodePdfStringBytes(bytes)
    }

    private fun decodePdfStringBytes(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        val decoded =
            if (bytes.size >= 2 && bytes[0] == UTF16BE_BOM_0 && bytes[1] == UTF16BE_BOM_1) {
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            } else {
                String(bytes, Charsets.UTF_8)
            }
        return decoded.trim().takeIf { it.isNotEmpty() }
    }

    private fun parseXml(bytes: ByteArray): Document {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    private fun firstRdfValue(
        document: Document,
        localName: String,
    ): String? = allRdfValues(document, localName).firstOrNull()

    private fun allRdfValues(
        document: Document,
        localName: String,
    ): List<String> {
        val values = mutableListOf<String>()
        val allElements = document.getElementsByTagName("*")
        for (index in 0 until allElements.length) {
            val node = allElements.item(index)
            if (node !is Element) continue
            if (node.prefix.equals("rdf", ignoreCase = true)) continue
            if (node.localTagName() != localName) continue

            val liValues = collectRdfListItems(node)
            if (liValues.isNotEmpty()) {
                values.addAll(liValues)
            } else {
                node.textContent
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(values::add)
            }
        }
        return values
    }

    private fun collectRdfListItems(element: Element): List<String> {
        val items = mutableListOf<String>()
        val descendants = element.getElementsByTagName("*")
        for (i in 0 until descendants.length) {
            val child = descendants.item(i)
            if (child is Element && child.localTagName().equals("li", ignoreCase = true)) {
                child.textContent
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(items::add)
            }
        }
        return items
    }

    private fun allAttributeValues(
        document: Document,
        attrLocalName: String,
    ): List<String> {
        val values = mutableListOf<String>()
        val allElements = document.getElementsByTagName("*")
        for (index in 0 until allElements.length) {
            val node = allElements.item(index) as? Element ?: continue
            val attrs = node.attributes
            for (attrIdx in 0 until attrs.length) {
                val attr = attrs.item(attrIdx)
                val local = attr.localName ?: attr.nodeName.substringAfter(':', attr.nodeName)
                if (local.equals(attrLocalName, ignoreCase = true)) {
                    attr.nodeValue
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let(values::add)
                }
            }
        }
        return values
    }

    private fun Node.localTagName(): String = localName ?: nodeName.substringAfter(':', nodeName)
}
