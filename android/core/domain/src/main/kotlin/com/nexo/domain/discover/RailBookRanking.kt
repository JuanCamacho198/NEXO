package com.nexo.domain.discover

import com.nexo.domain.model.CatalogBook

/**
 * Reorders a rail's books for the active reader without ever dropping any book:
 * 1. Books NOT yet in the local library ([ownedSourceIds]) come before already-owned books.
 * 2. Within each group, books matching [preferredLang] (ISO 639-1, e.g. `"es"`, `"en"`)
 *    come before books in other languages.
 * 3. Relative order from the upstream source is preserved within each bucket (stable sort).
 */
fun rankRailBooksForUser(
    books: List<CatalogBook>,
    preferredLang: String?,
    ownedSourceIds: Set<String>,
): List<CatalogBook> {
    if (books.size <= 1) return books
    val normalizedLang = normalizeLanguageCode(preferredLang)
    if (normalizedLang == null && ownedSourceIds.isEmpty()) return books

    return books.sortedBy { book ->
        val isOwned = book.id in ownedSourceIds
        val matchesLang =
            normalizedLang != null &&
                book.languages.any { normalizeLanguageCode(it) == normalizedLang }
        when {
            !isOwned && matchesLang -> 0
            !isOwned -> 1
            matchesLang -> 2
            else -> 3
        }
    }
}

private fun normalizeLanguageCode(raw: String?): String? {
    val trimmed = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    val primary = trimmed.substringBefore('-').substringBefore('_')
    return when (primary) {
        "spa" -> "es"
        "eng" -> "en"
        "fra", "fre" -> "fr"
        "deu", "ger" -> "de"
        "ita" -> "it"
        "por" -> "pt"
        else -> primary
    }
}
