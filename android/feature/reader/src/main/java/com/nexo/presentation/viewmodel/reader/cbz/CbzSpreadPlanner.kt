package com.nexo.presentation.viewmodel.reader.cbz

/** Pixel dimensions of a CBZ page used to detect wide double-page splash spreads. */
data class CbzPageDimensions(
    val width: Int,
    val height: Int,
) {
    /** True when the image is landscape/wide (`width > height * 1.15`) and should be rendered alone. */
    fun isWideSplash(): Boolean = width > 0 && height > 0 && width.toFloat() > height.toFloat() * WIDE_SPLASH_ASPECT_RATIO

    companion object {
        const val WIDE_SPLASH_ASPECT_RATIO = 1.15f
    }
}

/**
 * One viewport item in [CbzReadingMode.DOUBLE_PAGE] mode: either a single page (cover, wide
 * splash, or trailing odd page) or a pair of adjacent pages.
 */
data class CbzSpread(
    val pageIndices: List<Int>,
    val isWide: Boolean = false,
) {
    init {
        require(pageIndices.isNotEmpty()) { "CbzSpread must contain at least one page index" }
    }

    /** First logical page in reading order represented by this spread. */
    val primaryPageIndex: Int
        get() = pageIndices.first()

    /**
     * Pages arranged from visual left to visual right for rendering inside a Compose `Row`:
     * - LTR: `[first, second]`
     * - RTL (Manga): `[second, first]` so the earlier page sits on the right side.
     */
    fun orderedForDisplay(direction: CbzReadingDirection): List<Int> =
        if (direction == CbzReadingDirection.RTL && pageIndices.size == 2) {
            listOf(pageIndices[1], pageIndices[0])
        } else {
            pageIndices
        }
}

/**
 * Pure planner that groups 0-based comic page indices into [CbzSpread] items.
 *
 * Rules:
 * 1. When [separateCover] is true (or page 0 is itself a wide splash), page 0 renders alone.
 * 2. Any page whose [CbzPageDimensions.isWideSplash] is true renders alone so double-page
 *    art is never squished next to another page.
 * 3. Two consecutive non-wide pages pair into a 2-page spread; if the second page is wide,
 *    the first page renders alone so the wide page gets its own full viewport.
 */
object CbzSpreadPlanner {
    fun planSpreads(
        totalPages: Int,
        separateCover: Boolean = true,
        dimensions: Map<Int, CbzPageDimensions> = emptyMap(),
    ): List<CbzSpread> {
        if (totalPages <= 0) return emptyList()
        val spreads = mutableListOf<CbzSpread>()
        var index = 0

        if (separateCover) {
            val coverWide = dimensions[0]?.isWideSplash() == true
            spreads += CbzSpread(pageIndices = listOf(0), isWide = coverWide)
            index = 1
        }

        while (index < totalPages) {
            val currentWide = dimensions[index]?.isWideSplash() == true
            if (currentWide) {
                spreads += CbzSpread(pageIndices = listOf(index), isWide = true)
                index += 1
                continue
            }

            val nextIndex = index + 1
            if (nextIndex < totalPages) {
                val nextWide = dimensions[nextIndex]?.isWideSplash() == true
                if (!nextWide) {
                    spreads += CbzSpread(pageIndices = listOf(index, nextIndex), isWide = false)
                    index += 2
                    continue
                }
            }

            spreads += CbzSpread(pageIndices = listOf(index), isWide = false)
            index += 1
        }

        return spreads
    }

    /** Returns the spread index containing [pageIndex], or `0` when [spreads] is empty. */
    fun spreadIndexForPage(
        spreads: List<CbzSpread>,
        pageIndex: Int,
    ): Int {
        if (spreads.isEmpty()) return 0
        val found = spreads.indexOfFirst { pageIndex in it.pageIndices }
        if (found >= 0) return found
        return if (pageIndex < 0) 0 else spreads.lastIndex
    }

    /** Returns the primary 0-based page index for [spreadIndex], or `0` when [spreads] is empty. */
    fun pageIndexForSpread(
        spreads: List<CbzSpread>,
        spreadIndex: Int,
    ): Int {
        if (spreads.isEmpty()) return 0
        return spreads[spreadIndex.coerceIn(spreads.indices)].primaryPageIndex
    }
}
