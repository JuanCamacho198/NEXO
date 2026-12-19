package com.nexo.presentation.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomBarScrollStateTest {
    private val state = BottomBarScrollState(hideThresholdPx = 24f, showThresholdPx = 12f)

    private fun scroll(
        consumedY: Float,
        availableY: Float = 0f,
        consumedX: Float = 0f,
    ) = state.connection.onPostScroll(Offset(consumedX, consumedY), Offset(0f, availableY), NestedScrollSource.UserInput)

    @Test
    fun onPostScroll_belowHideThreshold_staysVisible() {
        scroll(-10f)
        scroll(-10f)

        assertFalse(state.isHidden)
    }

    @Test
    fun onPostScroll_pastHideThreshold_hides() {
        scroll(-10f)
        scroll(-15f)

        assertTrue(state.isHidden)
    }

    @Test
    fun onPostScroll_upwardPastShowThreshold_showsAgain() {
        scroll(-30f)
        scroll(8f)
        assertTrue(state.isHidden)
        scroll(8f)

        assertFalse(state.isHidden)
    }

    @Test
    fun onPostScroll_directionChange_resetsAccumulator() {
        scroll(-20f)
        scroll(5f)
        scroll(-20f)

        assertFalse(state.isHidden)
    }

    @Test
    fun onPostScroll_horizontalOnly_isIgnored() {
        scroll(consumedY = 0f, consumedX = -500f)

        assertFalse(state.isHidden)
    }

    @Test
    fun onPostScroll_unconsumedDownScroll_isIgnored() {
        scroll(consumedY = 0f, availableY = -500f)

        assertFalse(state.isHidden)
    }

    @Test
    fun onPostScroll_unconsumedPullAtTop_showsBar() {
        scroll(-30f)
        assertTrue(state.isHidden)
        scroll(consumedY = 0f, availableY = 40f)

        assertFalse(state.isHidden)
    }

    @Test
    fun setForcedVisible_whileScrolling_neverHides() {
        state.setForcedVisible(true)
        scroll(-100f)

        assertFalse(state.isHidden)
    }

    @Test
    fun setForcedVisible_whenHidden_showsImmediatelyAndStaysShownAfterRelease() {
        scroll(-30f)
        state.setForcedVisible(true)
        state.setForcedVisible(false)

        assertFalse(state.isHidden)
    }

    @Test
    fun setForcedVisible_afterRelease_staysVisibleUntilANewScrollPassesTheThreshold() {
        scroll(-30f)
        state.setForcedVisible(true)
        state.setForcedVisible(false)
        scroll(-10f)
        assertFalse(state.isHidden)
        scroll(-15f)

        assertTrue(state.isHidden)
    }

    @Test
    fun onRouteChanged_toNewRoute_showsBar() {
        state.onRouteChanged("home")
        scroll(-30f)
        assertTrue(state.isHidden)
        state.onRouteChanged("library")

        assertFalse(state.isHidden)
    }

    @Test
    fun onRouteChanged_sameRoute_keepsBarHidden() {
        state.onRouteChanged("home")
        scroll(-30f)
        state.onRouteChanged("home")

        assertTrue(state.isHidden)
    }
}
