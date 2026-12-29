package com.nexo.presentation.viewmodel.reader.cbz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CbzSpreadPlannerTest {
    @Test
    fun `keeps cover page solo when separateCover is enabled`() {
        val spreads = CbzSpreadPlanner.planSpreads(totalPages = 5, separateCover = true)

        assertEquals(
            listOf(
                CbzSpread(listOf(0)),
                CbzSpread(listOf(1, 2)),
                CbzSpread(listOf(3, 4)),
            ),
            spreads,
        )
    }

    @Test
    fun `pairs cover with page 1 when separateCover is disabled`() {
        val spreads = CbzSpreadPlanner.planSpreads(totalPages = 5, separateCover = false)

        assertEquals(
            listOf(
                CbzSpread(listOf(0, 1)),
                CbzSpread(listOf(2, 3)),
                CbzSpread(listOf(4)),
            ),
            spreads,
        )
    }

    @Test
    fun `keeps wide splash pages solo when width exceeds height times 1_15`() {
        val dims =
            mapOf(
                0 to CbzPageDimensions(1000, 1500),
                1 to CbzPageDimensions(1000, 1500),
                2 to CbzPageDimensions(2000, 1500), // 1.33 > 1.15 -> wide splash!
                3 to CbzPageDimensions(1000, 1500),
                4 to CbzPageDimensions(1150, 1000), // 1.15 == 1.15 -> NOT wide (strict >)
                5 to CbzPageDimensions(1000, 1500),
            )
        assertTrue(dims[2]!!.isWideSplash())
        assertFalse(dims[4]!!.isWideSplash())

        val spreads = CbzSpreadPlanner.planSpreads(totalPages = 6, separateCover = true, dimensions = dims)

        assertEquals(
            listOf(
                CbzSpread(listOf(0), isWide = false),
                CbzSpread(listOf(1), isWide = false),
                CbzSpread(listOf(2), isWide = true),
                CbzSpread(listOf(3, 4), isWide = false),
                CbzSpread(listOf(5), isWide = false),
            ),
            spreads,
        )
    }

    @Test
    fun `orders two-page spreads right-to-left in manga RTL direction`() {
        val spread = CbzSpread(listOf(1, 2))
        assertEquals(listOf(1, 2), spread.orderedForDisplay(CbzReadingDirection.LTR))
        assertEquals(listOf(2, 1), spread.orderedForDisplay(CbzReadingDirection.RTL))
    }

    @Test
    fun `maps between page index and spread index consistently`() {
        val spreads = CbzSpreadPlanner.planSpreads(totalPages = 6, separateCover = true)

        assertEquals(0, CbzSpreadPlanner.spreadIndexForPage(spreads, 0))
        assertEquals(1, CbzSpreadPlanner.spreadIndexForPage(spreads, 1))
        assertEquals(1, CbzSpreadPlanner.spreadIndexForPage(spreads, 2))
        assertEquals(2, CbzSpreadPlanner.spreadIndexForPage(spreads, 3))
        assertEquals(2, CbzSpreadPlanner.spreadIndexForPage(spreads, 4))
        assertEquals(3, CbzSpreadPlanner.spreadIndexForPage(spreads, 5))

        assertEquals(0, CbzSpreadPlanner.pageIndexForSpread(spreads, 0))
        assertEquals(1, CbzSpreadPlanner.pageIndexForSpread(spreads, 1))
        assertEquals(3, CbzSpreadPlanner.pageIndexForSpread(spreads, 2))
        assertEquals(5, CbzSpreadPlanner.pageIndexForSpread(spreads, 3))
    }

    @Test
    fun `autoSplitSpreads splits panoramic pages LEFT then RIGHT in LTR comic mode`() {
        val dims =
            mapOf(
                0 to CbzPageDimensions(1000, 1500),
                1 to CbzPageDimensions(2200, 1500), // wide double-page spread
                2 to CbzPageDimensions(1000, 1500),
            )

        val virtualPages =
            CbzSpreadPlanner.planSinglePages(
                totalPages = 3,
                direction = CbzReadingDirection.LTR,
                autoSplitSpreads = true,
                dimensions = dims,
            )

        assertEquals(
            listOf(
                CbzVirtualPage(0, CbzPageHalf.FULL),
                CbzVirtualPage(1, CbzPageHalf.LEFT),
                CbzVirtualPage(1, CbzPageHalf.RIGHT),
                CbzVirtualPage(2, CbzPageHalf.FULL),
            ),
            virtualPages,
        )
        assertEquals(0, CbzSpreadPlanner.virtualIndexForPage(virtualPages, 0))
        assertEquals(1, CbzSpreadPlanner.virtualIndexForPage(virtualPages, 1))
        assertEquals(3, CbzSpreadPlanner.virtualIndexForPage(virtualPages, 2))
        assertEquals(1, CbzSpreadPlanner.pageIndexForVirtual(virtualPages, 1))
        assertEquals(1, CbzSpreadPlanner.pageIndexForVirtual(virtualPages, 2))
    }

    @Test
    fun `autoSplitSpreads splits panoramic pages RIGHT then LEFT in RTL manga mode`() {
        val dims =
            mapOf(
                0 to CbzPageDimensions(1000, 1500),
                1 to CbzPageDimensions(2200, 1500), // wide double-page spread
                2 to CbzPageDimensions(1000, 1500),
            )

        val virtualPages =
            CbzSpreadPlanner.planSinglePages(
                totalPages = 3,
                direction = CbzReadingDirection.RTL,
                autoSplitSpreads = true,
                dimensions = dims,
            )

        assertEquals(
            listOf(
                CbzVirtualPage(0, CbzPageHalf.FULL),
                CbzVirtualPage(1, CbzPageHalf.RIGHT),
                CbzVirtualPage(1, CbzPageHalf.LEFT),
                CbzVirtualPage(2, CbzPageHalf.FULL),
            ),
            virtualPages,
        )
    }

    @Test
    fun `autoSplitSpreads disabled keeps wide pages unsplit`() {
        val dims = mapOf(0 to CbzPageDimensions(2400, 1500))
        val virtualPages =
            CbzSpreadPlanner.planSinglePages(
                totalPages = 1,
                direction = CbzReadingDirection.RTL,
                autoSplitSpreads = false,
                dimensions = dims,
            )

        assertEquals(listOf(CbzVirtualPage(0, CbzPageHalf.FULL)), virtualPages)
    }
}
