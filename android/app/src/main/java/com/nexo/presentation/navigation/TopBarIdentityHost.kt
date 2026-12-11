package com.nexo.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import com.nexo.R
import com.nexo.domain.model.AuthSession
import com.nexo.domain.streak.ReadingStreak
import com.nexo.domain.streak.StreakStatus
import com.nexo.ui.components.molecules.TopBarIdentity

/**
 * The avatar and streak every top-level tab's bar shows, built once from the
 * session and Home's streak so the tabs cannot drift apart.
 */
@Composable
internal fun rememberTopBarIdentity(
    session: AuthSession?,
    streak: ReadingStreak,
    onOpenAccount: () -> Unit,
    onOpenStreak: () -> Unit,
    fallbackAvatarUrl: String? = null,
): TopBarIdentity {
    val avatarLabel = stringResource(R.string.home_avatar_content_description)
    val streakLabel = streakContentDescription(streak)
    val openAccount by rememberUpdatedState(onOpenAccount)
    val openStreak by rememberUpdatedState(onOpenStreak)
    return remember(session, streak, avatarLabel, streakLabel, fallbackAvatarUrl) {
        TopBarIdentity(
            userInitial = userInitialOf(session),
            avatarUrl = session?.photoUrl ?: fallbackAvatarUrl,
            avatarContentDescription = avatarLabel,
            onAvatarClick = { openAccount() },
            streakDays = streak.days,
            streakStatus = streak.status,
            streakContentDescription = streakLabel,
            onStreakClick = { openStreak() },
        )
    }
}

/** What the flame says to a screen reader, for each streak status. */
@Composable
internal fun streakContentDescription(streak: ReadingStreak): String =
    when (streak.status) {
        StreakStatus.DONE_TODAY -> stringResource(R.string.home_streak_badge_content_description, streak.days)
        StreakStatus.AT_RISK -> stringResource(R.string.home_streak_at_risk_content_description, streak.days)
        StreakStatus.NONE -> stringResource(R.string.home_streak_content_description)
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
