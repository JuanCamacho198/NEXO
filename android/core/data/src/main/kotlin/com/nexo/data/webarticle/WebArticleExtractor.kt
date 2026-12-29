package com.nexo.data.webarticle

import com.nexo.data.epub.XhtmlSanitizer
import com.nexo.data.epub.escapeXml
import com.nexo.data.metadata.MetadataSanitizer
import com.nexo.domain.model.estimateReadMinutesFromWordCount
import com.nexo.domain.webarticle.WebArticleErrorCode
import com.nexo.domain.webarticle.WebArticleException
import com.nexo.domain.webarticle.WebArticleUrlNormalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.util.Locale
import kotlin.math.min

data class ExtractedWebArticle(
    val sourceUrl: String,
    val title: String,
    val author: String?,
    val siteName: String?,
    val publishedDate: String?,
    val language: String?,
    val description: String?,
    val coverImageUrl: String?,
    val bodyXhtml: String,
    val imageUrls: List<String>,
    val textLength: Int,
    val wordCount: Int = 0,
    val estimatedReadMinutes: Int = 1,
)

private data class JsonLdMetadata(
    val title: String? = null,
    val author: String? = null,
    val description: String? = null,
    val language: String? = null,
    val publishedDate: String? = null,
    val siteName: String? = null,
    val coverImageUrl: String? = null,
    val articleBody: String? = null,
)

/**
 * Extracts a clean, reader-ready article from raw HTML using Jsoup:
 * 1. Parses JSON-LD (`application/ld+json`) + Open Graph / Twitter / meta tags.
 * 2. Prunes boilerplate (`nav`, `footer`, `aside`, ads, comments, scripts, forms).
 * 3. Scores content containers using Readability heuristics (text length,
 *    comma count, semantic tag/class weights, and link-density penalty).
 * 4. Falls back to JSON-LD `articleBody` (`Article`/`NewsArticle`/`BlogPosting`)
 *    when DOM extraction is empty or below [MIN_ARTICLE_TEXT_CHARS] (SPA/JS sites).
 * 5. Resolves relative `<a href>` and `<img src>` URLs via `absUrl`.
 * 6. Sanitizes output to valid XHTML through [XhtmlSanitizer].
 */
object WebArticleExtractor {
    private const val MIN_PARAGRAPH_CHARS = 25
    internal const val MIN_ARTICLE_TEXT_CHARS = 150
    private const val MAX_LENGTH_BONUS = 3.0
    private const val LENGTH_BONUS_DIVISOR = 100.0
    private const val GRANDPARENT_WEIGHT = 0.5
    private const val GREAT_GRANDPARENT_WEIGHT = 0.33
    private const val ARTICLE_TAG_WEIGHT = 25.0
    private const val MAIN_TAG_WEIGHT = 20.0
    private const val SECTION_TAG_WEIGHT = 10.0
    private const val DIV_TAG_WEIGHT = 5.0
    private const val POSITIVE_CLASS_WEIGHT = 25.0
    private const val NEGATIVE_CLASS_WEIGHT = -25.0
    private const val HIGH_LINK_DENSITY = 0.5
    private const val SHORT_LINK_BLOCK_CHARS = 200
    private const val MAX_COLLECTED_IMAGES = 50
    private const val SITE_SEPARATOR_MIN_LEFT = 8

    private val jsonParser = Json { ignoreUnknownKeys = true }

    private val PRIMARY_ARTICLE_JSON_LD_TYPES =
        setOf(
            "article",
            "newsarticle",
            "blogposting",
            "techarticle",
            "scholarlyarticle",
            "report",
        )

    private val ARTICLE_JSON_LD_TYPES = PRIMARY_ARTICLE_JSON_LD_TYPES + "webpage"

    private val PRUNE_TAGS_SELECTOR =
        "script, style, noscript, iframe, object, embed, form, input, button, select, textarea, " +
            "svg, canvas, template, dialog, nav, footer, aside, " +
            "[hidden], [aria-hidden=true], [role=navigation], [role=banner], [role=contentinfo], " +
            "[role=complementary], [role=search], [role=dialog]"

    private val UNLIKELY_CANDIDATES_REGEX =
        Regex(
            """banner|breadcrumbs|combx|comment|community|cover-wrap|disqus|extra|footer|gdpr|""" +
                """legends|menu|related|remark|replies|rss|shoutbox|sidebar|skyscraper|social|""" +
                """sponsor|supplemental|ad-break|agegate|pagination|pager|popup|yom-remote|""" +
                """cookie|consent|newsletter|subscribe|share|promo|advert|adsense|outbrain|taboola|widget""",
            RegexOption.IGNORE_CASE,
        )

    private val OK_MAYBE_CANDIDATE_REGEX =
        Regex("""and|article|body|column|content|main|shadow|post|entry|story|prose""", RegexOption.IGNORE_CASE)

    private val POSITIVE_CLASS_REGEX =
        Regex(
            """article|body|content|entry|h-entry|main|page|post|text|blog|story|prose|markdown""",
            RegexOption.IGNORE_CASE,
        )

    private val NEGATIVE_CLASS_REGEX =
        Regex(
            """hidden|^hid$|combx|comment|com-|contact|foot|footer|footnote|masthead|media|""" +
                """meta|outbrain|promo|related|scroll|share|shoutbox|sidebar|skyscraper|sponsor|""" +
                """shopping|tags|tool|widget|nav|menu|ad-|ads""",
            RegexOption.IGNORE_CASE,
        )

    private val HIDDEN_STYLE_REGEX =
        Regex("""display\s*:\s*none|visibility\s*:\s*hidden""", RegexOption.IGNORE_CASE)

    private val TITLE_SITE_SEPARATOR_REGEX = Regex("""\s+[|\-–—·•:]\s+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val BLANK_LINE_SPLIT_REGEX = Regex("""\r?\n\s*\r?\n+""")
    private val SINGLE_LINE_SPLIT_REGEX = Regex("""\r?\n+""")
    private val HTML_TAG_REGEX = Regex("""<(?:p|div|br|h[1-6]|blockquote|ul|ol|li)\b""", RegexOption.IGNORE_CASE)

    fun extract(
        html: String,
        sourceUrl: String,
    ): ExtractedWebArticle {
        val doc = Jsoup.parse(html, sourceUrl)
        val jsonLd = extractJsonLdMetadata(doc, sourceUrl)

        val siteName =
            cleanText(
                jsonLd.siteName
                    ?: metaContent(doc, "meta[property~=(?i)^og:site_name$]")
                    ?: metaContent(doc, "meta[name~=(?i)^application-name$]"),
            )
        val title = resolveTitle(doc, jsonLd, siteName, sourceUrl)
        val author = resolveAuthor(doc, jsonLd)
        val description =
            MetadataSanitizer.cleanDescription(
                jsonLd.description
                    ?: metaContent(doc, "meta[property~=(?i)^og:description$]")
                    ?: metaContent(doc, "meta[name~=(?i)^description$]")
                    ?: metaContent(doc, "meta[name~=(?i)^twitter:description$]"),
            )
        val language = resolveLanguage(doc, jsonLd)
        val publishedDate = resolvePublishedDate(doc, jsonLd)
        val coverImageUrl = resolveCoverImageUrl(doc, jsonLd, sourceUrl)

        val workingDoc = doc.clone()
        pruneNonContent(workingDoc)

        val winner = selectMainContentElement(workingDoc)
        val contentRoot = winner.clone()
        cleanSelectedContent(contentRoot, title)
        var imageUrls = resolveLinksAndImages(contentRoot, sourceUrl)

        val sanitizedDoc = XhtmlSanitizer.parseCleanedBody(contentRoot.html())
        var finalBodyXhtml = sanitizedDoc.body().html()
        var plainText =
            sanitizedDoc
                .body()
                .text()
                .replace(WHITESPACE_REGEX, " ")
                .trim()

        if (plainText.length < MIN_ARTICLE_TEXT_CHARS) {
            val fallbackBody = buildJsonLdFallbackBody(jsonLd.articleBody)
            if (fallbackBody != null && fallbackBody.second.length >= MIN_ARTICLE_TEXT_CHARS) {
                finalBodyXhtml = fallbackBody.first
                plainText = fallbackBody.second
                imageUrls = emptyList()
            } else {
                throw WebArticleException(
                    WebArticleErrorCode.NO_READABLE_CONTENT,
                    "Could not extract readable article content from this page",
                )
            }
        }

        val wordCount = countWords(plainText)
        val readMinutes = estimateReadMinutesFromWordCount(wordCount) ?: 1

        return ExtractedWebArticle(
            sourceUrl = sourceUrl,
            title = title,
            author = author,
            siteName = siteName,
            publishedDate = publishedDate,
            language = language,
            description = description,
            coverImageUrl = coverImageUrl,
            bodyXhtml = finalBodyXhtml,
            imageUrls = imageUrls,
            textLength = plainText.length,
            wordCount = wordCount,
            estimatedReadMinutes = readMinutes,
        )
    }

    /**
     * Looks up `<link rel="amphtml" href="...">` in [html] and returns its
     * normalized `https://` URL resolved against [baseUrl], or `null` when
     * absent, invalid, or identical to [baseUrl].
     */
    fun findAmpHtmlUrl(
        html: String,
        baseUrl: String,
    ): String? {
        val doc = Jsoup.parse(html, baseUrl)
        val links = doc.select("link[rel][href]")
        val normalizedBase = runCatching { WebArticleUrlNormalizer.normalize(baseUrl) }.getOrNull() ?: baseUrl
        for (link in links) {
            val relTokens = link.attr("rel").lowercase(Locale.US).split(WHITESPACE_REGEX)
            if ("amphtml" !in relTokens) continue
            val href = link.attr("href").trim()
            val resolved = resolveOptionalUrl(href, baseUrl) ?: continue
            if (!resolved.equals(normalizedBase, ignoreCase = true)) {
                return resolved
            }
        }
        return null
    }

    private fun buildJsonLdFallbackBody(rawArticleBody: String?): Pair<String, String>? {
        val trimmed = rawArticleBody?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val htmlFragment =
            if (HTML_TAG_REGEX.containsMatchIn(trimmed)) {
                trimmed
            } else {
                val paragraphs =
                    BLANK_LINE_SPLIT_REGEX
                        .split(trimmed)
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .ifEmpty {
                            SINGLE_LINE_SPLIT_REGEX
                                .split(trimmed)
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                        }
                if (paragraphs.isEmpty()) return null
                paragraphs.joinToString("\n") { paragraph ->
                    val normalized = paragraph.replace(WHITESPACE_REGEX, " ").trim()
                    "<p>${escapeXml(normalized)}</p>"
                }
            }
        val sanitizedBody = XhtmlSanitizer.parseCleanedBody(htmlFragment).body()
        val plainText = sanitizedBody.text().replace(WHITESPACE_REGEX, " ").trim()
        if (plainText.isEmpty()) return null
        return sanitizedBody.html() to plainText
    }

    private fun countWords(plainText: String): Int =
        plainText
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.split(WHITESPACE_REGEX)
            ?.count { it.isNotEmpty() }
            ?: 0

    private fun extractJsonLdMetadata(
        doc: Document,
        baseUrl: String,
    ): JsonLdMetadata {
        val scripts = doc.select("script[type~=(?i)^application/ld\\+json$]")
        val candidates = mutableListOf<JsonObject>()
        for (script in scripts) {
            val raw = script.data().trim()
            if (raw.isEmpty()) continue
            val root = runCatching { jsonParser.parseToJsonElement(raw) }.getOrNull() ?: continue
            collectArticleJsonObjects(root, candidates)
        }
        if (candidates.isEmpty()) return JsonLdMetadata()

        val sorted =
            candidates.sortedWith(
                compareByDescending<JsonObject> { hasNonEmptyArticleBody(it) }
                    .thenByDescending { isPrimaryArticleJsonObject(it) },
            )

        var merged = JsonLdMetadata()
        for (candidate in sorted) {
            val bodyCandidate =
                if (isPrimaryArticleJsonObject(candidate)) {
                    jsonString(candidate["articleBody"])?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    null
                }
            merged =
                merged.copy(
                    title = merged.title ?: cleanText(jsonString(candidate["headline"]) ?: jsonString(candidate["name"])),
                    author = merged.author ?: MetadataSanitizer.normalizeAuthor(extractJsonLdAuthor(candidate["author"])),
                    description = merged.description ?: cleanText(jsonString(candidate["description"])),
                    language = merged.language ?: cleanText(jsonString(candidate["inLanguage"])),
                    publishedDate = merged.publishedDate ?: cleanText(jsonString(candidate["datePublished"])),
                    siteName = merged.siteName ?: cleanText(extractJsonLdName(candidate["publisher"])),
                    coverImageUrl =
                        merged.coverImageUrl
                            ?: resolveOptionalUrl(extractJsonLdImageUrl(candidate["image"]), baseUrl),
                    articleBody = merged.articleBody ?: bodyCandidate,
                )
        }
        return merged
    }

    private fun collectArticleJsonObjects(
        element: JsonElement,
        out: MutableList<JsonObject>,
    ) {
        when (element) {
            is JsonObject -> {
                if (isArticleJsonObject(element)) {
                    out.add(element)
                }
                element["@graph"]?.let { graph -> collectArticleJsonObjects(graph, out) }
            }
            is JsonArray -> {
                for (item in element) {
                    collectArticleJsonObjects(item, out)
                }
            }
            else -> Unit
        }
    }

    private fun hasNonEmptyArticleBody(obj: JsonObject): Boolean = isPrimaryArticleJsonObject(obj) && !jsonString(obj["articleBody"]).isNullOrBlank()

    private fun isPrimaryArticleJsonObject(obj: JsonObject): Boolean = hasJsonLdTypeIn(obj, PRIMARY_ARTICLE_JSON_LD_TYPES)

    private fun isArticleJsonObject(obj: JsonObject): Boolean = hasJsonLdTypeIn(obj, ARTICLE_JSON_LD_TYPES)

    private fun hasJsonLdTypeIn(
        obj: JsonObject,
        allowed: Set<String>,
    ): Boolean {
        val typeEl = obj["@type"] ?: return false
        return when (typeEl) {
            is JsonPrimitive -> typeEl.contentOrNull?.lowercase(Locale.US) in allowed
            is JsonArray ->
                typeEl.any { item ->
                    (item as? JsonPrimitive)?.contentOrNull?.lowercase(Locale.US) in allowed
                }
            else -> false
        }
    }

    private fun extractJsonLdAuthor(element: JsonElement?): String? =
        when (element) {
            is JsonPrimitive -> element.contentOrNull
            is JsonObject -> jsonString(element["name"])
            is JsonArray ->
                element
                    .mapNotNull { extractJsonLdAuthor(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    .distinct()
                    .joinToString(", ")
                    .takeIf { it.isNotEmpty() }
            else -> null
        }

    private fun extractJsonLdName(element: JsonElement?): String? =
        when (element) {
            is JsonPrimitive -> element.contentOrNull
            is JsonObject -> jsonString(element["name"])
            else -> null
        }

    private fun extractJsonLdImageUrl(element: JsonElement?): String? =
        when (element) {
            is JsonPrimitive -> element.contentOrNull
            is JsonObject -> jsonString(element["url"]) ?: jsonString(element["contentUrl"])
            is JsonArray -> element.firstNotNullOfOrNull { extractJsonLdImageUrl(it) }
            else -> null
        }

    private fun jsonString(element: JsonElement?): String? = (element as? JsonPrimitive)?.contentOrNull

    private fun resolveTitle(
        doc: Document,
        jsonLd: JsonLdMetadata,
        siteName: String?,
        sourceUrl: String,
    ): String {
        val candidates =
            listOfNotNull(
                jsonLd.title,
                metaContent(doc, "meta[property~=(?i)^og:title$]"),
                metaContent(doc, "meta[name~=(?i)^twitter:title$]"),
                firstNonBlankText(doc, "article h1"),
                firstNonBlankText(doc, "main h1"),
                firstNonBlankText(doc, "h1"),
                stripSiteSuffix(doc.title(), siteName),
            )
        for (candidate in candidates) {
            val cleaned = cleanText(candidate)
            if (cleaned != null && !MetadataSanitizer.isJunkTitle(cleaned)) {
                return cleaned
            }
        }
        return hostFallbackTitle(sourceUrl)
    }

    private fun firstNonBlankText(
        doc: Document,
        selector: String,
    ): String? = doc.select(selector).firstNotNullOfOrNull { cleanText(it.text()) }

    private fun stripSiteSuffix(
        rawTitle: String?,
        siteName: String?,
    ): String? {
        val trimmed = cleanText(rawTitle) ?: return null
        if (!siteName.isNullOrBlank()) {
            val parts = TITLE_SITE_SEPARATOR_REGEX.split(trimmed)
            if (parts.size >= 2 && parts.last().equals(siteName, ignoreCase = true)) {
                val withoutSite = parts.dropLast(1).joinToString(" - ").trim()
                if (withoutSite.length >= SITE_SEPARATOR_MIN_LEFT) return withoutSite
            }
        }
        return trimmed
    }

    private fun hostFallbackTitle(sourceUrl: String): String =
        runCatching { URI(sourceUrl).host?.removePrefix("www.") }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "Web Article"

    private fun resolveAuthor(
        doc: Document,
        jsonLd: JsonLdMetadata,
    ): String? {
        val candidates =
            listOfNotNull(
                jsonLd.author,
                metaContent(doc, "meta[name~=(?i)^author$]"),
                metaContent(doc, "meta[property~=(?i)^article:author$]"),
                metaContent(doc, "meta[name~=(?i)^dc\\.creator$]"),
                doc.selectFirst("[rel=author]")?.text(),
                doc.selectFirst(".byline, [itemprop=author] [itemprop=name], [itemprop=author]")?.text(),
            )
        for (candidate in candidates) {
            // Skip profile URLs that some sites place in article:author.
            val trimmed = candidate.trim()
            if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
                continue
            }
            val cleaned =
                trimmed
                    .removePrefix("By ")
                    .removePrefix("by ")
                    .removePrefix("Por ")
                    .removePrefix("por ")
            MetadataSanitizer.normalizeAuthor(cleaned)?.let { return it }
        }
        return null
    }

    private fun resolveLanguage(
        doc: Document,
        jsonLd: JsonLdMetadata,
    ): String? {
        val raw =
            jsonLd.language
                ?: doc.selectFirst("html")?.attr("lang")
                ?: doc.selectFirst("html")?.attr("xml:lang")
                ?: metaContent(doc, "meta[property~=(?i)^og:locale$]")
        val cleaned = cleanText(raw) ?: return null
        val normalized = cleaned.replace('_', '-').substringBefore('-').lowercase(Locale.US)
        return normalized.takeIf { it.length in 2..3 && it.all(Char::isLetter) }
    }

    private fun resolvePublishedDate(
        doc: Document,
        jsonLd: JsonLdMetadata,
    ): String? {
        val raw =
            jsonLd.publishedDate
                ?: metaContent(doc, "meta[property~=(?i)^article:published_time$]")
                ?: metaContent(doc, "meta[name~=(?i)^publish-?date$]")
                ?: doc.selectFirst("time[datetime]")?.attr("datetime")
        return cleanText(raw)?.take(10)?.takeIf { it.length >= 4 }
    }

    private fun resolveCoverImageUrl(
        doc: Document,
        jsonLd: JsonLdMetadata,
        baseUrl: String,
    ): String? {
        val candidates =
            listOfNotNull(
                jsonLd.coverImageUrl,
                metaContent(doc, "meta[property~=(?i)^og:image:secure_url$]"),
                metaContent(doc, "meta[property~=(?i)^og:image$]"),
                metaContent(doc, "meta[name~=(?i)^twitter:image$]"),
            )
        return candidates.firstNotNullOfOrNull { resolveOptionalUrl(it, baseUrl) }
    }

    private fun pruneNonContent(doc: Document) {
        doc.select(PRUNE_TAGS_SELECTOR).remove()

        val toRemove = mutableListOf<Element>()
        for (el in doc.body().allElements) {
            if (el === doc.body()) continue
            val style = el.attr("style")
            if (style.isNotEmpty() && HIDDEN_STYLE_REGEX.containsMatchIn(style)) {
                toRemove.add(el)
                continue
            }
            val matchString = "${el.className()} ${el.id()}"
            if (matchString.isNotBlank() &&
                UNLIKELY_CANDIDATES_REGEX.containsMatchIn(matchString) &&
                !OK_MAYBE_CANDIDATE_REGEX.containsMatchIn(matchString) &&
                !el.tagName().equals("article", ignoreCase = true) &&
                !el.tagName().equals("main", ignoreCase = true)
            ) {
                toRemove.add(el)
            }
        }
        toRemove.forEach { el ->
            if (el.parent() != null) el.remove()
        }
    }

    private fun selectMainContentElement(doc: Document): Element {
        val scores = linkedMapOf<Element, Double>()
        val contentBlocks = doc.body().select("p, pre, blockquote, li")

        for (block in contentBlocks) {
            val text = block.text().trim()
            if (text.length < MIN_PARAGRAPH_CHARS) continue

            val commas = text.count { it == ',' || it == '，' }
            val lengthBonus = min(text.length.toDouble() / LENGTH_BONUS_DIVISOR, MAX_LENGTH_BONUS)
            val blockScore = 1.0 + commas + lengthBonus

            val parent = block.parent() ?: continue
            addCandidateScore(scores, parent, blockScore)
            val grandParent = parent.parent()
            if (grandParent != null && grandParent !== doc) {
                addCandidateScore(scores, grandParent, blockScore * GRANDPARENT_WEIGHT)
                val greatGrandParent = grandParent.parent()
                if (greatGrandParent != null && greatGrandParent !== doc) {
                    addCandidateScore(scores, greatGrandParent, blockScore * GREAT_GRANDPARENT_WEIGHT)
                }
            }
        }

        val bestCandidate =
            scores.entries
                .filter { (el, _) -> el !== doc && !el.tagName().equals("html", ignoreCase = true) }
                .maxByOrNull { (el, rawScore) ->
                    val linkDensity = computeLinkDensity(el)
                    rawScore * (1.0 - linkDensity)
                }?.key

        return bestCandidate
            ?: doc.selectFirst("article")
            ?: doc.selectFirst("main, [role=main]")
            ?: doc.body()
    }

    private fun addCandidateScore(
        scores: MutableMap<Element, Double>,
        element: Element,
        delta: Double,
    ) {
        if (!scores.containsKey(element)) {
            scores[element] = baseElementScore(element)
        }
        scores[element] = (scores[element] ?: 0.0) + delta
    }

    private fun baseElementScore(element: Element): Double {
        val tagScore =
            when (element.tagName().lowercase(Locale.US)) {
                "article" -> ARTICLE_TAG_WEIGHT
                "main" -> MAIN_TAG_WEIGHT
                "section" -> SECTION_TAG_WEIGHT
                "div" -> DIV_TAG_WEIGHT
                else -> 0.0
            }
        val classAndId = "${element.className()} ${element.id()}"
        var classWeight = 0.0
        if (POSITIVE_CLASS_REGEX.containsMatchIn(classAndId)) classWeight += POSITIVE_CLASS_WEIGHT
        if (NEGATIVE_CLASS_REGEX.containsMatchIn(classAndId)) classWeight += NEGATIVE_CLASS_WEIGHT
        return tagScore + classWeight
    }

    private fun computeLinkDensity(element: Element): Double {
        val totalLen = element.text().length
        if (totalLen == 0) return 0.0
        val linkLen = element.select("a").sumOf { it.text().length }
        return (linkLen.toDouble() / totalLen.toDouble()).coerceIn(0.0, 1.0)
    }

    private fun cleanSelectedContent(
        root: Element,
        title: String,
    ) {
        // Remove nested high-link-density widgets/sidebars that survived pruning.
        val removableBlocks =
            root.select("div, section, ul, ol").filter { el ->
                el !== root &&
                    el.text().length < SHORT_LINK_BLOCK_CHARS &&
                    el.select("img").isEmpty() &&
                    computeLinkDensity(el) > HIGH_LINK_DENSITY
            }
        removableBlocks.forEach { el -> if (el.parent() != null) el.remove() }

        // Deduplicate the first H1 when it matches the extracted article title.
        val firstH1 = root.selectFirst("h1")
        if (firstH1 != null && normalizeForComparison(firstH1.text()) == normalizeForComparison(title)) {
            firstH1.remove()
        }

        // Strip empty paragraphs/divs that have no media.
        for (el in root.select("p, div, section, header")) {
            if (el !== root && el.text().isBlank() && el.select("img, pre, table, hr").isEmpty()) {
                el.remove()
            }
        }
    }

    private fun resolveLinksAndImages(
        root: Element,
        baseUrl: String,
    ): List<String> {
        for (link in root.select("a[href]")) {
            val rawHref = link.attr("href").trim()
            if (rawHref.startsWith("#")) continue
            val resolved = resolveOptionalUrl(link.absUrl("href").ifBlank { rawHref }, baseUrl)
            if (resolved != null) {
                link.attr("href", resolved)
            } else if (rawHref.startsWith("mailto:", ignoreCase = true)) {
                link.attr("href", rawHref)
            } else {
                link.removeAttr("href")
            }
        }

        val collectedImages = linkedSetOf<String>()
        for (img in root.select("img")) {
            val rawSrc = pickBestImageSource(img)
            val resolved = rawSrc?.let { resolveOptionalUrl(it, baseUrl) }
            if (resolved != null) {
                img.attr("src", resolved)
                if (collectedImages.size < MAX_COLLECTED_IMAGES) {
                    collectedImages.add(resolved)
                }
            } else {
                img.remove()
            }
        }
        return collectedImages.toList()
    }

    private fun pickBestImageSource(img: Element): String? {
        val candidates =
            listOf(
                img.attr("data-src"),
                img.attr("data-original"),
                img.attr("data-lazy-src"),
                img.attr("src"),
                firstSrcsetCandidate(img.attr("data-srcset")),
                firstSrcsetCandidate(img.attr("srcset")),
            )
        for (candidate in candidates) {
            val trimmed = candidate.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("data:", ignoreCase = true)) continue
            return trimmed
        }
        return null
    }

    private fun firstSrcsetCandidate(srcset: String): String {
        if (srcset.isBlank()) return ""
        return srcset
            .split(',')
            .firstOrNull()
            ?.trim()
            ?.substringBefore(' ')
            .orEmpty()
    }

    internal fun resolveOptionalUrl(
        raw: String?,
        baseUrl: String,
    ): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.startsWith("data:", ignoreCase = true) ||
            trimmed.startsWith("javascript:", ignoreCase = true) ||
            trimmed.startsWith("mailto:", ignoreCase = true)
        ) {
            return null
        }
        val resolved =
            runCatching { URI(baseUrl).resolve(trimmed).toString() }.getOrNull() ?: return null
        return runCatching { WebArticleUrlNormalizer.normalize(resolved) }.getOrNull()
    }

    private fun metaContent(
        doc: Document,
        selector: String,
    ): String? =
        doc
            .selectFirst(selector)
            ?.attr("content")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun cleanText(raw: String?): String? =
        raw
            ?.replace(WHITESPACE_REGEX, " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun normalizeForComparison(text: String): String =
        text
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .lowercase(Locale.ROOT)
}
