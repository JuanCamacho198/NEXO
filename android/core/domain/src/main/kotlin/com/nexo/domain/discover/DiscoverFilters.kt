package com.nexo.domain.discover

import com.nexo.domain.model.CatalogBook

/**
 * Language filter for Discover search and home rails.
 *
 * [iso639_1] is the 2-letter code sent to Gutendex (`&languages=es`) and Google
 * Books (`&langRestrict=es`); [iso639_2] is the 3-letter code sent to Open
 * Library (`&language=spa`). [ALL] represents no language restriction.
 */
enum class DiscoverLanguageFilter(
    val iso639_1: String?,
    val iso639_2: String?,
) {
    ALL(iso639_1 = null, iso639_2 = null),
    ES(iso639_1 = "es", iso639_2 = "spa"),
    EN(iso639_1 = "en", iso639_2 = "eng"),
    FR(iso639_1 = "fr", iso639_2 = "fre"),
    DE(iso639_1 = "de", iso639_2 = "ger"),
    PT(iso639_1 = "pt", iso639_2 = "por"),
    IT(iso639_1 = "it", iso639_2 = "ita"),
    ;

    companion object {
        /** Resolves an ISO-639-1 or ISO-639-2 code (case-insensitive) to a filter, defaulting to [ALL]. */
        fun fromCode(code: String?): DiscoverLanguageFilter {
            val normalized = code?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return ALL
            val primary = normalized.substringBefore('-').substringBefore('_')
            return entries.firstOrNull { it.iso639_1 == primary || it.iso639_2 == primary } ?: ALL
        }
    }
}

/**
 * Downloadable file-format filter applied client-side against
 * [CatalogBook.downloadOptions].
 */
enum class DiscoverFormatFilter(
    val formatKey: String?,
) {
    ALL(formatKey = null),
    EPUB(formatKey = "epub"),
    PDF(formatKey = "pdf"),
    HTML(formatKey = "html"),
    TXT(formatKey = "txt"),
}

/**
 * Media-type filter for Discover search results. [ALL] keeps every catalog
 * item, [BOOKS] hides audiobooks, and [AUDIOBOOKS] keeps only audiobook items.
 */
enum class DiscoverMediaTypeFilter {
    ALL,
    BOOKS,
    AUDIOBOOKS,
}

/**
 * Sort order for Discover search results and section views.
 * Not applied on idle home rails (each rail has its own fixed ordering).
 */
enum class DiscoverSortOrder {
    RELEVANCE,
    POPULAR,
    NEWEST,
}

/**
 * Immutable bundle of Discover filters (excluding [DiscoverSourceFilter], which
 * is tracked separately on [com.nexo.presentation.viewmodel.DiscoverUiState]).
 */
data class DiscoverFilters(
    val language: DiscoverLanguageFilter = DiscoverLanguageFilter.ALL,
    val downloadableOnly: Boolean = false,
    val format: DiscoverFormatFilter = DiscoverFormatFilter.ALL,
    val sort: DiscoverSortOrder = DiscoverSortOrder.RELEVANCE,
    val mediaType: DiscoverMediaTypeFilter = DiscoverMediaTypeFilter.ALL,
) {
    /** Number of filters that differ from their default value. */
    val activeCount: Int
        get() {
            var count = 0
            if (language != DiscoverLanguageFilter.ALL) count++
            if (downloadableOnly) count++
            if (format != DiscoverFormatFilter.ALL) count++
            if (sort != DiscoverSortOrder.RELEVANCE) count++
            if (mediaType != DiscoverMediaTypeFilter.ALL) count++
            return count
        }

    /** True when at least one filter is non-default. */
    val hasActiveFilters: Boolean
        get() = activeCount > 0
}

/** True when the book exposes at least one in-app downloadable option, direct download URL, or is an audiobook. */
fun CatalogBook.isDownloadable(): Boolean =
    downloadOptions.isNotEmpty() ||
        !downloadUrl.isNullOrBlank() ||
        mediaType == com.nexo.domain.model.CatalogMediaType.AUDIOBOOK

/** True when the book matches [filter]. */
fun CatalogBook.matchesMediaType(filter: DiscoverMediaTypeFilter): Boolean =
    when (filter) {
        DiscoverMediaTypeFilter.ALL -> true
        DiscoverMediaTypeFilter.BOOKS -> mediaType != com.nexo.domain.model.CatalogMediaType.AUDIOBOOK
        DiscoverMediaTypeFilter.AUDIOBOOKS -> mediaType == com.nexo.domain.model.CatalogMediaType.AUDIOBOOK
    }

/** True when the book offers a download option matching [format] (or [format] is [DiscoverFormatFilter.ALL]). */
fun CatalogBook.matchesFormat(format: DiscoverFormatFilter): Boolean {
    val key = format.formatKey ?: return true
    return downloadOptions.any { it.format.equals(key, ignoreCase = true) }
}

/**
 * Client-side language check used for providers that cannot filter server-side
 * (e.g. addons). Books that declare no languages are kept so sparse addon
 * metadata is not hidden; books with non-empty [CatalogBook.languages] must
 * match the requested ISO-639-1 or ISO-639-2 code.
 */
fun CatalogBook.matchesLanguage(languageCode: String?): Boolean {
    val filter = DiscoverLanguageFilter.fromCode(languageCode)
    if (filter == DiscoverLanguageFilter.ALL) return true
    if (languages.isEmpty()) return true
    return languages.any { raw ->
        val normalized =
            raw
                .trim()
                .lowercase()
                .substringBefore('-')
                .substringBefore('_')
        normalized == filter.iso639_1 || normalized == filter.iso639_2
    }
}

/** Applies the client-side downloadable, format, and media-type rules. */
fun List<CatalogBook>.applyClientFilters(filters: DiscoverFilters): List<CatalogBook> {
    if (!filters.downloadableOnly &&
        filters.format == DiscoverFormatFilter.ALL &&
        filters.mediaType == DiscoverMediaTypeFilter.ALL
    ) {
        return this
    }
    return filter { book ->
        (!filters.downloadableOnly || book.isDownloadable()) &&
            book.matchesFormat(filters.format) &&
            book.matchesMediaType(filters.mediaType)
    }
}
