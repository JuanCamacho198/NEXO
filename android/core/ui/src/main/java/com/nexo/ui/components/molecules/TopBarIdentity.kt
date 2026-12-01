package com.nexo.ui.components.molecules

import androidx.compose.runtime.Immutable

/**
 * The reader's avatar and reading streak, as every top-level tab's
 * [NexoTopAppBar] shows them.
 *
 * Built once by the navigation host and handed to each tab, so Discover,
 * Library and Highlights show the same photo and the same streak instead of
 * each deriving its own. Labels arrive already localized: `:core:ui` owns no
 * string resources.
 */
@Immutable
data class TopBarIdentity(
    val userInitial: String? = null,
    val avatarUrl: String? = null,
    val avatarContentDescription: String? = null,
    val onAvatarClick: (() -> Unit)? = null,
    val streakDays: Int = 0,
    val streakContentDescription: String = "",
    val onStreakClick: (() -> Unit)? = null,
)
