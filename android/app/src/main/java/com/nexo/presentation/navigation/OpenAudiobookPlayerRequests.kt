package com.nexo.presentation.navigation

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * A tap on the audiobook media notification, waiting for the navigation host
 * to open the active audiobook player. The activity sets it, the host consumes it.
 */
object OpenAudiobookPlayerRequests {
    /** Extra on the media notification's session activity intent. */
    const val EXTRA_OPEN_AUDIOBOOK_PLAYER = "nexo.open.audiobook.player"

    private val mutablePending = MutableStateFlow(false)
    val pending: StateFlow<Boolean> = mutablePending.asStateFlow()

    /** True only when the intent explicitly asks for the audiobook player. */
    fun isOpenPlayerIntent(intent: Intent?): Boolean = intent?.getBooleanExtra(EXTRA_OPEN_AUDIOBOOK_PLAYER, false) == true

    fun request(open: Boolean = true) {
        if (open) mutablePending.value = true
    }

    /** Consumes the pending tap at most once. */
    fun consume(): Boolean = mutablePending.getAndUpdate { false }

    /** Route for the currently active audiobook, or null when none is loaded. */
    fun routeForActiveBook(bookId: String?): String? = bookId?.takeIf { it.isNotBlank() }?.let(::audiobookPlayerRoute)
}
