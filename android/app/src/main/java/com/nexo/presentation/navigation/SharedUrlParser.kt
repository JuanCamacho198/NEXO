package com.nexo.presentation.navigation

import android.content.Intent
import com.nexo.domain.webarticle.WebArticleUrlNormalizer

/**
 * Extracts and normalizes a web article URL from Android Share Sheet
 * (`ACTION_SEND`, `text/plain`) payloads shared by browsers and social apps
 * (Chrome, X, Reddit, Substack, etc.).
 */
object SharedUrlParser {
    private val URL_CANDIDATE_REGEX = Regex("""https?://[^\s<>"'`]+""", RegexOption.IGNORE_CASE)
    private val TRAILING_PUNCTUATION = setOf('.', ',', ';', ':', '!', '?', '»', '”', '"', '\'', '>', ']')

    fun extractFromIntent(intent: Intent?): String? {
        if (intent == null || intent.action != Intent.ACTION_SEND) return null
        val mimeType = intent.type ?: return null
        if (!mimeType.startsWith("text/", ignoreCase = true)) return null
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        return extractUrl(sharedText = sharedText, subject = subject)
    }

    /**
     * Pure JVM parser: finds the first HTTP(S) URL in [sharedText] (falling back
     * to [subject]), trims unbalanced trailing punctuation, and normalizes to
     * `https://` via [WebArticleUrlNormalizer].
     */
    fun extractUrl(
        sharedText: String?,
        subject: String? = null,
    ): String? {
        findFirstValidUrl(sharedText)?.let { return it }
        return findFirstValidUrl(subject)
    }

    private fun findFirstValidUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        for (match in URL_CANDIDATE_REGEX.findAll(raw)) {
            val cleaned = trimTrailingNoise(match.value)
            val normalized = runCatching { WebArticleUrlNormalizer.normalize(cleaned) }.getOrNull()
            if (normalized != null) return normalized
        }
        return null
    }

    private fun trimTrailingNoise(candidate: String): String {
        var result = candidate
        while (result.isNotEmpty()) {
            val last = result.last()
            when {
                last in TRAILING_PUNCTUATION -> result = result.dropLast(1)
                last == ')' && result.count { it == ')' } > result.count { it == '(' } -> {
                    result = result.dropLast(1)
                }
                else -> break
            }
        }
        return result
    }
}
