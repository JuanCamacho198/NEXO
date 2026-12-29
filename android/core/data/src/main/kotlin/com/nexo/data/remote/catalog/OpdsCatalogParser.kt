package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogMediaType
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.net.URISyntaxException

/**
 * Reusable OPDS 1.2 Atom XML parser built on the Android platform
 * [XmlPullParser] (zero extra dependencies).
 *
 * Used by both [ProjectGutenbergOpdsDataSource] and [DoabOapenDataSource]
 * (OAPEN OPDS feed), and safe to reuse by any future OPDS 1.2 catalog source.
 */
data class OpdsAcquisitionLink(
    val href: String,
    val type: String,
    val rel: String,
    val title: String? = null,
)

data class OpdsEntry(
    val id: String,
    val title: String,
    val authors: List<String>,
    val summary: String?,
    val languages: List<String>,
    val subjects: List<String>,
    val coverUrl: String?,
    val acquisitionLinks: List<OpdsAcquisitionLink>,
    val alternateUrl: String? = null,
    val navigationHref: String? = null,
)

data class OpdsFeed(
    val title: String? = null,
    val nextPageUrl: String? = null,
    val totalResults: Int? = null,
    val entries: List<OpdsEntry> = emptyList(),
    val searchUrl: String? = null,
)

private const val OPDS_HTTPS_PREFIX = "https://"
private const val OPDS_HTTP_PREFIX = "http://"
private const val OPDS_MAX_SUBJECTS = 8
private const val OPDS_FEED_CHILD_DEPTH = 2
private const val OPDS_ENTRY_CHILD_DEPTH = 3
private const val OPDS_ENTRY_GRANDCHILD_DEPTH = 4

private const val OPDS_REL_ACQUISITION_PREFIX = "http://opds-spec.org/acquisition"
private const val OPDS_REL_IMAGE = "http://opds-spec.org/image"
private const val OPDS_REL_THUMBNAIL = "http://opds-spec.org/image/thumbnail"
private const val OPDS_REL_STANZA_COVER = "x-stanza-cover-image"
private const val OPDS_REL_STANZA_THUMBNAIL = "x-stanza-cover-image-thumbnail"

private val OPDS_LANGUAGE_MAP =
    mapOf(
        "en" to "en",
        "eng" to "en",
        "english" to "en",
        "es" to "es",
        "spa" to "es",
        "spanish" to "es",
        "español" to "es",
        "espanol" to "es",
        "fr" to "fr",
        "fre" to "fr",
        "fra" to "fr",
        "french" to "fr",
        "de" to "de",
        "ger" to "de",
        "deu" to "de",
        "german" to "de",
        "pt" to "pt",
        "por" to "pt",
        "portuguese" to "pt",
        "it" to "it",
        "ita" to "it",
        "italian" to "it",
    )

private enum class OpdsFeedField { NONE, TITLE, TOTAL_RESULTS }

private enum class OpdsEntryField { NONE, ID, TITLE, SUMMARY, CONTENT, LANGUAGE, AUTHOR_NAME }

/**
 * Parse an OPDS 1.2 Atom XML document into an [OpdsFeed].
 *
 * Relative `href` attributes are resolved against [baseUrl]. Only `https://`
 * URLs are kept for covers and acquisition links; malformed XML collapses
 * cleanly to an empty [OpdsFeed] rather than crashing callers.
 */
object OpdsCatalogParser {
    fun parse(
        xml: String,
        baseUrl: String,
        allowHttp: Boolean = false,
    ): OpdsFeed {
        if (xml.isBlank()) return OpdsFeed()
        return try {
            parseInternal(xml, baseUrl, allowHttp)
        } catch (_: XmlPullParserException) {
            OpdsFeed()
        } catch (_: IOException) {
            OpdsFeed()
        }
    }

    private fun parseInternal(
        xml: String,
        baseUrl: String,
        allowHttp: Boolean,
    ): OpdsFeed {
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        parser.setInput(StringReader(xml))

        var feedTitle: String? = null
        var nextPageUrl: String? = null
        var searchUrl: String? = null
        var totalResults: Int? = null
        val entries = mutableListOf<OpdsEntry>()

        var depth = 0
        var feedField = OpdsFeedField.NONE
        val feedText = StringBuilder()

        var builder: OpdsEntryBuilder? = null
        var directChild: String? = null
        var entryField = OpdsEntryField.NONE

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    depth++
                    val localName = parser.name.substringAfter(':').lowercase()
                    val current = builder
                    when {
                        depth == OPDS_FEED_CHILD_DEPTH && localName == "entry" -> {
                            builder = OpdsEntryBuilder(baseUrl, allowHttp)
                        }
                        depth == OPDS_FEED_CHILD_DEPTH -> {
                            when (localName) {
                                "title" -> {
                                    feedField = OpdsFeedField.TITLE
                                    feedText.setLength(0)
                                }
                                "totalresults" -> {
                                    feedField = OpdsFeedField.TOTAL_RESULTS
                                    feedText.setLength(0)
                                }
                                "link" -> {
                                    val rel = attr(parser, "rel")?.trim().orEmpty()
                                    val href = attr(parser, "href")?.trim().orEmpty()
                                    if (nextPageUrl == null && rel == "next") {
                                        nextPageUrl = resolveOpdsUrl(baseUrl, href, allowHttp)
                                    } else if (searchUrl == null && rel == "search") {
                                        searchUrl = resolveOpdsUrl(baseUrl, href, allowHttp)
                                    }
                                }
                            }
                        }
                        depth == OPDS_ENTRY_CHILD_DEPTH && current != null -> {
                            directChild = localName
                            entryField = entryFieldFor(localName)
                            current.readStartTag(localName, parser)
                        }
                        depth == OPDS_ENTRY_GRANDCHILD_DEPTH &&
                            current != null &&
                            directChild == "author" &&
                            localName == "name" -> {
                            entryField = OpdsEntryField.AUTHOR_NAME
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    if (builder != null) {
                        if (entryField != OpdsEntryField.NONE) builder.capture(parser.text)
                    } else if (feedField != OpdsFeedField.NONE) {
                        feedText.append(parser.text)
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (depth) {
                        OPDS_ENTRY_GRANDCHILD_DEPTH -> {
                            builder?.commit(entryField)
                            entryField = OpdsEntryField.NONE
                        }
                        OPDS_ENTRY_CHILD_DEPTH -> {
                            builder?.commit(entryField)
                            entryField = OpdsEntryField.NONE
                            directChild = null
                        }
                        OPDS_FEED_CHILD_DEPTH -> {
                            if (builder != null) {
                                builder.build()?.let(entries::add)
                                builder = null
                            } else {
                                when (feedField) {
                                    OpdsFeedField.TITLE -> feedTitle = feedText.toString().trim().takeIf { it.isNotEmpty() }
                                    OpdsFeedField.TOTAL_RESULTS -> totalResults = feedText.toString().trim().toIntOrNull()
                                    OpdsFeedField.NONE -> Unit
                                }
                                feedField = OpdsFeedField.NONE
                                feedText.setLength(0)
                            }
                        }
                    }
                    depth--
                }
            }
            event = parser.next()
        }
        return OpdsFeed(
            title = feedTitle,
            nextPageUrl = nextPageUrl,
            totalResults = totalResults,
            entries = entries,
            searchUrl = searchUrl,
        )
    }

    private fun entryFieldFor(localName: String): OpdsEntryField =
        when (localName) {
            "id" -> OpdsEntryField.ID
            "title" -> OpdsEntryField.TITLE
            "summary" -> OpdsEntryField.SUMMARY
            "content" -> OpdsEntryField.CONTENT
            "language" -> OpdsEntryField.LANGUAGE
            else -> OpdsEntryField.NONE
        }
}

private class OpdsEntryBuilder(
    private val baseUrl: String,
    private val allowHttp: Boolean,
) {
    private var id: String = ""
    private var title: String = ""
    private var summary: String? = null
    private var contentFallback: String? = null
    private var fullCoverUrl: String? = null
    private var thumbnailCoverUrl: String? = null
    private var alternateUrl: String? = null
    private var navigationHref: String? = null
    private val authors = mutableListOf<String>()
    private val languages = mutableListOf<String>()
    private val subjects = mutableListOf<String>()
    private val acquisitionLinks = mutableListOf<OpdsAcquisitionLink>()
    private val text = StringBuilder()

    fun capture(chunk: String?) {
        if (chunk != null) text.append(chunk)
    }

    fun commit(field: OpdsEntryField) {
        val value = text.toString().trim()
        text.setLength(0)
        if (value.isEmpty()) return
        when (field) {
            OpdsEntryField.ID -> id = value
            OpdsEntryField.TITLE -> title = value
            OpdsEntryField.SUMMARY -> if (summary == null) summary = stripHtml(value)
            OpdsEntryField.CONTENT -> if (contentFallback == null) contentFallback = stripHtml(value)
            OpdsEntryField.LANGUAGE -> {
                normalizeOpdsLanguage(value)?.let { code ->
                    if (code !in languages) languages.add(code)
                }
            }
            OpdsEntryField.AUTHOR_NAME -> {
                if (value !in authors) authors.add(value)
            }
            OpdsEntryField.NONE -> Unit
        }
    }

    fun readStartTag(
        localName: String,
        parser: XmlPullParser,
    ) {
        when (localName) {
            "category" -> {
                val label = attr(parser, "label")?.trim().takeIf { !it.isNullOrEmpty() }
                val term = attr(parser, "term")?.trim().takeIf { !it.isNullOrEmpty() }
                val subject = label ?: term
                if (subject != null && subject !in subjects && subjects.size < OPDS_MAX_SUBJECTS) {
                    subjects.add(subject)
                }
            }
            "thumbnail" -> {
                val url = resolveOpdsUrl(baseUrl, attr(parser, "url")?.trim().orEmpty(), allowHttp)
                if (url != null && thumbnailCoverUrl == null) thumbnailCoverUrl = url
            }
            "link" -> {
                val rel = attr(parser, "rel")?.trim().orEmpty()
                val type = attr(parser, "type")?.trim().orEmpty()
                val href = attr(parser, "href")?.trim().orEmpty()
                val linkTitle = attr(parser, "title")?.trim()?.takeIf { it.isNotEmpty() }
                val resolved = resolveOpdsUrl(baseUrl, href, allowHttp) ?: return

                when {
                    rel == OPDS_REL_IMAGE || rel == OPDS_REL_STANZA_COVER -> {
                        if (fullCoverUrl == null) fullCoverUrl = resolved
                    }
                    rel == OPDS_REL_THUMBNAIL || rel == OPDS_REL_STANZA_THUMBNAIL -> {
                        if (thumbnailCoverUrl == null) thumbnailCoverUrl = resolved
                    }
                    rel == "alternate" -> {
                        if (alternateUrl == null) alternateUrl = resolved
                    }
                    rel.startsWith(OPDS_REL_ACQUISITION_PREFIX) || rel == "enclosure" -> {
                        val effectiveType = type.ifEmpty { inferMimeFromUrl(resolved) }
                        if (effectiveType.isNotEmpty()) {
                            acquisitionLinks.add(
                                OpdsAcquisitionLink(
                                    href = resolved,
                                    type = effectiveType,
                                    rel = rel,
                                    title = linkTitle,
                                ),
                            )
                        }
                    }
                    rel == "subsection" ||
                        type.contains("application/atom+xml", ignoreCase = true) ||
                        type.contains("profile=opds-catalog", ignoreCase = true) -> {
                        if (navigationHref == null) navigationHref = resolved
                    }
                }
            }
        }
    }

    fun build(): OpdsEntry? {
        if (title.isBlank() || id.isBlank()) return null
        return OpdsEntry(
            id = id,
            title = title,
            authors = authors.toList(),
            summary = summary ?: contentFallback,
            languages = languages.toList(),
            subjects = subjects.toList(),
            coverUrl = fullCoverUrl ?: thumbnailCoverUrl,
            acquisitionLinks = acquisitionLinks.toList(),
            alternateUrl = alternateUrl,
            navigationHref = navigationHref,
        )
    }
}

/**
 * Convert an [OpdsEntry] into a domain [CatalogBook].
 *
 * Returns `null` when [requireDownload] is true and no supported HTTPS
 * acquisition format is present.
 */
fun OpdsEntry.toCatalogBook(
    idPrefix: String,
    provider: String,
    rawId: String,
    isPublicDomain: Boolean = true,
    coverFallback: String? = null,
    extraFormats: Map<String, String> = emptyMap(),
    requireDownload: Boolean = true,
    allowHttp: Boolean = false,
): CatalogBook? {
    val cleanId = rawId.trim()
    if (cleanId.isEmpty() || title.isBlank()) return null
    val formats = linkedMapOf<String, String>()
    for (link in acquisitionLinks) {
        if (isAllowedScheme(link.href, allowHttp) && !formats.containsKey(link.type)) {
            formats[link.type] = link.href
        }
    }
    for ((mime, url) in extraFormats) {
        if (isAllowedScheme(url, allowHttp) && !formats.containsKey(mime)) {
            formats[mime] = url
        }
    }
    val options = extractCatalogDownloadOptions(formats, allowHttp = allowHttp)
    val downloadUrl = options.firstOrNull()?.url
    if (requireDownload && downloadUrl == null) return null
    return CatalogBook(
        id = idPrefix + cleanId,
        provider = provider,
        title = title,
        authors = authors,
        coverUrl = coverUrl ?: coverFallback,
        languages = languages,
        subjects = subjects,
        downloadUrl = downloadUrl,
        description = summary,
        isPublicDomain = isPublicDomain,
        formats = formats,
        downloadOptions = options,
        mediaType = CatalogMediaType.BOOK,
    )
}

internal fun normalizeOpdsLanguage(raw: String?): String? {
    val cleaned = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    OPDS_LANGUAGE_MAP[cleaned]?.let { return it }
    val primary = cleaned.substringBefore('-').substringBefore('_')
    OPDS_LANGUAGE_MAP[primary]?.let { return it }
    return primary.takeIf { it.length == 2 && it.all { ch -> ch in 'a'..'z' } }
}

internal fun resolveHttpsUrl(
    baseUrl: String,
    href: String,
): String? = resolveOpdsUrl(baseUrl, href, allowHttp = false)

internal fun resolveOpdsUrl(
    baseUrl: String,
    href: String,
    allowHttp: Boolean,
): String? {
    if (href.isBlank()) return null
    val resolved =
        try {
            URI(baseUrl).resolve(href).toString()
        } catch (_: URISyntaxException) {
            href
        } catch (_: IllegalArgumentException) {
            href
        }
    return resolved.takeIf { isAllowedScheme(it, allowHttp) }
}

private fun isAllowedScheme(
    url: String,
    allowHttp: Boolean,
): Boolean =
    url.startsWith(OPDS_HTTPS_PREFIX, ignoreCase = true) ||
        (allowHttp && url.startsWith(OPDS_HTTP_PREFIX, ignoreCase = true))

private fun inferMimeFromUrl(url: String): String {
    val path = url.substringBefore('?').substringBefore('#').lowercase()
    return when {
        path.endsWith(".cbz") -> "application/vnd.comicbook+zip"
        path.endsWith(".cb7") -> "application/x-cb7"
        path.endsWith(".cbr") -> "application/vnd.comicbook-rar"
        path.endsWith(".epub") -> "application/epub+zip"
        path.endsWith(".pdf") -> "application/pdf"
        else -> ""
    }
}

private fun attr(
    parser: XmlPullParser,
    localName: String,
): String? {
    for (i in 0 until parser.attributeCount) {
        if (parser.getAttributeName(i).substringAfter(':').equals(localName, ignoreCase = true)) {
            return parser.getAttributeValue(i)
        }
    }
    return null
}

private val HTML_TAG_REGEX = Regex("<[^>]+>")
private val WHITESPACE_COLLAPSE_REGEX = Regex("\\s+")

private fun stripHtml(raw: String): String? =
    raw
        .replace(HTML_TAG_REGEX, " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace(WHITESPACE_COLLAPSE_REGEX, " ")
        .trim()
        .takeIf { it.isNotEmpty() }
