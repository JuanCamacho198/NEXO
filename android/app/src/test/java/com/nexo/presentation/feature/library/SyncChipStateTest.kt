package com.nexo.presentation.feature.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SyncChipStateTest {
    @Test
    fun offlineWithNothingPendingSaysOffline() {
        assertEquals(SyncChipState.Offline, deriveSyncChipState(isOnline = false, pendingCount = 0, isUploading = false))
    }

    @Test
    fun offlineCountsPendingChanges() {
        assertEquals(
            SyncChipState.OfflinePending(1),
            deriveSyncChipState(isOnline = false, pendingCount = 1, isUploading = false),
        )
        assertEquals(
            SyncChipState.OfflinePending(3),
            deriveSyncChipState(isOnline = false, pendingCount = 3, isUploading = false),
        )
    }

    @Test
    fun offlineWinsOverAStaleUploadingFlag() {
        assertEquals(
            SyncChipState.OfflinePending(2),
            deriveSyncChipState(isOnline = false, pendingCount = 2, isUploading = true),
        )
        assertEquals(SyncChipState.Offline, deriveSyncChipState(isOnline = false, pendingCount = 0, isUploading = true))
    }

    @Test
    fun onlineShowsSyncingOnlyWhileUploadingPendingChanges() {
        assertEquals(SyncChipState.Syncing, deriveSyncChipState(isOnline = true, pendingCount = 3, isUploading = true))
        assertNull(deriveSyncChipState(isOnline = true, pendingCount = 0, isUploading = true))
    }

    @Test
    fun onlineAndIdleHidesTheChipEvenWithStuckChanges() {
        assertNull(deriveSyncChipState(isOnline = true, pendingCount = 0, isUploading = false))
        assertNull(deriveSyncChipState(isOnline = true, pendingCount = 4, isUploading = false))
    }

    @Test
    fun negativeCountsReadAsNothingPending() {
        assertEquals(SyncChipState.Offline, deriveSyncChipState(isOnline = false, pendingCount = -1, isUploading = false))
    }
}
