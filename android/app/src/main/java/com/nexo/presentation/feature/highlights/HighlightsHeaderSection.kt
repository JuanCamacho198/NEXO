package com.nexo.presentation.feature.highlights

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.presentation.viewmodel.highlights.HighlightsSyncState
import com.nexo.ui.components.atoms.NexoIconButton
import com.nexo.ui.components.molecules.NexoTopAppBar
import com.nexo.ui.components.molecules.TopBarIdentity
import com.nexo.ui.components.molecules.TopLevelVariant
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors

/**
 * Highlights header: the same top-level bar as Library and Discover — avatar,
 * title, search and the reading streak — followed by a sync confirmation that
 * slides in while a manual sync runs and right after it.
 *
 * Syncing is started by pulling the list down; the bar carries no refresh
 * button of its own.
 */
@Composable
fun HighlightsHeaderSection(
    identity: TopBarIdentity,
    onSearchClick: () -> Unit,
    syncState: HighlightsSyncState,
    isManualTriggered: Boolean = false,
    showExportAction: Boolean = false,
    onExportClick: () -> Unit = {},
) {
    val isSyncing = syncState is HighlightsSyncState.Syncing
    val isSynced = syncState is HighlightsSyncState.Synced
    // An automatic pull only announces itself if the holder surfaced it, which
    // it does solely past the slow-pull threshold.
    val showsSyncing = isSyncing && isManualTriggered

    NexoTopAppBar(
        title = stringResource(R.string.highlights_title),
        variant = TopLevelVariant.Home,
        userInitial = identity.userInitial,
        avatarImageUrl = identity.avatarUrl,
        avatarContentDescription = identity.avatarContentDescription,
        onAvatarClick = identity.onAvatarClick,
        streakDays = identity.streakDays,
        streakStatus = identity.streakStatus,
        onStreakClick = identity.onStreakClick,
        streakContentDescription = identity.streakContentDescription,
        backContentDescription = stringResource(R.string.nav_back),
        actions = {
            if (showExportAction) {
                NexoIconButton(
                    icon = NexoIcons.Share,
                    contentDescription = stringResource(R.string.highlights_export_action),
                    onClick = onExportClick,
                    size = NexoDimens.topBarActionTarget,
                    iconSize = NexoDimens.topBarActionIcon,
                )
            }
            NexoIconButton(
                icon = NexoIcons.Search,
                contentDescription = stringResource(R.string.search_label),
                onClick = onSearchClick,
                size = NexoDimens.topBarActionTarget,
                iconSize = NexoDimens.topBarActionIcon,
            )
        },
    )

    AnimatedVisibility(
        visible = showsSyncing || isSynced,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        Box(modifier = Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
            SyncPill(isSyncing = showsSyncing)
        }
    }
}

@Composable
private fun SyncPill(isSyncing: Boolean) {
    val colors = nexoColors
    Row(
        modifier =
            Modifier
                .clip(CircleShape)
                .background(colors.surface)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (isSyncing) {
            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = colors.accentOrange)
            Text(text = stringResource(R.string.highlights_syncing), style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
        } else {
            Icon(imageVector = NexoIcons.Check, contentDescription = null, modifier = Modifier.size(14.dp), tint = colors.accentGreen)
            Text(text = stringResource(R.string.highlights_synced), style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
        }
    }
}
