package com.nexo.data.webarticle

import com.nexo.domain.webarticle.ParsedRssFeed
import com.nexo.domain.webarticle.RssFeedEntry
import com.nexo.domain.webarticle.RssFeedErrorCode
import com.nexo.domain.webarticle.RssFeedException
import com.nexo.domain.webarticle.WebArticleUrlNormalizer
import org.jsoup.Jsoup
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.util.Locale

/**
 * Pure Kotlin RSS 2.0 (`<item>`) and Atom 1.0 (`<entry>`) parser built over
 * the platform [XmlPullParser] (zero extra dependencies).
 *
 * Also supports discovering an alternate RSS/Atom feed link from a blog or
 * Substack HTML homepage via [discoverFeedUrlFromHtml].
 */
object RssFeedParser {
    const val MAX_ENTRIES = 50
    private const val MAX_SUMMARY_CHARS = 280
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val FEED_MIME_TYPES =
        setOf(
            "application/rss+xml",
            "application/atom+xml",
            "application/xml",
            "text/xml",
        )

    /**
     * Parses an RSS 2.0, RDF/RSS 1.0, or Atom 1.0 XML document into a [ParsedRssFeed].
     *
     * Throws [RssFeedException] with [RssFeedErrorCode.PARSE_ERROR] when [xml] is
     * blank, malformed, or not a recognized RSS/Atom feed.
     */
    fun parse(
        xml: String,
        feedUrl: String,
    ): ParsedRssFeed {
        val trimmed = xml.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) {
            throw RssFeedException(RssFeedErrorCode.PARSE_ERROR, "Feed response is empty")
        }
        return try {
            val parser =
                XmlPullParserFactory
                    .newInstance()
                    .apply { isNamespaceAware = true }
                    .newPullParser()
            parser.setInput(StringReader(trimmed))
            parseRoot(parser, feedUrl)
        } catch (err: RssFeedException) {
            throw err
        } catch (err: XmlPullParserException) {
            throw RssFeedException(RssFeedErrorCode.PARSE_ERROR, "Malformed RSS/Atom XML", cause = err)
        } catch (err: IOException) {
            throw RssFeedException(RssFeedErrorCode.PARSE_ERROR, "Failed to read RSS/Atom XML", cause = err)
        }
    }

    /**
     * Looks up `<link rel="alternate" type="application/rss+xml|application/atom+xml" href="...">`
     * in an HTML page so pasting a blog or Substack URL can auto-discover its feed.
     */
    fun discoverFeedUrlFromHtml(
        html: String,
        baseUrl: String,
    ): String? {
        if (html.isBlank()) return null
        val doc = Jsoup.parse(html, baseUrl)
        val links = doc.select("link[rel][href]")
        for (link in links) {
            val relTokens = link.attr("rel").lowercase(Locale.US).split(WHITESPACE_REGEX)
            if ("alternate" !in relTokens) continue
            val type =
                link
                    .attr("type")
                    .substringBefore(';')
                    .trim()
                    .lowercase(Locale.US)
            if (type !in FEED_MIME_TYPES) continue
            val resolved = resolveHttpsUrl(link.attr("href"), baseUrl)
            if (resolved != null) return resolved
        }
        return null
    }

    private fun parseRoot(
        parser: XmlPullParser,
        feedUrl: String,
    ): ParsedRssFeed {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                return when (parser.name.lowercase(Locale.US)) {
                    "rss", "rdf" -> parseRssFeed(parser, feedUrl)
                    "feed" -> parseAtomFeed(parser, feedUrl)
                    else ->
                        throw RssFeedException(
                            RssFeedErrorCode.PARSE_ERROR,
                            "Unsupported XML root element: <${parser.name}>",
                        )
                }
            }
            event = parser.next()
        }
        throw RssFeedException(RssFeedErrorCode.PARSE_ERROR, "No XML root element found")
    }

    private fun parseRssFeed(
        parser: XmlPullParser,
        feedUrl: String,
    ): ParsedRssFeed {
        var title: String? = null
        var siteUrl: String? = null
        var description: String? = null
        val entries = mutableListOf<RssFeedEntry>()
        val seenUrls = hashSetOf<String>()

        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name.lowercase(Locale.US)) {
                    "item" -> {
                        parseRssItem(parser, feedUrl)?.let { entry ->
                            if (entries.size < MAX_ENTRIES && seenUrls.add(entry.url)) {
                                entries.add(entry)
                            }
                        }
                    }
                    "title" -> if (title == null) title = cleanPlainText(readElementText(parser))
                    "link" -> if (siteUrl == null) siteUrl = resolveHttpsUrl(readElementText(parser), feedUrl)
                    "description" -> if (description == null) description = cleanSummary(readElementText(parser))
                    "channel" -> Unit
                    else -> skipElement(parser)
                }
            }
            event = parser.next()
        }

        return ParsedRssFeed(
            feedUrl = feedUrl,
            title = title ?: hostFallbackTitle(feedUrl),
            siteUrl = siteUrl,
            description = description,
            entries = entries,
        )
    }

    private fun parseRssItem(
        parser: XmlPullParser,
        baseUrl: String,
    ): RssFeedEntry? {
        val builder = EntryBuilder()
        val itemDepth = parser.depth
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.depth == itemDepth) break
            if (event == XmlPullParser.START_TAG && parser.depth == itemDepth + 1) {
                readRssItemTag(parser, baseUrl, builder)
            }
            event = parser.next()
        }
        return builder.build()
    }

    private fun readRssItemTag(
        parser: XmlPullParser,
        baseUrl: String,
        builder: EntryBuilder,
    ) {
        when (parser.name.lowercase(Locale.US)) {
            "title" -> builder.title = cleanPlainText(readElementText(parser))
            "link" -> builder.url = resolveHttpsUrl(readElementText(parser), baseUrl) ?: builder.url
            "guid" -> {
                val raw = cleanPlainText(readElementText(parser))
                if (raw != null) {
                    builder.id = raw
                    if (builder.url == null) {
                        builder.url = resolveAbsoluteHttpsUrl(raw)
                    }
                }
            }
            "pubdate", "date" -> builder.publishedAt = cleanPlainText(readElementText(parser)) ?: builder.publishedAt
            "author", "creator" -> builder.author = cleanPlainText(readElementText(parser)) ?: builder.author
            "description" -> builder.summary = cleanSummary(readElementText(parser)) ?: builder.summary
            "encoded" -> if (builder.summary == null) builder.summary = cleanSummary(readElementText(parser))
            else -> skipElement(parser)
        }
    }

    private fun parseAtomFeed(
        parser: XmlPullParser,
        feedUrl: String,
    ): ParsedRssFeed {
        var title: String? = null
        var siteUrl: String? = null
        var description: String? = null
        val entries = mutableListOf<RssFeedEntry>()
        val seenUrls = hashSetOf<String>()

        val feedDepth = parser.depth
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.depth == feedDepth) break
            if (event == XmlPullParser.START_TAG && parser.depth == feedDepth + 1) {
                when (parser.name.lowercase(Locale.US)) {
                    "entry" -> {
                        parseAtomEntry(parser, feedUrl)?.let { entry ->
                            if (entries.size < MAX_ENTRIES && seenUrls.add(entry.url)) {
                                entries.add(entry)
                            }
                        }
                    }
                    "title" -> if (title == null) title = cleanPlainText(readElementText(parser))
                    "subtitle", "tagline" -> if (description == null) description = cleanSummary(readElementText(parser))
                    "link" -> {
                        val candidate = extractAtomAlternateLink(parser, feedUrl)
                        if (siteUrl == null && candidate != null) siteUrl = candidate
                        skipElement(parser)
                    }
                    else -> skipElement(parser)
                }
            }
            event = parser.next()
        }

        return ParsedRssFeed(
            feedUrl = feedUrl,
            title = title ?: hostFallbackTitle(feedUrl),
            siteUrl = siteUrl,
            description = description,
            entries = entries,
        )
    }

    private fun parseAtomEntry(
        parser: XmlPullParser,
        baseUrl: String,
    ): RssFeedEntry? {
        val builder = EntryBuilder()
        val entryDepth = parser.depth
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.depth == entryDepth) break
            if (event == XmlPullParser.START_TAG && parser.depth == entryDepth + 1) {
                readAtomEntryTag(parser, baseUrl, builder)
            }
            event = parser.next()
        }
        return builder.build()
    }

    private fun readAtomEntryTag(
        parser: XmlPullParser,
        baseUrl: String,
        builder: EntryBuilder,
    ) {
        when (parser.name.lowercase(Locale.US)) {
            "id" -> builder.id = cleanPlainText(readElementText(parser))
            "title" -> builder.title = cleanPlainText(readElementText(parser))
            "link" -> {
                val rel = parser.getAttributeValue(null, "rel")?.trim()?.lowercase(Locale.US)
                val href = resolveHttpsUrl(parser.getAttributeValue(null, "href"), baseUrl)
                if (href != null) {
                    if (rel.isNullOrEmpty() || rel == "alternate") {
                        builder.url = href
                    } else if (builder.fallbackUrl == null && rel != "self") {
                        builder.fallbackUrl = href
                    }
                }
                skipElement(parser)
            }
            "published" -> builder.publishedAt = cleanPlainText(readElementText(parser))
            "updated" -> if (builder.publishedAt == null) builder.publishedAt = cleanPlainText(readElementText(parser))
            "author" -> builder.author = readAtomAuthorName(parser) ?: builder.author
            "summary" -> builder.summary = cleanSummary(readElementText(parser)) ?: builder.summary
            "content" -> if (builder.summary == null) builder.summary = cleanSummary(readElementText(parser))
            else -> skipElement(parser)
        }
    }

    private fun readAtomAuthorName(parser: XmlPullParser): String? {
        val authorDepth = parser.depth
        var name: String? = null
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.depth == authorDepth) break
            if (event == XmlPullParser.START_TAG && parser.name.equals("name", ignoreCase = true)) {
                name = cleanPlainText(readElementText(parser))
            }
            event = parser.next()
        }
        return name
    }

    private fun extractAtomAlternateLink(
        parser: XmlPullParser,
        baseUrl: String,
    ): String? {
        val rel = parser.getAttributeValue(null, "rel")?.trim()?.lowercase(Locale.US)
        if (!rel.isNullOrEmpty() && rel != "alternate") return null
        return resolveHttpsUrl(parser.getAttributeValue(null, "href"), baseUrl)
    }

    private fun readElementText(parser: XmlPullParser): String {
        val startDepth = parser.depth
        val sb = StringBuilder()
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.depth == startDepth) break
            if (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT) {
                sb.append(parser.text.orEmpty())
            }
            event = parser.next()
        }
        return sb.toString()
    }

    private fun skipElement(parser: XmlPullParser) {
        val startDepth = parser.depth
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.depth == startDepth) break
            event = parser.next()
        }
    }

    private fun cleanPlainText(raw: String?): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val decoded = Jsoup.parse(text).text()
        return decoded.replace(WHITESPACE_REGEX, " ").trim().takeIf { it.isNotEmpty() }
    }

    private fun cleanSummary(raw: String?): String? {
        val cleaned = cleanPlainText(raw) ?: return null
        return if (cleaned.length <= MAX_SUMMARY_CHARS) {
            cleaned
        } else {
            "${cleaned.take(MAX_SUMMARY_CHARS - 1).trimEnd()}…"
        }
    }

    private fun resolveHttpsUrl(
        raw: String?,
        baseUrl: String,
    ): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.startsWith("javascript:", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true) ||
            trimmed.startsWith("mailto:", ignoreCase = true)
        ) {
            return null
        }
        val resolved = runCatching { URI(baseUrl).resolve(trimmed).toString() }.getOrNull() ?: return null
        return runCatching { WebArticleUrlNormalizer.normalize(resolved) }.getOrNull()
    }

    private fun resolveAbsoluteHttpsUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return runCatching { WebArticleUrlNormalizer.normalize(trimmed) }.getOrNull()
    }

    private fun hostFallbackTitle(feedUrl: String): String =
        runCatching { URI(feedUrl).host?.removePrefix("www.") }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: feedUrl

    private class EntryBuilder {
        var id: String? = null
        var title: String? = null
        var url: String? = null
        var fallbackUrl: String? = null
        var publishedAt: String? = null
        var author: String? = null
        var summary: String? = null

        fun build(): RssFeedEntry? {
            val resolvedUrl = url ?: fallbackUrl ?: resolveAbsoluteHttpsUrl(id) ?: return null
            val resolvedTitle = title ?: resolvedUrl
            val resolvedId = id ?: resolvedUrl
            return RssFeedEntry(
                id = resolvedId,
                title = resolvedTitle,
                url = resolvedUrl,
                publishedAt = publishedAt,
                author = author,
                summary = summary,
            )
        }
    }
}
