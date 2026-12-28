package com.nexo.domain.discover

import com.nexo.domain.model.CatalogBook

/**
 * Collapses duplicate catalog editions sharing the same normalized title while
 * preserving relevance order. If an earlier duplicate has no cover and a later
 * duplicate has one (and ownership matches when [ownedSourceIds] is supplied),
 * the covered edition replaces it in place.
 */
fun deduplicateCatalogBooksByTitle(
    books: List<CatalogBook>,
    ownedSourceIds: Set<String> = emptySet(),
): List<CatalogBook> {
    if (books.size <= 1) return books
    val deduped = ArrayList<CatalogBook>(books.size)
    val indexByTitle = HashMap<String, Int>(books.size)
    for (book in books) {
        val key = normalizeTitle(book.title).ifEmpty { book.id }
        val existingIdx = indexByTitle[key]
        if (existingIdx == null) {
            indexByTitle[key] = deduped.size
            deduped += book
        } else {
            val existing = deduped[existingIdx]
            val existingHasCover = !existing.coverUrl.isNullOrBlank()
            val candidateHasCover = !book.coverUrl.isNullOrBlank()
            if (
                !existingHasCover &&
                candidateHasCover &&
                (existing.id in ownedSourceIds) == (book.id in ownedSourceIds)
            ) {
                deduped[existingIdx] = book
            }
        }
    }
    return deduped
}

/**
 * Reorders a rail's books for the active reader without ever dropping all books:
 * 1. Books NOT yet in the local library ([ownedSourceIds]) come before already-owned books.
 * 2. Within each group, books matching [preferredLang] (ISO 639-1, e.g. `"es"`, `"en"`)
 *    come before books in other languages.
 * 3. Relative order from the upstream source is preserved within each bucket (stable sort).
 * 4. Duplicate editions sharing the same normalized title are collapsed, keeping the
 *    highest-ranked (and covered) edition.
 */
fun rankRailBooksForUser(
    books: List<CatalogBook>,
    preferredLang: String?,
    ownedSourceIds: Set<String>,
): List<CatalogBook> {
    if (books.size <= 1) return books
    val normalizedLang = normalizeLanguageCode(preferredLang)
    val ranked =
        if (normalizedLang == null && ownedSourceIds.isEmpty()) {
            books
        } else {
            books.sortedBy { book ->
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

    return deduplicateCatalogBooksByTitle(ranked, ownedSourceIds)
}

private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}\\s]+")
private val WHITESPACE_REGEX = Regex("\\s+")

private fun normalizeTitle(title: String): String =
    title
        .lowercase()
        .replace(NON_ALNUM_REGEX, " ")
        .replace(WHITESPACE_REGEX, " ")
        .trim()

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
