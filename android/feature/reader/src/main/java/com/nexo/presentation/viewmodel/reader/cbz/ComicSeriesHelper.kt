package com.nexo.presentation.viewmodel.reader.cbz

import com.nexo.data.cbz.NaturalOrderComparator
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookFormat

/** Parsed series name and optional numeric volume index inferred from a comic title. */
data class ParsedComicSeries(
    val seriesKey: String,
    val displayName: String,
    val volumeNumber: Float?,
)

/** A comic series grouped with its volumes ordered for sequential reading. */
data class ComicSeriesGroup(
    val seriesName: String,
    val volumes: List<Book>,
)

private val HASH_NUMBER_REGEX = Regex("^(.+?)\\s*#\\s*(\\d+(?:\\.\\d+)?)(?:\\b.*)?$")
private val LABELED_VOLUME_REGEX =
    Regex(
        "^(.+?)[\\s\\-–—:,]+(?:vol(?:ume)?\\.?|tomo|t\\.?|v|ch(?:apter)?\\.?|cap(?:[ií]tulo)?\\.?)\\s*(\\d+(?:\\.\\d+)?)(?:\\b.*)?$",
        RegexOption.IGNORE_CASE,
    )
private val TRAILING_NUMBER_REGEX = Regex("^(.+?)[\\s\\-–—]+(\\d+(?:\\.\\d+)?)$")
private val MULTI_WHITESPACE_REGEX = Regex("\\s+")

/**
 * Extracts a normalized series name and optional volume number from [title].
 *
 * Recognizes common comic/manga naming conventions such as:
 * - `"One Piece #12"` or `"One Piece #12 — Romance Dawn"`
 * - `"Berserk Vol. 04"`, `"Naruto Tomo 3"`, `"Vagabond v02"`, `"Chainsaw Man Ch. 10.5"`
 * - `"Akira 02"` or `"Akira - 02"`
 */
fun parseComicSeriesFromTitle(title: String): ParsedComicSeries? {
    val cleaned = title.trim()
    if (cleaned.isEmpty()) return null

    val match =
        HASH_NUMBER_REGEX.matchEntire(cleaned)
            ?: LABELED_VOLUME_REGEX.matchEntire(cleaned)
            ?: TRAILING_NUMBER_REGEX.matchEntire(cleaned)
            ?: return null

    val rawSeries =
        match.groupValues[1]
            .trim()
            .trimEnd('-', '–', '—', ':', '#')
            .trim()
    if (rawSeries.isEmpty()) return null

    val volumeNumber = match.groupValues[2].toFloatOrNull()
    return ParsedComicSeries(
        seriesKey = normalizeSeriesKey(rawSeries),
        displayName = rawSeries,
        volumeNumber = volumeNumber,
    )
}

/**
 * Finds the next comic volume in [libraryBooks] that belongs to the same series as [currentBook].
 *
 * Resolution order:
 * 1. Explicit [Book.series] & [Book.seriesIndex] when present.
 * 2. Series + volume number parsed from [Book.title] via [parseComicSeriesFromTitle].
 * 3. Natural-order title sorting ([NaturalOrderComparator]) when volumes share a series without
 *    explicit numeric indices.
 *
 * Returns `null` if [currentBook] has no detectable series or is already the last volume.
 */
fun findNextComicVolume(
    currentBook: Book,
    libraryBooks: List<Book>,
): Book? {
    val currentMeta = resolveSeriesMeta(currentBook) ?: return null

    val sameSeries =
        buildList {
            var sawCurrent = false
            for (book in libraryBooks) {
                if (!book.isComicBook()) continue
                val meta = resolveSeriesMeta(book) ?: continue
                if (meta.seriesKey == currentMeta.seriesKey) {
                    add(book to meta)
                    if (book.id == currentBook.id) sawCurrent = true
                }
            }
            if (!sawCurrent) {
                add(currentBook to currentMeta)
            }
        }.distinctBy { it.first.id }

    if (sameSeries.size < 2) return null

    val sorted =
        sameSeries.sortedWith { (bookA, metaA), (bookB, metaB) ->
            compareSeriesEntries(bookA, metaA, bookB, metaB)
        }

    val currentPos = sorted.indexOfFirst { it.first.id == currentBook.id }
    if (currentPos < 0 || currentPos >= sorted.lastIndex) return null
    return sorted[currentPos + 1].first
}

/** Groups comic books in [libraryBooks] by series, ordering volumes within each series. */
fun groupComicsBySeries(libraryBooks: List<Book>): List<ComicSeriesGroup> {
    val buckets = LinkedHashMap<String, MutableList<Pair<Book, ParsedComicSeries>>>()
    for (book in libraryBooks) {
        if (!book.isComicBook()) continue
        val meta = resolveSeriesMeta(book) ?: continue
        buckets.getOrPut(meta.seriesKey) { mutableListOf() }.add(book to meta)
    }

    return buckets.values
        .map { entries ->
            val sorted =
                entries
                    .distinctBy { it.first.id }
                    .sortedWith { (bookA, metaA), (bookB, metaB) ->
                        compareSeriesEntries(bookA, metaA, bookB, metaB)
                    }
            ComicSeriesGroup(
                seriesName = sorted.first().second.displayName,
                volumes = sorted.map { it.first },
            )
        }.sortedWith(compareBy(NaturalOrderComparator) { it.seriesName })
}

private fun Book.isComicBook(): Boolean = format.equals(BookFormat.CBZ.id, ignoreCase = true)

private fun resolveSeriesMeta(book: Book): ParsedComicSeries? {
    val explicitSeries = book.series?.trim()?.takeIf { it.isNotEmpty() }
    val parsed = parseComicSeriesFromTitle(book.title)
    if (explicitSeries != null) {
        return ParsedComicSeries(
            seriesKey = normalizeSeriesKey(explicitSeries),
            displayName = explicitSeries,
            volumeNumber = book.seriesIndex ?: parsed?.volumeNumber,
        )
    }
    return parsed?.let {
        if (book.seriesIndex != null) it.copy(volumeNumber = book.seriesIndex) else it
    }
}

private fun compareSeriesEntries(
    bookA: Book,
    metaA: ParsedComicSeries,
    bookB: Book,
    metaB: ParsedComicSeries,
): Int {
    val idxA = metaA.volumeNumber
    val idxB = metaB.volumeNumber
    if (idxA != null && idxB != null && idxA != idxB) {
        return idxA.compareTo(idxB)
    }
    val titleCmp = NaturalOrderComparator.compare(bookA.title, bookB.title)
    if (titleCmp != 0) return titleCmp
    return bookA.id.compareTo(bookB.id)
}

private fun normalizeSeriesKey(raw: String): String =
    raw
        .trim()
        .replace(MULTI_WHITESPACE_REGEX, " ")
        .lowercase()
