package com.nexo.domain.cover

import java.util.Locale

/** Outcome of a 1-tap Open Library cover lookup for a library book. */
sealed interface FindBookCoverResult {
    data class Updated(
        val coverPath: String,
    ) : FindBookCoverResult

    data object NotFound : FindBookCoverResult
}

/**
 * Queries Open Library by ISBN and/or title + author, downloads the first valid
 * cover image, persists it into account-scoped cover storage, and updates the
 * book row in the local library.
 */
interface BookCoverEnricher {
    suspend fun findAndSaveCover(
        bookId: String,
        userId: String,
        title: String,
        author: String?,
        isbn13: String?,
    ): Result<FindBookCoverResult>
}

/**
 * True when [coverPath] points to a real raster cover on disk or remote URL.
 * Books without a cover or with an auto-generated typographic `.svg`
 * placeholder return `false` so the 1-tap "Find cover" action is surfaced.
 */
fun hasRealBookCover(coverPath: String?): Boolean {
    val trimmed = coverPath?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val withoutQuery = trimmed.substringBefore('?').substringBefore('#')
    return !withoutQuery.lowercase(Locale.US).endsWith(".svg")
}
