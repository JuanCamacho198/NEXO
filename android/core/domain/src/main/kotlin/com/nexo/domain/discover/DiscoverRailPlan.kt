package com.nexo.domain.discover

/** Maximum number of built-in ebook rails rendered simultaneously on Discover. */
const val MAX_VISIBLE_BOOK_RAILS = 5

/** Target share of Gutendex ebook rails when other ebook sources also loaded. */
const val TARGET_GUTENDEX_BOOK_RAILS = 2

/** Maximum number of built-in audiobook rails rendered simultaneously on Discover. */
const val MAX_VISIBLE_AUDIOBOOK_RAILS = 4

/**
 * Picks up to [maxVisible] loaded built-in book rails with a balanced mix:
 * up to [maxGutendex] from Gutendex and the remainder from other ebook sources.
 * When either bucket has fewer loaded shelves (for example when Gutendex fails
 * or is still loading), the other bucket automatically backfills up to
 * [maxVisible] silently.
 */
fun selectVisibleBookRails(
    bookRails: List<DiscoverRailState.Loaded>,
    gutendexSourceId: String,
    maxVisible: Int = MAX_VISIBLE_BOOK_RAILS,
    maxGutendex: Int = TARGET_GUTENDEX_BOOK_RAILS,
): List<DiscoverRailState.Loaded> {
    if (bookRails.isEmpty() || maxVisible <= 0) return emptyList()
    val (gutendexRails, otherRails) = bookRails.partition { it.sourceId == gutendexSourceId }
    val pickedGutendex = gutendexRails.take(maxGutendex.coerceAtLeast(0))
    val otherLimit = (maxVisible - pickedGutendex.size).coerceAtLeast(0)
    val pickedOther = otherRails.take(otherLimit)
    val extraGutendexLimit = (maxVisible - pickedGutendex.size - pickedOther.size).coerceAtLeast(0)
    val extraGutendex =
        if (extraGutendexLimit > 0) {
            gutendexRails.drop(pickedGutendex.size).take(extraGutendexLimit)
        } else {
            emptyList()
        }
    return pickedGutendex + pickedOther + extraGutendex
}

/**
 * Alternates book and audiobook rails (`book -> audiobook -> book -> audiobook ...`)
 * so the `All` view offers immediate variety while keeping any tail rails in order.
 */
fun interleaveBookAndAudiobookRails(
    bookRails: List<DiscoverRailState.Loaded>,
    audiobookRails: List<DiscoverRailState.Loaded>,
): List<DiscoverRailState.Loaded> {
    if (bookRails.isEmpty()) return audiobookRails
    if (audiobookRails.isEmpty()) return bookRails
    val result = ArrayList<DiscoverRailState.Loaded>(bookRails.size + audiobookRails.size)
    val maxCount = maxOf(bookRails.size, audiobookRails.size)
    for (index in 0 until maxCount) {
        if (index < bookRails.size) result.add(bookRails[index])
        if (index < audiobookRails.size) result.add(audiobookRails[index])
    }
    return result
}

/**
 * Composes the visible IDLE rail list from [rails] for [mediaType].
 *
 * When no rail in [rails] is [DiscoverRailState.Loaded], returns [rails] as-is
 * so loading/empty/filtered-hidden states remain intact. Once at least one rail
 * has loaded, applies the 5-book cap (when [applyBookCap] is true), selects up
 * to 4 audiobook rails, and interleaves them in [DiscoverMediaTypeFilter.ALL].
 */
fun composeVisibleRails(
    rails: List<DiscoverRailState>,
    mediaType: DiscoverMediaTypeFilter,
    gutendexSourceId: String,
    applyBookCap: Boolean = true,
): List<DiscoverRailState> {
    val loaded = rails.filterIsInstance<DiscoverRailState.Loaded>()
    if (loaded.isEmpty()) return rails

    val builtInBooks = loaded.filter { it.addonName == null && !it.isAudiobookRail }
    val audiobooks =
        loaded
            .filter { it.addonName == null && it.isAudiobookRail }
            .take(MAX_VISIBLE_AUDIOBOOK_RAILS)
    val addons = loaded.filter { it.addonName != null }

    val visibleBooks =
        if (applyBookCap) {
            selectVisibleBookRails(builtInBooks, gutendexSourceId)
        } else {
            builtInBooks
        }

    return when (mediaType) {
        DiscoverMediaTypeFilter.ALL ->
            interleaveBookAndAudiobookRails(visibleBooks, audiobooks) + addons
        DiscoverMediaTypeFilter.BOOKS ->
            visibleBooks + addons
        DiscoverMediaTypeFilter.AUDIOBOOKS ->
            audiobooks
    }
}
