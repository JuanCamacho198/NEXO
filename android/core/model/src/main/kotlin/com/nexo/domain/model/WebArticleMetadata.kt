package com.nexo.domain.model

import java.net.URI
import java.util.Locale

const val WEB_ARTICLE_SOURCE_ADDON_PREFIX = "web-article"
const val WEB_ARTICLE_WORDS_PER_MINUTE = 200
const val LIBRARY_FORMAT_FILTER_ARTICLES = "articles"

private val WHITESPACE_REGEX = Regex("""\s+""")

/**
 * Encodes web-article provenance + optional estimated reading minutes into the
 * existing [Book.sourceAddonId] column without requiring a destructive database
 * migration (mirrors Desktop's `web-article` / `web-article:<minutes>` contract).
 */
fun encodeWebArticleSourceAddonId(estimatedReadMinutes: Int?): String =
    if (estimatedReadMinutes != null && estimatedReadMinutes > 0) {
        "$WEB_ARTICLE_SOURCE_ADDON_PREFIX:$estimatedReadMinutes"
    } else {
        WEB_ARTICLE_SOURCE_ADDON_PREFIX
    }

/**
 * Estimates reading time in minutes at ~200 words per minute (ceiling, minimum 1 min).
 * Returns `null` when [wordCount] is zero or negative.
 */
fun estimateReadMinutesFromWordCount(wordCount: Int): Int? {
    if (wordCount <= 0) return null
    return maxOf(1, (wordCount + WEB_ARTICLE_WORDS_PER_MINUTE - 1) / WEB_ARTICLE_WORDS_PER_MINUTE)
}

/**
 * Estimates reading time in minutes from plain article text at ~200 words/min.
 */
fun estimateReadMinutesFromText(text: String): Int? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    val words = trimmed.split(WHITESPACE_REGEX).count { it.isNotEmpty() }
    return estimateReadMinutesFromWordCount(words)
}

/**
 * Returns [rawUrl] trimmed only when it is a valid `https://` URL with a
 * non-empty host and no whitespace. Rejects `http://`, `javascript:`, `file:`,
 * `content:`, `intent:`, and malformed URLs.
 */
fun safeHttpsUrlOrNull(rawUrl: String?): String? {
    val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (WHITESPACE_REGEX.containsMatchIn(trimmed)) return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
    if (host.startsWith('.') || host.endsWith('.')) return null
    return trimmed
}

/**
 * Returns the clean display hostname (without leading `www.`) for a safe
 * `https://` URL, or `null` when invalid.
 */
fun extractSourceDomain(rawUrl: String?): String? {
    val safeUrl = safeHttpsUrlOrNull(rawUrl) ?: return null
    return runCatching {
        URI(safeUrl)
            .host
            ?.lowercase(Locale.US)
            ?.removePrefix("www.")
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()
}

private fun Book.hasWebArticleProvenance(): Boolean {
    val addonId = sourceAddonId?.trim() ?: return false
    return addonId == WEB_ARTICLE_SOURCE_ADDON_PREFIX ||
        addonId.startsWith("$WEB_ARTICLE_SOURCE_ADDON_PREFIX:")
}

private fun Book.hasWebArticleTag(): Boolean {
    val rawTags = tags ?: return false
    return rawTags
        .split(',')
        .any { it.trim().equals(WEB_ARTICLE_SOURCE_ADDON_PREFIX, ignoreCase = true) }
}

/**
 * Identifies whether this library [Book] was saved from the web (HTML article
 * packaged to EPUB 3 or direct PDF URL).
 */
fun Book.isWebArticle(): Boolean = hasWebArticleProvenance() || hasWebArticleTag()

/**
 * Returns the validated `https://` original source URL for a saved web article,
 * or `null` for regular books or unsafe URLs.
 */
fun Book.webArticleSourceUrl(): String? {
    if (!isWebArticle()) return null
    return safeHttpsUrlOrNull(sourceItemId)
}

/**
 * Returns the display hostname (without `www.`) for this book's web article
 * source URL, or `null` when unavailable.
 */
fun Book.webArticleSourceDomain(): String? = extractSourceDomain(webArticleSourceUrl())

/**
 * Resolves the estimated reading time in minutes encoded in [Book.sourceAddonId]
 * (e.g. `web-article:7` -> `7`), or `null` when unavailable.
 */
fun Book.estimatedReadMinutes(): Int? {
    val addonId = sourceAddonId?.trim() ?: return null
    if (!addonId.startsWith("$WEB_ARTICLE_SOURCE_ADDON_PREFIX:")) return null
    val rawMinutes = addonId.substring(WEB_ARTICLE_SOURCE_ADDON_PREFIX.length + 1)
    return rawMinutes.toIntOrNull()?.takeIf { it > 0 }
}

/**
 * Formats a positive reading duration as the compact `~X min` badge label.
 */
fun formatEstimatedReadMinutes(minutes: Int): String = "~${minutes.coerceAtLeast(1)} min"
