package com.nexo.presentation.feature.discover

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nexo.ui.components.molecules.NexoTopAppBar
import com.nexo.ui.components.molecules.TopBarIdentity
import com.nexo.ui.components.molecules.TopLevelVariant

/**
 * Discover header: the shared top-level bar with the screen title, the
 * reader's avatar and streak, and Discover's own actions (the source filter).
 *
 * Delegates everything visual to [NexoTopAppBar] so Discover shares its bar
 * height, padding, title role and trailing-action geometry with the rest of the
 * app instead of re-deriving them.
 *
 * @param subtitle The localized result count while results are shown; null
 *   otherwise, so the idle bar carries the title alone.
 */
@Composable
fun DiscoverHeader(
    title: String,
    identity: TopBarIdentity,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    NexoTopAppBar(
        title = title,
        subtitle = subtitle,
        variant = TopLevelVariant.Home,
        modifier = modifier,
        userInitial = identity.userInitial,
        avatarImageUrl = identity.avatarUrl,
        avatarContentDescription = identity.avatarContentDescription,
        onAvatarClick = identity.onAvatarClick,
        streakDays = identity.streakDays,
        streakStatus = identity.streakStatus,
        onStreakClick = identity.onStreakClick,
        streakContentDescription = identity.streakContentDescription,
        actions = actions,
    )
}
