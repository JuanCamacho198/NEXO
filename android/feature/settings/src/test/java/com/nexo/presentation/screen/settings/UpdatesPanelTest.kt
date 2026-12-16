package com.nexo.presentation.screen.settings

import com.nexo.domain.update.UpdateCandidate
import com.nexo.domain.update.UpdateDownloadError
import com.nexo.domain.update.UpdateDownloadState
import com.nexo.domain.update.UpdateUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdatesPanelTest {
    private val candidate = UpdateCandidate("0.8.0", 800, "", "https://example.com/a.apk", sizeBytes = 41_149_587)
    private val available = UpdateUiState.Available(candidate)

    @Test
    fun noOffer_hidesThePanel() {
        assertEquals(UpdatesPanel.Hidden, updatesPanel(UpdateUiState.UpToDate, UpdateDownloadState.Idle, false))
        assertEquals(UpdatesPanel.Hidden, updatesPanel(UpdateUiState.Checking, UpdateDownloadState.Downloading(1, 2), false))
    }

    @Test
    fun offerWithNothingDownloading_isAnOffer_carryingTheWifiBlock() {
        assertEquals(UpdatesPanel.Offer(candidate, false), updatesPanel(available, UpdateDownloadState.Idle, false))
        assertEquals(UpdatesPanel.Offer(candidate, true), updatesPanel(available, UpdateDownloadState.Idle, true))
    }

    @Test
    fun everyDownloadStateMapsToItsPanel() {
        assertEquals(UpdatesPanel.Downloading(candidate, 5, 10), updatesPanel(available, UpdateDownloadState.Downloading(5, 10), false))
        assertEquals(UpdatesPanel.Stalled(candidate), updatesPanel(available, UpdateDownloadState.Stalled(5, 10), false))
        assertEquals(
            UpdatesPanel.Failed(candidate, UpdateDownloadError.NO_SPACE),
            updatesPanel(available, UpdateDownloadState.Failed(UpdateDownloadError.NO_SPACE), false),
        )
        assertEquals(UpdatesPanel.Ready(candidate), updatesPanel(available, UpdateDownloadState.Ready("a.apk"), false))
    }

    @Test
    fun remainingTime_needsASteadyRate() {
        assertNull(remainingSeconds(2_000, 10_000, elapsedMillis = 1_000, startBytes = 0))
        assertNull(remainingSeconds(0, 10_000, elapsedMillis = 5_000, startBytes = 0))
        assertEquals(4L, remainingSeconds(downloadedBytes = 6_000, totalBytes = 10_000, elapsedMillis = 6_000, startBytes = 0))
    }
}
