package com.nexo.data.cbz

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Parses ComicRack `ComicInfo.xml` metadata using [XmlPullParser].
 *
 * Designed to be tolerant of real-world comic archives: unknown elements and nested
 * `<Pages>` blocks are ignored, UTF-8 BOMs are handled cleanly, and malformed XML
 * returns `null` rather than failing the import or open flow.
 */
object ComicInfoParser {
    fun parse(xmlBytes: ByteArray): ComicInfo? {
        if (xmlBytes.isEmpty()) return null
        return ByteArrayInputStream(xmlBytes).use(::parse)
    }

    fun parse(inputStream: InputStream): ComicInfo? =
        runCatching {
            val factory =
                XmlPullParserFactory.newInstance().apply {
                    isNamespaceAware = false
                    runCatching { setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
                }
            val parser = factory.newPullParser()
            parser.setInput(inputStream, null)
            parseFromPullParser(parser)
        }.getOrNull()

    private fun parseFromPullParser(parser: XmlPullParser): ComicInfo? {
        var title: String? = null
        var series: String? = null
        var number: String? = null
        var writer: String? = null
        var penciller: String? = null
        var summary: String? = null
        var publisher: String? = null
        var languageIso: String? = null
        var year: Int? = null
        var genre: String? = null
        var pageCount: Int? = null
        var manga = MangaMode.UNKNOWN
        var sawComicInfoRoot = false
        var depth = 0

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    depth++
                    val tagName = parser.name?.trim().orEmpty()
                    if (depth == 1 && tagName.equals("ComicInfo", ignoreCase = true)) {
                        sawComicInfoRoot = true
                    } else if (sawComicInfoRoot && depth == 2) {
                        val value = readElementText(parser)?.trim()?.takeIf { it.isNotEmpty() }
                        // nextText() consumes the END_TAG, so adjust depth back down.
                        depth--
                        if (value != null) {
                            when (tagName.lowercase()) {
                                "title" -> title = value
                                "series" -> series = value
                                "number" -> number = value
                                "writer" -> writer = value
                                "penciller" -> penciller = value
                                "summary" -> summary = value
                                "publisher" -> publisher = value
                                "languageiso" -> languageIso = value
                                "year" -> year = value.toIntOrNull()
                                "genre" -> genre = value
                                "pagecount" -> pageCount = value.toIntOrNull()?.takeIf { it > 0 }
                                "manga" -> manga = parseMangaMode(value)
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (depth > 0) depth--
                }
            }
            event = parser.next()
        }

        if (!sawComicInfoRoot || depth != 0) return null
        return ComicInfo(
            title = title,
            series = series,
            number = number,
            writer = writer,
            penciller = penciller,
            summary = summary,
            publisher = publisher,
            languageIso = languageIso,
            year = year,
            genre = genre,
            pageCount = pageCount,
            manga = manga,
        )
    }

    private fun readElementText(parser: XmlPullParser): String? {
        val builder = StringBuilder()
        var nestedDepth = 1
        while (nestedDepth > 0) {
            when (parser.next()) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    if (nestedDepth == 1) builder.append(parser.text.orEmpty())
                }
                XmlPullParser.START_TAG -> nestedDepth++
                XmlPullParser.END_TAG -> nestedDepth--
                XmlPullParser.END_DOCUMENT -> throw org.xmlpull.v1.XmlPullParserException("Unexpected end of document")
            }
        }
        return builder.toString()
    }

    internal fun parseMangaMode(raw: String): MangaMode =
        when (raw.trim().lowercase()) {
            "yes" -> MangaMode.YES
            "yesandrighttoleft" -> MangaMode.YES_AND_RIGHT_TO_LEFT
            "no" -> MangaMode.NO
            else -> MangaMode.UNKNOWN
        }
}
