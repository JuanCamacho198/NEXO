package com.nexo.presentation.viewmodel.library

import com.nexo.data.remote.supabase.SupabaseBookCatalogSync
import com.nexo.domain.model.UserBookRow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Loads the downloadable catalog once, then again only when [remoteChanges] fires
 * (a `user_books` realtime event), on [refresh], or after [safetyNetIntervalMs].
 * A fixed 30 s poll kept refetching the whole catalog even with the app in the
 * background.
 */
class CatalogPollingHolder(
    private val catalogSync: SupabaseBookCatalogSync,
    private val ioDispatcher: CoroutineDispatcher,
    private val onFastList: (List<UserBookRow>) -> Unit,
    private val onEnriched: (List<UserBookRow>) -> Unit,
    private val onLoadingDone: () -> Unit,
    private val remoteChanges: Flow<Unit> = emptyFlow(),
    private val safetyNetIntervalMs: Long = SAFETY_NET_INTERVAL_MS,
) {
    private var job: Job? = null
    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)

    fun refresh() {
        refreshRequests.trySend(Unit)
    }

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job =
            scope.launch {
                launch { remoteChanges.collect { refresh() } }
                pollLoop()
            }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun isActive(): Boolean = job?.isActive == true

    private suspend fun pollLoop() {
        while (currentCoroutineContext().isActive) {
            currentCoroutineContext().ensureActive()
            try {
                catalogSync
                    .getDownloadableBooks()
                    .onSuccess { books ->
                        currentCoroutineContext().ensureActive()
                        onFastList(books)
                        onLoadingDone()
                        if (books.any { it.fileSize == null }) {
                            val userId = catalogSync.currentUserId()
                            if (userId != null) {
                                coroutineScope {
                                    val deferred =
                                        async(ioDispatcher) {
                                            currentCoroutineContext().ensureActive()
                                            catalogSync.enrichFileSizes(books, userId)
                                        }
                                    val enriched = deferred.await()
                                    currentCoroutineContext().ensureActive()
                                    if (enriched != books) {
                                        onEnriched(enriched)
                                    }
                                }
                            }
                        }
                    }.onFailure {
                        currentCoroutineContext().ensureActive()
                        onLoadingDone()
                    }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                onLoadingDone()
            }
            withTimeoutOrNull(safetyNetIntervalMs) { refreshRequests.receive() }
            currentCoroutineContext().ensureActive()
        }
    }

    companion object {
        const val SAFETY_NET_INTERVAL_MS = 15 * 60_000L
    }
}
