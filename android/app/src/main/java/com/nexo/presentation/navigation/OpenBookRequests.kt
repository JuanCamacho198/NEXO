package com.nexo.presentation.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * A tap on the home-screen widget's book, waiting for the navigation host to
 * open it in the reader. The activity sets it, the host consumes it.
 */
object OpenBookRequests {
    /** Extra on the widget's launch intent: the id of the book to open. */
    const val EXTRA_BOOK_ID = "nexo.widget.book_id"

    private val mutablePending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = mutablePending.asStateFlow()

    fun request(bookId: String?) {
        if (!bookId.isNullOrBlank()) mutablePending.value = bookId
    }

    /** The pending book id, at most once per request. */
    fun consume(): String? = mutablePending.getAndUpdate { null }
}
