package com.nexo.data.epub

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Simple text-based book formats that NEXO packages into a canonical EPUB 3
 * archive at import time so they inherit the full EPUB reader, highlight, TTS,
 * and cross-device CFI sync pipeline.
 */
enum class SimpleBookFormat {
    TXT,
    MARKDOWN,
    HTML,
}

/**
 * Packages `.txt`, `.md`/`.markdown`, and `.html`/`.htm` files into a valid
 * EPUB 3.0 ZIP archive with an uncompressed first `mimetype` entry (as strictly
 * required by Readium and the EPUB 3 specification).
 */
object SimpleFormatEpubPackager {
    private const val MIMETYPE_ENTRY = "mimetype"
    private const val MIMETYPE_VALUE = "application/epub+zip"
    private const val CONTAINER_XML_ENTRY = "META-INF/container.xml"
    private const val OPF_ENTRY = "OEBPS/content.opf"
    private const val NAV_ENTRY = "OEBPS/nav.xhtml"
    private const val NCX_ENTRY = "OEBPS/toc.ncx"
    private const val CSS_ENTRY = "OEBPS/style.css"
    private const val DEFAULT_LANGUAGE = "en"
    private const val DEFAULT_TITLE = "Untitled"

    fun packageToBytes(
        input: ByteArray,
        format: SimpleBookFormat,
        fallbackTitle: String,
    ): ByteArray {
        val text = decodeTextWithFallback(input)
        val safeFallback = fallbackTitle.trim().ifEmpty { DEFAULT_TITLE }
        val document =
            when (format) {
                SimpleBookFormat.TXT -> TxtConverter.convert(text, safeFallback)
                SimpleBookFormat.MARKDOWN -> MarkdownConverter.convert(text, safeFallback)
                SimpleBookFormat.HTML -> HtmlConverter.convert(text, safeFallback)
            }
        return assembleEpub(document)
    }

    fun packageToFile(
        inputStream: InputStream,
        format: SimpleBookFormat,
        fallbackTitle: String,
        outputFile: File,
    ) {
        val inputBytes = inputStream.use { it.readBytes() }
        val epubBytes = packageToBytes(inputBytes, format, fallbackTitle)
        outputFile.parentFile?.mkdirs()
        outputFile.writeBytes(epubBytes)
    }

    private fun assembleEpub(document: PackagedDocument): ByteArray {
        val bookUid = "urn:uuid:${UUID.randomUUID()}"
        val language = document.language?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_LANGUAGE
        val modified = utcTimestamp()
        val chapters =
            document.chapters.ifEmpty {
                listOf(PackagedChapter(fileName = "ch001.xhtml", title = document.title, bodyXhtml = "<p></p>"))
            }
        val tocEntries =
            document.tocEntries.ifEmpty {
                chapters.map { chapter -> TocEntry(title = chapter.title, href = chapter.fileName) }
            }

        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zos ->
            // 1. mimetype MUST be first and MUST be stored uncompressed (ZipEntry.STORED).
            writeStoredEntry(zos, MIMETYPE_ENTRY, MIMETYPE_VALUE.toByteArray(Charsets.US_ASCII))

            // 2. META-INF/container.xml
            writeDeflatedEntry(zos, CONTAINER_XML_ENTRY, buildContainerXml())

            // 3. OEBPS/content.opf
            writeDeflatedEntry(
                zos,
                OPF_ENTRY,
                buildOpf(document, bookUid, language, modified, chapters),
            )

            // 4. OEBPS/nav.xhtml & OEBPS/toc.ncx
            writeDeflatedEntry(zos, NAV_ENTRY, buildNavXhtml(language, tocEntries))
            writeDeflatedEntry(zos, NCX_ENTRY, buildTocNcx(bookUid, document.title, tocEntries))

            // 5. OEBPS/style.css
            writeDeflatedEntry(zos, CSS_ENTRY, DEFAULT_STYLESHEET)

            // 6. Chapter XHTML files
            chapters.forEach { chapter ->
                writeDeflatedEntry(
                    zos,
                    "OEBPS/${chapter.fileName}",
                    buildChapterXhtml(language, chapter.title, chapter.bodyXhtml),
                )
            }
        }
        return output.toByteArray()
    }

    private fun writeStoredEntry(
        zos: ZipOutputStream,
        name: String,
        bytes: ByteArray,
    ) {
        val crc = CRC32().apply { update(bytes) }.value
        val entry =
            ZipEntry(name).apply {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                compressedSize = bytes.size.toLong()
                this.crc = crc
            }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun writeDeflatedEntry(
        zos: ZipOutputStream,
        name: String,
        content: String,
    ) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        zos.putNextEntry(ZipEntry(name))
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun buildContainerXml(): String =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles>
            <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
          </rootfiles>
        </container>
        """.trimIndent()

    private fun buildOpf(
        document: PackagedDocument,
        bookUid: String,
        language: String,
        modified: String,
        chapters: List<PackagedChapter>,
    ): String =
        buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">""")
            appendLine("""  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""")
            appendLine("""    <dc:identifier id="bookid">${escapeXml(bookUid)}</dc:identifier>""")
            appendLine("""    <dc:title>${escapeXml(document.title)}</dc:title>""")
            document.author?.trim()?.takeIf { it.isNotEmpty() }?.let { author ->
                appendLine("""    <dc:creator>${escapeXml(author)}</dc:creator>""")
            }
            appendLine("""    <dc:language>${escapeXml(language)}</dc:language>""")
            document.description?.trim()?.takeIf { it.isNotEmpty() }?.let { description ->
                appendLine("""    <dc:description>${escapeXml(description)}</dc:description>""")
            }
            appendLine("""    <meta property="dcterms:modified">$modified</meta>""")
            appendLine("""  </metadata>""")
            appendLine("""  <manifest>""")
            appendLine("""    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""")
            appendLine("""    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""")
            appendLine("""    <item id="css" href="style.css" media-type="text/css"/>""")
            chapters.forEachIndexed { index, chapter ->
                val id = chapterId(index)
                appendLine("""    <item id="$id" href="${escapeXmlAttr(chapter.fileName)}" media-type="application/xhtml+xml"/>""")
            }
            appendLine("""  </manifest>""")
            appendLine("""  <spine toc="ncx">""")
            chapters.indices.forEach { index ->
                appendLine("""    <itemref idref="${chapterId(index)}"/>""")
            }
            appendLine("""  </spine>""")
            append("""</package>""")
        }

    private fun buildNavXhtml(
        language: String,
        tocEntries: List<TocEntry>,
    ): String =
        buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<!DOCTYPE html>""")
            appendLine("""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="${escapeXmlAttr(language)}">""")
            appendLine("""<head>""")
            appendLine("""  <meta charset="UTF-8"/>""")
            appendLine("""  <title>Table of Contents</title>""")
            appendLine("""  <link rel="stylesheet" type="text/css" href="style.css"/>""")
            appendLine("""</head>""")
            appendLine("""<body>""")
            appendLine("""  <nav epub:type="toc" id="toc">""")
            appendLine("""    <h1>Table of Contents</h1>""")
            appendLine("""    <ol>""")
            tocEntries.forEach { entry ->
                appendLine("""      <li><a href="${escapeXmlAttr(entry.href)}">${escapeXml(entry.title)}</a></li>""")
            }
            appendLine("""    </ol>""")
            appendLine("""  </nav>""")
            appendLine("""</body>""")
            append("""</html>""")
        }

    private fun buildTocNcx(
        bookUid: String,
        title: String,
        tocEntries: List<TocEntry>,
    ): String =
        buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">""")
            appendLine("""  <head>""")
            appendLine("""    <meta name="dtb:uid" content="${escapeXmlAttr(bookUid)}"/>""")
            appendLine("""    <meta name="dtb:depth" content="1"/>""")
            appendLine("""    <meta name="dtb:totalPageCount" content="0"/>""")
            appendLine("""    <meta name="dtb:maxPageNumber" content="0"/>""")
            appendLine("""  </head>""")
            appendLine("""  <docTitle><text>${escapeXml(title)}</text></docTitle>""")
            appendLine("""  <navMap>""")
            tocEntries.forEachIndexed { index, entry ->
                val playOrder = index + 1
                appendLine("""    <navPoint id="navPoint-$playOrder" playOrder="$playOrder">""")
                appendLine("""      <navLabel><text>${escapeXml(entry.title)}</text></navLabel>""")
                appendLine("""      <content src="${escapeXmlAttr(entry.href)}"/>""")
                appendLine("""    </navPoint>""")
            }
            appendLine("""  </navMap>""")
            append("""</ncx>""")
        }

    private fun buildChapterXhtml(
        language: String,
        title: String,
        bodyXhtml: String,
    ): String =
        buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<!DOCTYPE html>""")
            appendLine("""<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="${escapeXmlAttr(language)}">""")
            appendLine("""<head>""")
            appendLine("""  <meta charset="UTF-8"/>""")
            appendLine("""  <title>${escapeXml(title)}</title>""")
            appendLine("""  <link rel="stylesheet" type="text/css" href="style.css"/>""")
            appendLine("""</head>""")
            appendLine("""<body>""")
            appendLine(bodyXhtml)
            appendLine("""</body>""")
            append("""</html>""")
        }

    private fun utcTimestamp(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date())

    private val DEFAULT_STYLESHEET =
        """
        pre {
          white-space: pre-wrap;
          word-wrap: break-word;
          overflow-x: auto;
          padding: 0.75em 1em;
          border: 1px solid rgba(128, 128, 128, 0.3);
          border-radius: 4px;
        }
        code {
          font-family: monospace;
          font-size: 0.92em;
        }
        blockquote {
          margin: 1em 0;
          padding: 0.25em 1em;
          border-left: 3px solid rgba(128, 128, 128, 0.45);
          opacity: 0.9;
        }
        table {
          border-collapse: collapse;
          width: 100%;
          margin: 1em 0;
        }
        th, td {
          border: 1px solid rgba(128, 128, 128, 0.35);
          padding: 0.4em 0.6em;
          text-align: left;
        }
        th {
          font-weight: bold;
        }
        hr {
          border: 0;
          border-top: 1px solid rgba(128, 128, 128, 0.35);
          margin: 1.5em 0;
        }
        img {
          max-width: 100%;
          height: auto;
        }
        """.trimIndent()
}

internal data class PackagedDocument(
    val title: String,
    val author: String? = null,
    val language: String? = null,
    val description: String? = null,
    val chapters: List<PackagedChapter>,
    val tocEntries: List<TocEntry>,
)

internal data class PackagedChapter(
    val fileName: String,
    val title: String,
    val bodyXhtml: String,
)

internal data class TocEntry(
    val title: String,
    val href: String,
)

internal fun chapterFileName(zeroBasedIndex: Int): String = String.format(Locale.US, "ch%03d.xhtml", zeroBasedIndex + 1)

internal fun chapterId(zeroBasedIndex: Int): String = String.format(Locale.US, "ch%03d", zeroBasedIndex + 1)

internal fun decodeTextWithFallback(bytes: ByteArray): String {
    val decoded =
        runCatching {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        }.getOrElse {
            val fallbackCharset =
                runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
            String(bytes, fallbackCharset)
        }
    return decoded
        .removePrefix("\uFEFF")
        .replace("\r\n", "\n")
        .replace("\r", "\n")
}

internal fun escapeXml(text: String): String =
    buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> append(ch)
            }
        }
    }

internal fun escapeXmlAttr(text: String): String =
    buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }
