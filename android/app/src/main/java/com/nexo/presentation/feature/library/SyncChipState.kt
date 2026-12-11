package com.nexo.presentation.feature.library

/** What the Library header's connection/sync chip says; `null` from [deriveSyncChipState] hides it. */
sealed interface SyncChipState {
    data object Offline : SyncChipState

    data class OfflinePending(
        val count: Int,
    ) : SyncChipState

    data object Syncing : SyncChipState
}

/**
 * Online with changes still queued but no upload running (a non-network failure
 * keeps them there) yields `null`, so the header falls back to its existing
 * sync pill instead of claiming to sync forever.
 */
fun deriveSyncChipState(
    isOnline: Boolean,
    pendingCount: Int,
    isUploading: Boolean,
): SyncChipState? {
    val pending = pendingCount.coerceAtLeast(0)
    return when {
        !isOnline && pending > 0 -> SyncChipState.OfflinePending(pending)
        !isOnline -> SyncChipState.Offline
        isUploading && pending > 0 -> SyncChipState.Syncing
        else -> null
    }
}
