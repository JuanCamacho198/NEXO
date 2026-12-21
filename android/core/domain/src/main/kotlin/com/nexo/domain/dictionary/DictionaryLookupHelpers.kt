package com.nexo.domain.dictionary

import com.nexo.domain.model.DictionaryWord
import com.nexo.domain.translation.TranslationPolicy
import java.util.Locale

private val PORTUGUESE_CHARS = Regex("[ãõç]")
private val FRENCH_CHARS = Regex("[œæèêàù]")
private val GERMAN_CHARS = Regex("[ßäö]")
private val SPANISH_EXCLUSIVE_CHARS = Regex("[ñ¿¡]")
private val SPANISH_LEAD_ARTICLES = Regex("^(?:el|la|los|las|un|una|del|al)\\s+")
private val ENGLISH_LEAD_ARTICLES = Regex("^(?:the|an|this|that|these|those)\\s+")

/**
 * Lightweight local language detector for a single word, quote, or book title.
 *
 * Combines distinctive diacritic/script heuristics with [TranslationPolicy.guessSourceLanguage]
 * so single Spanish/Portuguese/French/German words (e.g. `"estratégicos"`) and short titles
 * (e.g. `"El arte de la guerra"`) resolve reliably without network round-trips.
 */
fun detectWordTextLanguage(text: String?): String? {
    val trimmed = text?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val lower = trimmed.lowercase(Locale.ROOT)

    if (PORTUGUESE_CHARS.containsMatchIn(lower)) return "pt"
    if (FRENCH_CHARS.containsMatchIn(lower)) return "fr"
    if (GERMAN_CHARS.containsMatchIn(lower)) return "de"
    if (SPANISH_EXCLUSIVE_CHARS.containsMatchIn(lower)) return "es"

    TranslationPolicy.guessSourceLanguage(lower, fallback = null)?.let { return it }

    if (SPANISH_LEAD_ARTICLES.containsMatchIn(lower)) return "es"
    if (ENGLISH_LEAD_ARTICLES.containsMatchIn(lower)) return "en"
    return null
}

/**
 * Resolves the best-known 2-letter language code for [word] following the priority cascade:
 * 1. Manual per-book translation source language
 * 2. Book metadata language
 * 3. Local text detection on `word.quote`, `word.sourceBookTitle`, then `word.word`
 * 4. Account-level source language preference
 */
fun resolveWordLanguage(
    word: DictionaryWord,
    manualBookSourceLanguage: String? = null,
    bookMetadataLanguage: String? = null,
    accountSourceLanguage: String? = null,
): String? {
    normalizeOptionalLanguage(manualBookSourceLanguage)?.let { return it }
    normalizeOptionalLanguage(bookMetadataLanguage)?.let { return it }
    detectWordTextLanguage(word.quote)?.let { return it }
    detectWordTextLanguage(word.sourceBookTitle)?.let { return it }
    detectWordTextLanguage(word.word)?.let { return it }
    normalizeOptionalLanguage(accountSourceLanguage)?.let { return it }
    return null
}

/**
 * Computes a smart `(source, target)` translation language pair.
 *
 * - When [detectedSource] is known and equals [targetLanguage] (e.g. a Spanish word
 *   when the reader's target is Spanish), keeps `source = detectedSource` and flips
 *   target to `"en"` (or `"es"` if source is `"en"`), avoiding broken `EN -> ES` or `ES -> ES`.
 * - When [detectedSource] is unknown (`null`), falls back to `(if (target == "en") "es" else "en") to target`.
 */
fun resolveSmartTranslationPair(
    detectedSource: String?,
    targetLanguage: String,
    defaultLanguage: String = "en",
    defaultTargetLanguage: String = "es",
): Pair<String, String> {
    val target = normalizeOptionalLanguage(targetLanguage) ?: defaultTargetLanguage
    val source = normalizeOptionalLanguage(detectedSource)
    if (source != null) {
        if (source == target) {
            val flippedTarget = if (source == defaultLanguage) defaultTargetLanguage else defaultLanguage
            return source to flippedTarget
        }
        return source to target
    }
    val fallbackSource = if (target == defaultLanguage) defaultTargetLanguage else defaultLanguage
    return fallbackSource to target
}

/**
 * Generates ordered base-form (lemma) candidates for an inflected single word,
 * used as a fallback when an exact Wiktionary lookup returns empty (e.g. `"estratégicos"` -> `"estratégico"`).
 */
fun lemmaCandidates(
    word: String,
    language: String?,
): List<String> {
    val trimmed = word.trim().lowercase(Locale.ROOT)
    if (trimmed.length < 4 || trimmed.any { it.isWhitespace() }) return emptyList()

    val lang = normalizeOptionalLanguage(language)
    val candidates = mutableListOf<String>()

    when (lang) {
        "es", null -> {
            if (trimmed.endsWith("ces") && trimmed.length >= 5) {
                candidates += trimmed.dropLast(3) + "z"
            }
            if (trimmed.endsWith("os") && trimmed.length >= 4) {
                candidates += trimmed.dropLast(1)
            }
            if (trimmed.endsWith("as") && trimmed.length >= 4) {
                candidates += trimmed.dropLast(1)
                candidates += trimmed.dropLast(2) + "o"
            }
            if (trimmed.endsWith("es") && trimmed.length >= 4) {
                candidates += trimmed.dropLast(2)
            }
            if (trimmed.endsWith("s") && trimmed.length >= 4) {
                candidates += trimmed.dropLast(1)
            }
            if (trimmed.endsWith("a") && trimmed.length >= 4) {
                candidates += trimmed.dropLast(1) + "o"
            }
        }
        "en" -> {
            if (trimmed.endsWith("ies") && trimmed.length >= 5) {
                candidates += trimmed.dropLast(3) + "y"
            }
            if (trimmed.endsWith("es") && trimmed.length >= 4) {
                candidates += trimmed.dropLast(2)
            }
            if (trimmed.endsWith("s") && trimmed.length >= 4) {
                candidates += trimmed.dropLast(1)
            }
            if (trimmed.endsWith("ed") && trimmed.length >= 5) {
                candidates += trimmed.dropLast(2)
                candidates += trimmed.dropLast(1)
            }
            if (trimmed.endsWith("ing") && trimmed.length >= 6) {
                candidates += trimmed.dropLast(3)
                candidates += trimmed.dropLast(3) + "e"
            }
        }
        "fr", "pt", "it" -> {
            if (trimmed.endsWith("as") && trimmed.length >= 4) {
                candidates += trimmed.dropLast(1)
                candidates += trimmed.dropLast(2) + "o"
            }
            if (trimmed.endsWith("es") && trimmed.length >= 4) {
                candidates += trimmed.dropLast(2)
                candidates += trimmed.dropLast(1)
            }
            if (trimmed.endsWith("s") && trimmed.length >= 4) {
                candidates += trimmed.dropLast(1)
            }
        }
    }

    return candidates
        .distinct()
        .filter { it != trimmed && it.length >= 3 }
}

private fun normalizeOptionalLanguage(tag: String?): String? =
    TranslationPolicy.normalizeLanguage(tag, fallback = "").takeIf { it.isNotEmpty() }
