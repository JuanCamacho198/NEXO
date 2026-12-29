package com.nexo.data.epub

import com.nexo.data.metadata.IsbnExtractor
import com.nexo.data.metadata.MetadataSanitizer
import com.nexo.domain.model.DrmProtectedBookException
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Locale

/**
 * Pure-Kotlin parser and converter for DRM-free MOBI, AZW3/KF8, and PalmDOC
 * (`.prc`) ebooks into [PackagedDocument] structures for canonical EPUB 3
 * assembly.
 *
 * Supports uncompressed (`1`), PalmDOC LZ77 (`2`), and HuffCDIC (`17480`)
 * text compression, MOBI/EXTH metadata headers, combo MOBI6+KF8 containers,
 * embedded image resources (`recindex` and `kindle:embed:`), and chapter
 * splitting on `<mbp:pagebreak/>`. Any file with `encryption_type != 0` in
 * either the primary or KF8 header is rejected with [DrmProtectedBookException].
 */
internal object MobiConverter {
    private const val COMPRESSION_NONE = 1
    private const val COMPRESSION_PALMDOC = 2
    private const val COMPRESSION_HUFFCDIC = 17480
    private const val ENCODING_UTF8 = 65001
    private const val ENCODING_CP1252 = 1252
    private const val NO_INDEX = 0xFFFFFFFFL
    private const val MAX_DECOMPRESSED_BYTES = 100 * 1024 * 1024

    private val MBP_PAGEBREAK_REGEX =
        Regex("""<mbp:pagebreak\b[^>]*/?>(?:\s*</mbp:pagebreak>)?""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_HINT_REGEX =
        Regex("""<(?:html|body|p|div|h[1-6]|br|mbp:pagebreak|blockquote|span|table)\b""", RegexOption.IGNORE_CASE)
    private val KINDLE_EMBED_REGEX =
        Regex("""^kindle:embed:([0-9A-Za-z]+)""", RegexOption.IGNORE_CASE)
    private const val KINDLE_EMBED_RADIX = 32

    fun convert(
        input: ByteArray,
        fallbackTitle: String,
    ): PackagedDocument {
        val pdb = PalmDbContainer.parse(input)
        val primaryRecord = pdb.record(0)
        val primaryHeader = MobiHeaderInfo.parse(primaryRecord)
        if (primaryHeader.encryptionType != 0) {
            throw DrmProtectedBookException()
        }

        val kf8Boundary = primaryHeader.exth.kf8Boundary
        val kf8Header =
            if (kf8Boundary != null && kf8Boundary in 1 until pdb.recordCount) {
                val kf8Rec = pdb.record(kf8Boundary)
                val parsed = MobiHeaderInfo.parse(kf8Rec)
                if (parsed.encryptionType != 0) {
                    throw DrmProtectedBookException()
                }
                if (parsed.hasMobiMagic) parsed to kf8Boundary else null
            } else {
                null
            }

        val (activeHeader, baseRecordIndex) =
            if (kf8Header != null) {
                kf8Header.first to kf8Header.second
            } else {
                primaryHeader to 0
            }

        var usedHeader = activeHeader
        var usedBaseRecordIndex = baseRecordIndex
        val rawTextBytes =
            runCatching { decompressSection(pdb, activeHeader, baseRecordIndex) }
                .getOrElse { error ->
                    if (baseRecordIndex != 0 && error !is DrmProtectedBookException) {
                        usedHeader = primaryHeader
                        usedBaseRecordIndex = 0
                        decompressSection(pdb, primaryHeader, 0)
                    } else {
                        throw error
                    }
                }

        val fragOffsets =
            if (usedHeader.fileVersion >= KF8_FILE_VERSION) {
                usedHeader.fragIndex
                    ?.let { fragRel ->
                        MobiLinkResolver.parseKf8FragOffsets(pdb, usedBaseRecordIndex, fragRel)
                    }.orEmpty()
            } else {
                emptyList()
            }

        val charset = charsetForEncoding(usedHeader.textEncoding ?: primaryHeader.textEncoding)
        val decodedText = String(rawTextBytes, charset).replace("\u0000", "")

        val exth = mergeExth(primaryHeader.exth, activeHeader.exth)
        val title =
            listOfNotNull(
                exth.updatedTitle,
                activeHeader.fullName,
                primaryHeader.fullName,
                pdb.name.takeIf { it.isNotBlank() },
            ).firstOrNull { !MetadataSanitizer.isJunkTitle(it) }
                ?: fallbackTitle
        val author =
            exth.authors
                .distinct()
                .takeIf { it.isNotEmpty() }
                ?.joinToString(", ")
        val description = exth.description
        val isbn13 = exth.isbn?.let { IsbnExtractor.extractFromIdentifiers(listOf(it)) }
        val language = exth.language ?: primaryHeader.localeLanguage ?: activeHeader.localeLanguage
        val resolvedSeries =
            exth.series?.let { it to exth.seriesIndex }
                ?: MobiSeriesExtractor.extractFromHtmlHead(decodedText)
                ?: MobiSeriesExtractor.extractFromTitle(title)
        val series = resolvedSeries?.first
        val seriesIndex = resolvedSeries?.second

        val imageStore = MobiImageStore.build(pdb, primaryHeader, activeHeader, baseRecordIndex)
        val cover = resolveCover(imageStore, exth)

        if (!HTML_TAG_HINT_REGEX.containsMatchIn(decodedText)) {
            val txtDoc = TxtConverter.convert(decodedText, title)
            return txtDoc.copy(
                title = title,
                author = author ?: txtDoc.author,
                description = description ?: txtDoc.description,
                language = language ?: txtDoc.language,
                isbn13 = isbn13 ?: txtDoc.isbn13,
                series = series ?: txtDoc.series,
                seriesIndex = seriesIndex ?: txtDoc.seriesIndex,
                cover = cover ?: txtDoc.cover,
            )
        }

        val (chapters, tocEntries) = buildHtmlChapters(decodedText, title, imageStore, fragOffsets, charset)
        return PackagedDocument(
            title = title,
            author = author,
            language = language,
            description = description,
            isbn13 = isbn13,
            series = series,
            seriesIndex = seriesIndex,
            chapters = chapters,
            tocEntries = tocEntries,
            assets = imageStore.usedAssets(),
            cover = cover,
        )
    }

    private fun decompressSection(
        pdb: PalmDbContainer,
        header: MobiHeaderInfo,
        baseRecordIndex: Int,
    ): ByteArray {
        val huffDecoder =
            if (header.compression == COMPRESSION_HUFFCDIC) {
                HuffCdicDecoder.fromContainer(pdb, header, baseRecordIndex)
            } else {
                null
            }

        val out = ByteArrayOutputStream()
        val textRecCount = header.textRecordCount
        for (i in 1..textRecCount) {
            val recIndex = baseRecordIndex + i
            if (recIndex >= pdb.recordCount) break
            val rawRecord = pdb.record(recIndex)
            val trimmed = stripTrailingData(rawRecord, header.extraRecordDataFlags)
            val chunk =
                when (header.compression) {
                    COMPRESSION_NONE -> trimmed
                    COMPRESSION_PALMDOC -> PalmDocLz77.decompress(trimmed)
                    COMPRESSION_HUFFCDIC -> huffDecoder!!.decompress(trimmed)
                    else -> throw IllegalArgumentException("Unsupported MOBI compression: ${header.compression}")
                }
            if (out.size() + chunk.size > MAX_DECOMPRESSED_BYTES) {
                throw IllegalArgumentException("MOBI decompressed text exceeds 100 MB safety limit")
            }
            out.write(chunk)
        }

        val allBytes = out.toByteArray()
        val declaredLen = header.textLength
        val textBytes =
            if (declaredLen in 1L..allBytes.size.toLong()) {
                allBytes.copyOf(declaredLen.toInt())
            } else {
                allBytes
            }
        return sliceKf8FlowZero(pdb, header, baseRecordIndex, textBytes)
    }

    private fun sliceKf8FlowZero(
        pdb: PalmDbContainer,
        header: MobiHeaderInfo,
        baseRecordIndex: Int,
        decompressed: ByteArray,
    ): ByteArray {
        if (header.fileVersion < KF8_FILE_VERSION) return decompressed
        val fdstRel = header.fdstIndex ?: return decompressed
        val fdstRecord = resolveFdstRecord(pdb, baseRecordIndex, fdstRel) ?: return decompressed
        val (start, end) = parseFdstFlowZeroRange(fdstRecord) ?: return decompressed
        return if (start in 0 until end && end <= decompressed.size) {
            decompressed.copyOfRange(start, end)
        } else {
            decompressed
        }
    }

    private fun resolveFdstRecord(
        pdb: PalmDbContainer,
        baseRecordIndex: Int,
        fdstRel: Int,
    ): ByteArray? {
        val relativeIdx = baseRecordIndex + fdstRel
        if (relativeIdx in 0 until pdb.recordCount) {
            val rec = pdb.record(relativeIdx)
            if (isFdstRecord(rec)) return rec
        }
        if (baseRecordIndex != 0 && fdstRel in 0 until pdb.recordCount) {
            val rec = pdb.record(fdstRel)
            if (isFdstRecord(rec)) return rec
        }
        return null
    }

    private fun isFdstRecord(rec: ByteArray): Boolean =
        rec.size >= FDST_MIN_RECORD_SIZE &&
            String(rec, 0, FDST_MAGIC_LEN, Charsets.ISO_8859_1) == "FDST"

    internal fun parseFdstFlowZeroRange(rec: ByteArray): Pair<Int, Int>? {
        if (!isFdstRecord(rec)) return null
        val tableOffset = readUInt32BE(rec, FDST_TABLE_OFFSET_POS)
        val numFlows = readUInt32BE(rec, FDST_NUM_FLOWS_POS)
        val validTable =
            numFlows > 0L &&
                tableOffset >= FDST_HEADER_MIN_LEN &&
                tableOffset + FDST_ENTRY_SIZE <= rec.size.toLong()
        if (!validTable) return null
        val offsetInt = tableOffset.toInt()
        val start = readUInt32BE(rec, offsetInt)
        val end = readUInt32BE(rec, offsetInt + FDST_FLOW_END_OFFSET)
        return if (start <= Int.MAX_VALUE.toLong() && end <= Int.MAX_VALUE.toLong()) {
            start.toInt() to end.toInt()
        } else {
            null
        }
    }

    private fun stripTrailingData(
        record: ByteArray,
        extraFlags: Int,
    ): ByteArray {
        if (extraFlags == 0 || record.isEmpty()) return record
        var size = record.size
        var flags = extraFlags ushr 1
        while (flags != 0 && size > 0) {
            if ((flags and 1) != 0) {
                val trailingLen = readBackwardVarInt(record, size)
                if (trailingLen <= 0 || trailingLen > size) return record
                size -= trailingLen
            }
            flags = flags ushr 1
        }
        if ((extraFlags and 1) != 0 && size > 0) {
            val overlapLen = (record[size - 1].toInt() and 0x03) + 1
            if (overlapLen in 1..size) {
                size -= overlapLen
            }
        }
        return if (size == record.size) record else record.copyOf(size)
    }

    private fun readBackwardVarInt(
        data: ByteArray,
        endExclusive: Int,
    ): Int {
        var pos = endExclusive
        var bitPos = 0
        var result = 0
        while (pos > 0 && bitPos < VARINT_MAX_BITS) {
            val b = data[--pos].toInt() and BYTE_MASK
            result = result or ((b and VARINT_DATA_MASK) shl bitPos)
            bitPos += VARINT_SHIFT
            if ((b and VARINT_STOP_BIT) != 0) break
        }
        return result
    }

    private fun buildHtmlChapters(
        rawHtml: String,
        bookTitle: String,
        imageStore: MobiImageStore,
        fragOffsets: List<Int>,
        charset: Charset,
    ): Pair<List<PackagedChapter>, List<TocEntry>> {
        val prepared = MobiLinkResolver.prepareInternalLinks(rawHtml, fragOffsets, charset)
        val normalizedHtml = prepared.html.replace("\r\n", "\n").replace("\r", "\n")
        val innerHtml = MobiLinkResolver.stripMobiWrapperTags(normalizedHtml)

        val rawParts = MBP_PAGEBREAK_REGEX.split(innerHtml)
        val chapters = mutableListOf<PackagedChapter>()
        val tocEntries = mutableListOf<TocEntry>()

        for (part in rawParts) {
            val fragment = Jsoup.parseBodyFragment(part)
            val body = fragment.body()
            rewriteMobiImages(body, imageStore)
            val cleanedDoc = XhtmlSanitizer.parseCleanedBody(body.html())
            val cleanedBody = cleanedDoc.body()
            val hasText = cleanedBody.text().isNotBlank()
            val hasImage = cleanedBody.selectFirst("img[src]") != null
            if (!hasText && !hasImage) continue

            val fileName = chapterFileName(chapters.size)
            val sanitized =
                XhtmlSanitizer.indexHeadingsInBody(
                    body = cleanedBody,
                    chapterFileName = fileName,
                    linkFirstH1ToFile = true,
                )
            val chapterTitle =
                sanitized.firstH1
                    ?: sanitized.tocEntries.firstOrNull()?.title
                    ?: if (rawParts.size == 1) bookTitle else "Chapter ${chapters.size + 1}"

            chapters.add(PackagedChapter(fileName, chapterTitle, sanitized.bodyXhtml))
            if (sanitized.tocEntries.isNotEmpty()) {
                tocEntries.addAll(sanitized.tocEntries)
            } else {
                tocEntries.add(TocEntry(chapterTitle, fileName))
            }
        }

        if (chapters.isEmpty()) {
            val fileName = chapterFileName(0)
            chapters.add(PackagedChapter(fileName, bookTitle, "<p></p>"))
            tocEntries.add(TocEntry(bookTitle, fileName))
        } else {
            MobiLinkResolver.resolveCrossChapterLinks(chapters, prepared.aidAliases)
        }
        return chapters to tocEntries
    }

    private fun rewriteMobiImages(
        root: Element,
        imageStore: MobiImageStore,
    ) {
        for (img in root.select("img")) {
            val recIndex = img.attr("recindex").trim().toIntOrNull()
            val mediaRecIndex = img.attr("mediarecindex").trim().toIntOrNull()
            val src = img.attr("src").trim()
            val embedIndex = parseKindleEmbedIndex(src)

            val oneBasedIndex = recIndex ?: mediaRecIndex ?: embedIndex
            val asset = oneBasedIndex?.let { imageStore.resolveOneBasedImage(it) }
            if (asset != null) {
                img.attr("src", asset.href)
            } else if (src.startsWith("kindle:", ignoreCase = true)) {
                img.removeAttr("src")
            }
            img.removeAttr("recindex")
            img.removeAttr("mediarecindex")
            img.removeAttr("filepos")
        }
    }

    private fun parseKindleEmbedIndex(src: String): Int? {
        val match = KINDLE_EMBED_REGEX.find(src) ?: return null
        return match.groupValues[1].toIntOrNull(KINDLE_EMBED_RADIX)
    }

    private fun resolveCover(
        imageStore: MobiImageStore,
        exth: ExthMetadata,
    ): PackagedCover? {
        val coverOffset = exth.coverOffset?.takeIf { it != NO_INDEX }?.toInt()
        if (coverOffset != null) {
            imageStore.resolveCoverByOffset(coverOffset)?.let { return it }
        }
        val thumbOffset = exth.thumbOffset?.takeIf { it != NO_INDEX }?.toInt()
        if (thumbOffset != null) {
            imageStore.resolveCoverByOffset(thumbOffset)?.let { return it }
        }
        return null
    }

    private fun mergeExth(
        primary: ExthMetadata,
        secondary: ExthMetadata,
    ): ExthMetadata =
        ExthMetadata(
            authors = secondary.authors.ifEmpty { primary.authors },
            description = secondary.description ?: primary.description,
            isbn = secondary.isbn ?: primary.isbn,
            series = primary.series ?: secondary.series,
            seriesIndex = if (primary.series != null) primary.seriesIndex else secondary.seriesIndex,
            kf8Boundary = primary.kf8Boundary,
            coverOffset = secondary.coverOffset ?: primary.coverOffset,
            thumbOffset = secondary.thumbOffset ?: primary.thumbOffset,
            updatedTitle = secondary.updatedTitle ?: primary.updatedTitle,
            language = secondary.language ?: primary.language,
        )

    private fun charsetForEncoding(encoding: Int?): Charset =
        when (encoding) {
            ENCODING_UTF8 -> Charsets.UTF_8
            ENCODING_CP1252 -> runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
            else -> Charsets.UTF_8
        }

    private const val KF8_FILE_VERSION = 8
    private const val FDST_MIN_RECORD_SIZE = 20
    private const val FDST_MAGIC_LEN = 4
    private const val FDST_TABLE_OFFSET_POS = 4
    private const val FDST_NUM_FLOWS_POS = 8
    private const val FDST_HEADER_MIN_LEN = 12L
    private const val FDST_ENTRY_SIZE = 8L
    private const val FDST_FLOW_END_OFFSET = 4
    private const val BYTE_MASK = 0xFF
    private const val VARINT_DATA_MASK = 0x7F
    private const val VARINT_STOP_BIT = 0x80
    private const val VARINT_SHIFT = 7
    private const val VARINT_MAX_BITS = 28
}

internal class PalmDbContainer(
    val name: String,
    private val data: ByteArray,
    private val offsets: IntArray,
) {
    val recordCount: Int
        get() = offsets.size

    fun record(index: Int): ByteArray {
        require(index in offsets.indices) { "Record index out of bounds: $index" }
        val start = offsets[index]
        val end = if (index + 1 < offsets.size) offsets[index + 1] else data.size
        require(start in 0..end && end <= data.size) { "Corrupt PalmDB record offsets at index $index" }
        return data.copyOfRange(start, end)
    }

    companion object {
        private const val HEADER_SIZE = 78
        private const val NAME_SIZE = 32
        private const val TYPE_OFFSET = 60
        private const val CREATOR_OFFSET = 64
        private const val RECORD_COUNT_OFFSET = 76
        private const val RECORD_ENTRY_SIZE = 8

        fun parse(bytes: ByteArray): PalmDbContainer {
            if (bytes.size < HEADER_SIZE) {
                throw IllegalArgumentException("File too small to be a valid MOBI/PRC PalmDB container")
            }
            val type = String(bytes, TYPE_OFFSET, 4, Charsets.ISO_8859_1)
            val creator = String(bytes, CREATOR_OFFSET, 4, Charsets.ISO_8859_1)
            val validMagic = (type == "BOOK" && creator == "MOBI") || (type == "TEXt" && creator == "REAd")
            if (!validMagic) {
                throw IllegalArgumentException("Not a valid MOBI/AZW3/PRC file (type=$type, creator=$creator)")
            }

            val count = readUInt16BE(bytes, RECORD_COUNT_OFFSET)
            if (count <= 0 || HEADER_SIZE + count * RECORD_ENTRY_SIZE > bytes.size) {
                throw IllegalArgumentException("Invalid PalmDB record count: $count")
            }

            val offsets =
                IntArray(count) { i ->
                    val offset = readUInt32BE(bytes, HEADER_SIZE + i * RECORD_ENTRY_SIZE)
                    if (offset > bytes.size.toLong()) {
                        throw IllegalArgumentException("PalmDB record $i offset out of bounds")
                    }
                    offset.toInt()
                }

            val rawName = String(bytes, 0, NAME_SIZE, Charsets.ISO_8859_1)
            val cleanName = rawName.substringBefore('\u0000').replace('_', ' ').trim()
            return PalmDbContainer(name = cleanName, data = bytes, offsets = offsets)
        }
    }
}

private data class ExthMetadata(
    val authors: List<String> = emptyList(),
    val description: String? = null,
    val isbn: String? = null,
    val series: String? = null,
    val seriesIndex: String? = null,
    val kf8Boundary: Int? = null,
    val coverOffset: Long? = null,
    val thumbOffset: Long? = null,
    val updatedTitle: String? = null,
    val language: String? = null,
)

private data class MobiHeaderInfo(
    val compression: Int,
    val textLength: Long,
    val textRecordCount: Int,
    val encryptionType: Int,
    val hasMobiMagic: Boolean,
    val fileVersion: Int,
    val textEncoding: Int?,
    val fullName: String?,
    val localeLanguage: String?,
    val firstImageIndex: Long?,
    val huffRecordOffset: Long?,
    val huffRecordCount: Long?,
    val extraRecordDataFlags: Int,
    val fdstIndex: Int?,
    val fragIndex: Int?,
    val exth: ExthMetadata,
) {
    companion object {
        private const val PALMDOC_HEADER_SIZE = 16
        private const val MOBI_MAGIC_OFFSET = 16
        private const val MOBI_LENGTH_OFFSET = 20
        private const val ENCODING_OFFSET = 28
        private const val FILE_VERSION_OFFSET = 36
        private const val FULLNAME_OFFSET_FIELD = 84
        private const val FULLNAME_LENGTH_FIELD = 88
        private const val LOCALE_OFFSET = 92
        private const val FIRST_IMAGE_OFFSET = 108
        private const val HUFF_OFFSET_FIELD = 112
        private const val HUFF_COUNT_FIELD = 116
        private const val EXTH_FLAGS_OFFSET = 128
        private const val FDST_INDEX_OFFSET = 192
        private const val FDST_MIN_HEADER_LEN = 184
        private const val EXTRA_DATA_FLAGS_OFFSET = 240
        private const val EXTRA_DATA_MIN_HEADER_LEN = 228
        private const val FRAG_INDEX_OFFSET = 248
        private const val FRAG_MIN_HEADER_LEN = 236
        private const val KF8_FILE_VERSION = 8
        private const val EXTH_PRESENT_MASK = 0x40L
        private const val NO_INDEX = 0xFFFFFFFFL
        private const val TEXT_LENGTH_OFFSET = 4
        private const val TEXT_RECORD_COUNT_OFFSET = 8
        private const val ENCRYPTION_OFFSET = 12
        private const val MIN_MOBI_HEADER_BYTES = 24
        private const val MIN_EXTH_HEADER_BYTES = 12
        private const val EXTH_RECORD_HEADER_BYTES = 8
        private const val EXTH_AUTHOR = 100L
        private const val EXTH_DESCRIPTION = 103L
        private const val EXTH_ISBN = 104L
        private const val EXTH_SUBJECT = 105L
        private const val EXTH_KF8_BOUNDARY = 121L
        private const val EXTH_COVER_OFFSET = 201L
        private const val EXTH_THUMB_OFFSET = 202L
        private const val EXTH_UPDATED_TITLE = 503L
        private const val EXTH_LANGUAGE = 524L
        private const val LOCALE_PRIMARY_MASK = 0xFFL
        private const val ENCODING_CP1252 = 1252

        private val MOBI_LANGUAGE_MAP =
            mapOf(
                0x04 to "zh",
                0x07 to "de",
                0x09 to "en",
                0x0A to "es",
                0x0C to "fr",
                0x10 to "it",
                0x11 to "ja",
                0x12 to "ko",
                0x13 to "nl",
                0x15 to "pl",
                0x16 to "pt",
                0x19 to "ru",
            )

        fun parse(record: ByteArray): MobiHeaderInfo {
            if (record.size < PALMDOC_HEADER_SIZE) {
                throw IllegalArgumentException("Record 0 too short for PalmDOC header")
            }
            val compression = readUInt16BE(record, 0)
            val textLength = readUInt32BE(record, TEXT_LENGTH_OFFSET)
            val textRecordCount = readUInt16BE(record, TEXT_RECORD_COUNT_OFFSET)
            val encryptionType = readUInt16BE(record, ENCRYPTION_OFFSET)

            val hasMobi =
                record.size >= MIN_MOBI_HEADER_BYTES &&
                    String(record, MOBI_MAGIC_OFFSET, 4, Charsets.ISO_8859_1) == "MOBI"
            if (!hasMobi) {
                return MobiHeaderInfo(
                    compression = compression,
                    textLength = textLength,
                    textRecordCount = textRecordCount,
                    encryptionType = encryptionType,
                    hasMobiMagic = false,
                    fileVersion = 0,
                    textEncoding = null,
                    fullName = null,
                    localeLanguage = null,
                    firstImageIndex = null,
                    huffRecordOffset = null,
                    huffRecordCount = null,
                    extraRecordDataFlags = 0,
                    fdstIndex = null,
                    fragIndex = null,
                    exth = ExthMetadata(),
                )
            }

            val mobiHeaderLen = readUInt32BE(record, MOBI_LENGTH_OFFSET).toInt()
            val encoding = readOptUInt32(record, ENCODING_OFFSET)?.toInt()
            val fileVersion = readOptUInt32(record, FILE_VERSION_OFFSET)?.toInt() ?: 0
            val charset =
                if (encoding == ENCODING_CP1252) {
                    runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
                } else {
                    Charsets.UTF_8
                }

            val fullName = readFullName(record, charset)
            val localeCode = readOptUInt32(record, LOCALE_OFFSET)?.let { (it and LOCALE_PRIMARY_MASK).toInt() }
            val localeLanguage = localeCode?.let { MOBI_LANGUAGE_MAP[it] }
            val firstImageIndex = readOptUInt32(record, FIRST_IMAGE_OFFSET)?.takeIf { it != NO_INDEX }
            val huffOffset = readOptUInt32(record, HUFF_OFFSET_FIELD)?.takeIf { it != NO_INDEX }
            val huffCount = readOptUInt32(record, HUFF_COUNT_FIELD)?.takeIf { it != NO_INDEX }
            val extraFlags =
                if (mobiHeaderLen >= EXTRA_DATA_MIN_HEADER_LEN && record.size >= EXTRA_DATA_FLAGS_OFFSET + 4) {
                    readUInt32BE(record, EXTRA_DATA_FLAGS_OFFSET).toInt()
                } else {
                    0
                }
            val fdstIndex =
                if (fileVersion >= KF8_FILE_VERSION &&
                    mobiHeaderLen >= FDST_MIN_HEADER_LEN &&
                    record.size >= FDST_INDEX_OFFSET + 4
                ) {
                    readUInt32BE(record, FDST_INDEX_OFFSET)
                        .takeIf { it != NO_INDEX && it > 0L }
                        ?.toInt()
                } else {
                    null
                }
            val fragIndex =
                if (fileVersion >= KF8_FILE_VERSION &&
                    mobiHeaderLen >= FRAG_MIN_HEADER_LEN &&
                    record.size >= FRAG_INDEX_OFFSET + 4
                ) {
                    readUInt32BE(record, FRAG_INDEX_OFFSET)
                        .takeIf { it != NO_INDEX && it > 0L }
                        ?.toInt()
                } else {
                    null
                }
            val exthFlags = readOptUInt32(record, EXTH_FLAGS_OFFSET) ?: 0L
            val exth =
                if ((exthFlags and EXTH_PRESENT_MASK) != 0L) {
                    parseExth(record, MOBI_MAGIC_OFFSET + mobiHeaderLen, charset)
                } else {
                    ExthMetadata()
                }

            return MobiHeaderInfo(
                compression = compression,
                textLength = textLength,
                textRecordCount = textRecordCount,
                encryptionType = encryptionType,
                hasMobiMagic = true,
                fileVersion = fileVersion,
                textEncoding = encoding,
                fullName = fullName,
                localeLanguage = localeLanguage,
                firstImageIndex = firstImageIndex,
                huffRecordOffset = huffOffset,
                huffRecordCount = huffCount,
                extraRecordDataFlags = extraFlags,
                fdstIndex = fdstIndex,
                fragIndex = fragIndex,
                exth = exth,
            )
        }

        private fun readFullName(
            record: ByteArray,
            charset: Charset,
        ): String? {
            val offset = readOptUInt32(record, FULLNAME_OFFSET_FIELD)?.toInt() ?: return null
            val length = readOptUInt32(record, FULLNAME_LENGTH_FIELD)?.toInt() ?: return null
            if (offset <= 0 || length <= 0 || offset + length > record.size) return null
            return String(record, offset, length, charset).trim().takeIf { it.isNotEmpty() }
        }

        private fun parseExth(
            record: ByteArray,
            startOffset: Int,
            charset: Charset,
        ): ExthMetadata {
            if (startOffset < 0 || startOffset + MIN_EXTH_HEADER_BYTES > record.size) return ExthMetadata()
            if (String(record, startOffset, 4, Charsets.ISO_8859_1) != "EXTH") return ExthMetadata()

            val recCount = readUInt32BE(record, startOffset + 8).toInt()
            var pos = startOffset + MIN_EXTH_HEADER_BYTES
            val authors = mutableListOf<String>()
            var description: String? = null
            var isbn: String? = null
            var series: String? = null
            var seriesIndex: String? = null
            var kf8Boundary: Int? = null
            var coverOffset: Long? = null
            var thumbOffset: Long? = null
            var updatedTitle: String? = null
            var language: String? = null

            for (i in 0 until recCount) {
                if (pos + EXTH_RECORD_HEADER_BYTES > record.size) break
                val type = readUInt32BE(record, pos)
                val length = readUInt32BE(record, pos + 4).toInt()
                if (length < EXTH_RECORD_HEADER_BYTES || pos + length > record.size) break
                val dataStart = pos + EXTH_RECORD_HEADER_BYTES
                val dataLen = length - EXTH_RECORD_HEADER_BYTES
                when (type) {
                    EXTH_AUTHOR -> readExthString(record, dataStart, dataLen, charset)?.let(authors::add)
                    EXTH_DESCRIPTION -> if (description == null) description = readExthString(record, dataStart, dataLen, charset)
                    EXTH_ISBN -> if (isbn == null) isbn = readExthString(record, dataStart, dataLen, charset)
                    EXTH_SUBJECT ->
                        if (series == null) {
                            readExthString(record, dataStart, dataLen, charset)
                                ?.let(MobiSeriesExtractor::parseExplicitSeriesTag)
                                ?.let { (name, idx) ->
                                    series = name
                                    seriesIndex = idx
                                }
                        }
                    EXTH_KF8_BOUNDARY -> if (dataLen >= 4) kf8Boundary = readUInt32BE(record, dataStart).takeIf { it != NO_INDEX }?.toInt()
                    EXTH_COVER_OFFSET -> if (dataLen >= 4) coverOffset = readUInt32BE(record, dataStart)
                    EXTH_THUMB_OFFSET -> if (dataLen >= 4) thumbOffset = readUInt32BE(record, dataStart)
                    EXTH_UPDATED_TITLE -> updatedTitle = readExthString(record, dataStart, dataLen, charset)
                    EXTH_LANGUAGE -> if (language == null) language = readExthString(record, dataStart, dataLen, charset)
                }
                pos += length
            }

            return ExthMetadata(
                authors = authors,
                description = description,
                isbn = isbn,
                series = series,
                seriesIndex = seriesIndex,
                kf8Boundary = kf8Boundary,
                coverOffset = coverOffset,
                thumbOffset = thumbOffset,
                updatedTitle = updatedTitle,
                language = language,
            )
        }

        private fun readExthString(
            record: ByteArray,
            offset: Int,
            length: Int,
            charset: Charset,
        ): String? =
            if (length <= 0) {
                null
            } else {
                String(record, offset, length, charset).replace("\u0000", "").trim().takeIf { it.isNotEmpty() }
            }

        private fun readOptUInt32(
            record: ByteArray,
            offset: Int,
        ): Long? = if (offset + 4 <= record.size) readUInt32BE(record, offset) else null
    }
}

private object PalmDocLz77 {
    private const val BYTE_MASK = 0xFF
    private const val LITERAL_COPY_MAX = 0x08
    private const val ASCII_MAX = 0x7F
    private const val LZ_PAIR_MAX = 0xBF
    private const val LZ_PAIR_MASK = 0x3FFF
    private const val LZ_LENGTH_MASK = 0x07
    private const val LZ_LENGTH_MIN = 3
    private const val SPACE_BYTE = 0x20
    private const val SPACE_CHAR_XOR = 0x80

    fun decompress(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(input.size * 2)
        var i = 0
        while (i < input.size) {
            val b = input[i++].toInt() and BYTE_MASK
            when {
                b == 0 -> out.write(0)
                b in 1..LITERAL_COPY_MAX -> {
                    val count = minOf(b, input.size - i)
                    out.write(input, i, count)
                    i += count
                }
                b <= ASCII_MAX -> out.write(b)
                b <= LZ_PAIR_MAX -> {
                    if (i >= input.size) break
                    val b2 = input[i++].toInt() and BYTE_MASK
                    val pair = ((b shl 8) or b2) and LZ_PAIR_MASK
                    val distance = pair ushr 3
                    val length = (pair and LZ_LENGTH_MASK) + LZ_LENGTH_MIN
                    val current = out.toByteArray()
                    if (distance in 1..current.size) {
                        var readPos = current.size - distance
                        val appended = ByteArray(length)
                        for (k in 0 until length) {
                            val srcByte =
                                if (readPos < current.size) {
                                    current[readPos]
                                } else {
                                    appended[readPos - current.size]
                                }
                            appended[k] = srcByte
                            readPos++
                        }
                        out.write(appended)
                    }
                }
                else -> {
                    out.write(SPACE_BYTE)
                    out.write(b xor SPACE_CHAR_XOR)
                }
            }
        }
        return out.toByteArray()
    }
}

private class HuffCdicDecoder(
    private val dict1CodeLen: IntArray,
    private val dict1Term: BooleanArray,
    private val dict1MaxCode: LongArray,
    private val minCodes: LongArray,
    private val maxCodes: LongArray,
    private val cdicRecords: List<ByteArray>,
    private val cdicHeaderLens: IntArray,
    private val codeBits: Int,
) {
    private val unpackedCache = HashMap<Int, ByteArray>()

    fun decompress(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size * 2)
        unpackInto(data, out, depth = 0)
        return out.toByteArray()
    }

    private fun unpackInto(
        data: ByteArray,
        out: ByteArrayOutputStream,
        depth: Int,
    ) {
        if (depth > MAX_RECURSION_DEPTH) {
            throw IllegalArgumentException("HuffCDIC recursion depth exceeded")
        }
        val totalBits = data.size * 8
        var bitPos = 0
        while (bitPos < totalBits) {
            val code = peek32(data, bitPos)
            val t1Idx = (code ushr TOP_BYTE_SHIFT).toInt()
            var codeLen = dict1CodeLen[t1Idx]
            var maxCode = dict1MaxCode[t1Idx]
            if (!dict1Term[t1Idx]) {
                while (codeLen < MAX_CODE_BITS && code < minCodes[codeLen]) {
                    codeLen++
                }
                maxCode = maxCodes[codeLen]
            }
            if (codeLen <= 0 || bitPos + codeLen > totalBits) break
            bitPos += codeLen
            val r = ((maxCode - code) ushr (MAX_CODE_BITS - codeLen)).toInt()
            writePhrase(r, out, depth)
        }
    }

    private fun writePhrase(
        phraseIndex: Int,
        out: ByteArrayOutputStream,
        depth: Int,
    ) {
        unpackedCache[phraseIndex]?.let { cached ->
            out.write(cached)
            return
        }
        val dictIdx = phraseIndex ushr codeBits
        if (dictIdx !in cdicRecords.indices) return
        val record = cdicRecords[dictIdx]
        val headerLen = cdicHeaderLens[dictIdx]
        val entryIdx = phraseIndex and ((1 shl codeBits) - 1)
        val offsetPos = headerLen + entryIdx * 2
        if (offsetPos + 2 > record.size) return
        val entryOffset = readUInt16BE(record, offsetPos)
        val phrasePos = headerLen + entryOffset
        if (phrasePos + 2 > record.size) return
        val blen = readUInt16BE(record, phrasePos)
        val sliceLen = blen and PHRASE_LEN_MASK
        val isTerminal = (blen and PHRASE_FLAG_MASK) != 0
        val sliceStart = phrasePos + 2
        if (sliceStart + sliceLen > record.size) return
        val slice = record.copyOfRange(sliceStart, sliceStart + sliceLen)
        if (isTerminal) {
            unpackedCache[phraseIndex] = slice
            out.write(slice)
        } else {
            val nested = ByteArrayOutputStream(slice.size * 2)
            unpackInto(slice, nested, depth + 1)
            val resolved = nested.toByteArray()
            unpackedCache[phraseIndex] = resolved
            out.write(resolved)
        }
    }

    private fun peek32(
        data: ByteArray,
        bitPos: Int,
    ): Long {
        val byteIdx = bitPos ushr 3
        val bitOff = bitPos and 7
        var acc = 0L
        for (i in 0..4) {
            val b = if (byteIdx + i < data.size) (data[byteIdx + i].toInt() and BYTE_MASK).toLong() else 0L
            acc = (acc shl 8) or b
        }
        return (acc ushr (8 - bitOff)) and UINT32_MASK
    }

    companion object {
        private const val DICT1_ENTRIES = 256
        private const val DICT2_CODE_LENGTHS = 32
        private const val MAX_CODE_BITS = 32
        private const val TOP_BYTE_SHIFT = 24
        private const val CODELEN_MASK = 0x1F
        private const val TERM_FLAG_MASK = 0x80
        private const val PHRASE_LEN_MASK = 0x7FFF
        private const val PHRASE_FLAG_MASK = 0x8000
        private const val BYTE_MASK = 0xFF
        private const val UINT32_MASK = 0xFFFFFFFFL
        private const val MAX_RECURSION_DEPTH = 32
        private const val HUFF_MIN_SIZE = 24
        private const val CDIC_MIN_SIZE = 16
        private const val HUFF_OFFSET1_POS = 8
        private const val HUFF_OFFSET2_POS = 12
        private const val CDIC_CODE_BITS_POS = 12

        fun fromContainer(
            pdb: PalmDbContainer,
            header: MobiHeaderInfo,
            baseRecordIndex: Int,
        ): HuffCdicDecoder {
            val rawOffset = header.huffRecordOffset?.toInt() ?: throw IllegalArgumentException("Missing HUFF record offset")
            val count = header.huffRecordCount?.toInt() ?: throw IllegalArgumentException("Missing HUFF record count")
            if (count < 2) throw IllegalArgumentException("Invalid HUFF/CDIC record count: $count")

            val huffIdx = resolveHuffIndex(pdb, rawOffset, baseRecordIndex)
            val huffRec = pdb.record(huffIdx)
            if (huffRec.size < HUFF_MIN_SIZE || String(huffRec, 0, 4, Charsets.ISO_8859_1) != "HUFF") {
                throw IllegalArgumentException("Invalid HUFF record header")
            }

            val off1 = readUInt32BE(huffRec, HUFF_OFFSET1_POS).toInt()
            val off2 = readUInt32BE(huffRec, HUFF_OFFSET2_POS).toInt()
            if (off1 + DICT1_ENTRIES * 4 > huffRec.size || off2 + DICT2_CODE_LENGTHS * 8 > huffRec.size) {
                throw IllegalArgumentException("Truncated HUFF dictionary tables")
            }

            val dict1CodeLen = IntArray(DICT1_ENTRIES)
            val dict1Term = BooleanArray(DICT1_ENTRIES)
            val dict1MaxCode = LongArray(DICT1_ENTRIES)
            for (i in 0 until DICT1_ENTRIES) {
                val v = readUInt32BE(huffRec, off1 + i * 4)
                val codelen = (v and CODELEN_MASK.toLong()).toInt()
                val term = (v and TERM_FLAG_MASK.toLong()) != 0L
                val rawMax = v ushr 8
                val shiftedMax =
                    if (codelen in 1..MAX_CODE_BITS) {
                        ((rawMax + 1L) shl (MAX_CODE_BITS - codelen)) - 1L
                    } else {
                        0L
                    }
                dict1CodeLen[i] = codelen
                dict1Term[i] = term
                dict1MaxCode[i] = shiftedMax
            }

            val minCodes = LongArray(DICT2_CODE_LENGTHS + 1)
            val maxCodes = LongArray(DICT2_CODE_LENGTHS + 1)
            for (len in 1..DICT2_CODE_LENGTHS) {
                val base = off2 + (len - 1) * 8
                val rawMin = readUInt32BE(huffRec, base)
                val rawMax = readUInt32BE(huffRec, base + 4)
                minCodes[len] = rawMin shl (MAX_CODE_BITS - len)
                maxCodes[len] = ((rawMax + 1L) shl (MAX_CODE_BITS - len)) - 1L
            }

            val cdicRecords = mutableListOf<ByteArray>()
            val cdicHeaderLens = IntArray(count - 1)
            var codeBits = 0
            for (i in 1 until count) {
                val idx = huffIdx + i
                if (idx >= pdb.recordCount) throw IllegalArgumentException("Missing CDIC record $i")
                val rec = pdb.record(idx)
                if (rec.size < CDIC_MIN_SIZE || String(rec, 0, 4, Charsets.ISO_8859_1) != "CDIC") {
                    throw IllegalArgumentException("Invalid CDIC record $i")
                }
                cdicHeaderLens[i - 1] = readUInt32BE(rec, 4).toInt()
                if (i == 1) {
                    codeBits = readUInt32BE(rec, CDIC_CODE_BITS_POS).toInt()
                }
                cdicRecords.add(rec)
            }

            return HuffCdicDecoder(
                dict1CodeLen = dict1CodeLen,
                dict1Term = dict1Term,
                dict1MaxCode = dict1MaxCode,
                minCodes = minCodes,
                maxCodes = maxCodes,
                cdicRecords = cdicRecords,
                cdicHeaderLens = cdicHeaderLens,
                codeBits = codeBits,
            )
        }

        private fun resolveHuffIndex(
            pdb: PalmDbContainer,
            rawOffset: Int,
            baseRecordIndex: Int,
        ): Int {
            val relative = baseRecordIndex + rawOffset
            if (relative in 0 until pdb.recordCount) {
                val rec = pdb.record(relative)
                if (rec.size >= 4 && String(rec, 0, 4, Charsets.ISO_8859_1) == "HUFF") {
                    return relative
                }
            }
            if (rawOffset in 0 until pdb.recordCount) {
                return rawOffset
            }
            throw IllegalArgumentException("HUFF record index out of bounds: $rawOffset")
        }
    }
}

private class MobiImageStore(
    private val pdb: PalmDbContainer,
    private val firstImageRecord: Int?,
) {
    private val registeredByRecord = linkedMapOf<Int, PackagedAsset>()
    private val orderedAssets = mutableListOf<PackagedAsset>()

    fun resolveCoverByOffset(zeroBasedOffset: Int): PackagedCover? {
        val base = firstImageRecord ?: return null
        val recIdx = base + zeroBasedOffset
        if (recIdx !in 0 until pdb.recordCount) return null
        val bytes = pdb.record(recIdx)
        val (ext, mime) = sniffImageMime(bytes) ?: return null
        return PackagedCover(extension = ext, mediaType = mime, bytes = bytes)
    }

    fun resolveOneBasedImage(oneBasedIndex: Int): PackagedAsset? {
        if (oneBasedIndex <= 0) return null
        val base = firstImageRecord ?: return null
        val recIdx = base + (oneBasedIndex - 1)
        if (recIdx !in 0 until pdb.recordCount) return null
        registeredByRecord[recIdx]?.let { return it }
        val bytes = pdb.record(recIdx)
        val (ext, mime) = sniffImageMime(bytes) ?: return null
        val index = orderedAssets.size + 1
        val asset =
            PackagedAsset(
                id = String.format(Locale.US, "img-%03d", index),
                href = String.format(Locale.US, "images/img-%03d.%s", index, ext),
                mediaType = mime,
                bytes = bytes,
            )
        registeredByRecord[recIdx] = asset
        orderedAssets.add(asset)
        return asset
    }

    fun usedAssets(): List<PackagedAsset> = orderedAssets.toList()

    companion object {
        fun build(
            pdb: PalmDbContainer,
            primaryHeader: MobiHeaderInfo,
            activeHeader: MobiHeaderInfo,
            baseRecordIndex: Int,
        ): MobiImageStore {
            val candidates =
                listOfNotNull(
                    activeHeader.firstImageIndex?.let { baseRecordIndex + it.toInt() },
                    activeHeader.firstImageIndex?.toInt(),
                    primaryHeader.firstImageIndex?.toInt(),
                ).distinct()
            val resolvedFirst =
                candidates.firstOrNull { idx ->
                    idx in 0 until pdb.recordCount && sniffImageMime(pdb.record(idx)) != null
                } ?: candidates.firstOrNull { it in 0 until pdb.recordCount }
            return MobiImageStore(pdb = pdb, firstImageRecord = resolvedFirst)
        }
    }
}

private const val BYTE_MASK_INT = 0xFF
private const val SHIFT_24 = 24
private const val SHIFT_16 = 16
private const val SHIFT_8 = 8

internal fun readUInt16BE(
    data: ByteArray,
    offset: Int,
): Int =
    ((data[offset].toInt() and BYTE_MASK_INT) shl SHIFT_8) or
        (data[offset + 1].toInt() and BYTE_MASK_INT)

internal fun readUInt32BE(
    data: ByteArray,
    offset: Int,
): Long =
    ((data[offset].toInt() and BYTE_MASK_INT).toLong() shl SHIFT_24) or
        ((data[offset + 1].toInt() and BYTE_MASK_INT).toLong() shl SHIFT_16) or
        ((data[offset + 2].toInt() and BYTE_MASK_INT).toLong() shl SHIFT_8) or
        (data[offset + 3].toInt() and BYTE_MASK_INT).toLong()
