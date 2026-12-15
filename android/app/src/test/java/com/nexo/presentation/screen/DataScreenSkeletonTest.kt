package com.nexo.presentation.screen

import com.nexo.presentation.feature.highlights.HighlightsListBody
import com.nexo.presentation.feature.highlights.highlightsListBody
import com.nexo.presentation.feature.library.LibraryEmptyRenderState
import com.nexo.presentation.feature.library.libraryEmptyRenderState
import com.nexo.ui.components.atoms.SKELETON_DELAY_MILLIS
import com.nexo.ui.components.atoms.skeletonVisibility
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DataScreenSkeletonTest {
    @Test
    fun highlights_loadingNeverRendersEmptyState() {
        assertEquals(HighlightsListBody.LOADING, highlightsListBody(isLoading = true, isFilteredEmpty = true))
    }

    @Test
    fun highlights_loadedEmptyRendersEmptyState() {
        assertEquals(HighlightsListBody.EMPTY, highlightsListBody(isLoading = false, isFilteredEmpty = true))
    }

    @Test
    fun highlights_readyDataRendersListWithoutSkeleton() {
        assertEquals(HighlightsListBody.LIST, highlightsListBody(isLoading = false, isFilteredEmpty = false))
        assertEquals(HighlightsListBody.LIST, highlightsListBody(isLoading = true, isFilteredEmpty = false))
    }

    @Test
    fun library_loadingIsSkeletonStateNotEmptyState() {
        assertEquals(LibraryEmptyRenderState.SKELETON, libraryEmptyRenderState(isLoading = true, isSearchedEmpty = true))
        assertEquals(LibraryEmptyRenderState.NONE, libraryEmptyRenderState(isLoading = false, isSearchedEmpty = false))
    }

    @Test
    fun loadingUnderThreshold_showsNoSkeleton_overThresholdShowsIt() =
        runTest {
            var visible = true
            skeletonVisibility(loading = true).onEach { visible = it }.launchIn(backgroundScope)
            runCurrent()
            advanceTimeBy(SKELETON_DELAY_MILLIS - 1)
            runCurrent()
            assertEquals(false, visible)
            advanceTimeBy(2)
            runCurrent()
            assertEquals(true, visible)
        }

    @Test
    fun readyData_neverShowsSkeleton() =
        runTest {
            var visible = false
            skeletonVisibility(loading = false).onEach { visible = it }.launchIn(backgroundScope)
            advanceTimeBy(SKELETON_DELAY_MILLIS * 3)
            runCurrent()
            assertEquals(false, visible)
        }
}
