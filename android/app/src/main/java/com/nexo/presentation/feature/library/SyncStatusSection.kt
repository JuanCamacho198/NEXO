package com.nexo.presentation.feature.library

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.clickable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.nexo.R
import com.nexo.data.remote.sync.DriveSyncState
import com.nexo.ui.components.atoms.SyncStatusIndicator
import com.nexo.ui.components.atoms.SyncStatusPill
import com.nexo.ui.theme.nexoColors

private val OFFLINE_DOT = Color(0xFF9CA3AF)

/**
 * Inline sync pill for the Library toolbar.
 *
 * It used to float over the top-right corner of the screen, where it covered the
 * filter action; it now sits in the sort row and crossfades between states.
 * A connection [chip] (offline, pending uploads, syncing them) takes the slot
 * first and opens the sync settings on tap; otherwise the Drive sync state shows.
 */
@Composable
fun LibrarySyncStatus(
    syncError: String?,
    isSyncing: Boolean,
    modifier: Modifier = Modifier,
    chip: SyncChipState? = null,
    onChipClick: () -> Unit = {},
) {
    val syncState =
        when {
            syncError != null -> DriveSyncState.Error(syncError)
            isSyncing -> DriveSyncState.Running
            else -> DriveSyncState.Idle
        }
    // A library that is in sync says nothing: the pill only speaks up while a
    // sync runs or after one failed.
    Crossfade(targetState = chip ?: syncState, modifier = modifier, label = "librarySync") { state ->
        if (state is SyncChipState) {
            SyncChipPill(chip = state, onClick = onChipClick)
        } else if (state is DriveSyncState && state !is DriveSyncState.Idle) {
            SyncStatusIndicator(syncState = state)
        }
    }
}

@Composable
private fun SyncChipPill(
    chip: SyncChipState,
    onClick: () -> Unit,
) {
    val (dotColor, label) =
        when (chip) {
            SyncChipState.Offline -> OFFLINE_DOT to stringResource(R.string.sync_chip_offline)
            is SyncChipState.OfflinePending ->
                OFFLINE_DOT to pluralStringResource(R.plurals.sync_chip_offline_pending, chip.count, chip.count)
            SyncChipState.Syncing -> nexoColors.accentOrange to stringResource(R.string.sync_status_syncing)
        }
    SyncStatusPill(
        dotColor = dotColor,
        label = label,
        modifier = Modifier.minimumInteractiveComponentSize().clickable(role = Role.Button, onClick = onClick),
    )
}
