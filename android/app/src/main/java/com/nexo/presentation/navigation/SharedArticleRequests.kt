package com.nexo.presentation.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * Pending web article URL received via Android Share Sheet (`ACTION_SEND`).
 * [com.nexo.MainActivity] stages the parsed URL here; [NexoNavHost] consumes it
 * once the user session is active and opens the Save Web Article dialog.
 */
object SharedArticleRequests {
    private val mutablePending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = mutablePending.asStateFlow()

    fun request(url: String?) {
        val cleaned = url?.trim()?.takeIf { it.isNotEmpty() } ?: return
        mutablePending.value = cleaned
    }

    /** Returns and clears the pending shared URL at most once per request. */
    fun consume(): String? = mutablePending.getAndUpdate { null }
}
