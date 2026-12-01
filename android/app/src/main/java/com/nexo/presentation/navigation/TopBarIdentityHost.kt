package com.nexo.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import com.nexo.R
import com.nexo.domain.model.AuthSession
import com.nexo.ui.components.molecules.TopBarIdentity

/**
 * The avatar and streak every top-level tab's bar shows, built once from the
 * session and Home's streak so the tabs cannot drift apart.
 */
@Composable
internal fun rememberTopBarIdentity(
    session: AuthSession?,
    streakDays: Int,
    onOpenAccount: () -> Unit,
    onOpenStatistics: () -> Unit,
): TopBarIdentity {
    val avatarLabel = stringResource(R.string.home_avatar_content_description)
    val streakLabel =
        if (streakDays > 0) {
            stringResource(R.string.home_streak_badge_content_description, streakDays)
        } else {
            stringResource(R.string.home_streak_content_description)
        }
    val openAccount by rememberUpdatedState(onOpenAccount)
    val openStatistics by rememberUpdatedState(onOpenStatistics)
    return remember(session, streakDays, avatarLabel, streakLabel) {
        TopBarIdentity(
            userInitial = userInitialOf(session),
            avatarUrl = session?.photoUrl,
            avatarContentDescription = avatarLabel,
            onAvatarClick = { openAccount() },
            streakDays = streakDays,
            streakContentDescription = streakLabel,
            onStreakClick = { openStatistics() },
        )
    }
}

/**
 * First glyph of the signed-in user's display name, falling back to the email.
 * Null when signed out (or when neither field carries a character), which makes
 * the bar render its neutral avatar placeholder.
 */
internal fun userInitialOf(session: AuthSession?): String? {
    val displayName = session?.displayName?.trim().orEmpty()
    val source = if (displayName.isNotEmpty()) displayName else session?.email?.trim().orEmpty()
    return source.firstOrNull()?.uppercaseChar()?.toString()
}
