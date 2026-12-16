package com.nexo.data.repository

import com.nexo.data.remote.supabase.SupabaseTourDataSource
import com.nexo.data.session.PendingTourOp
import com.nexo.data.session.TourLocalStore
import com.nexo.data.session.TourPreferences
import com.nexo.debug.DebugLog
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/** Remote seam over the tour RPCs; every call throws on failure. */
interface TourRemote {
    suspend fun fetchCompleted(userId: String): Set<String>

    suspend fun markCompleted(tourId: String): Set<String>

    suspend fun reset()
}

/**
 * "Already seen" state of guided tours (docs/guided-tours.md ▸ Estado «ya visto»).
 *
 * The local cache is always written first and is what the UI reads. The server is
 * reached only for a real account, and every remote failure is soft: logged, queued
 * as a pending op, never thrown. A local/anonymous session never calls the server.
 */
@Singleton
class TourRepository(
    private val local: TourLocalStore,
    private val remote: TourRemote,
) {
    @Inject
    constructor(local: TourPreferences, remote: SupabaseTourDataSource) : this(
        local,
        object : TourRemote {
            override suspend fun fetchCompleted(userId: String) = remote.fetchCompleted(userId)

            override suspend fun markCompleted(tourId: String) = remote.markCompleted(tourId)

            override suspend fun reset() = remote.reset()
        },
    )

    fun isCompleted(
        userId: String?,
        tourId: String,
    ): Boolean = tourId in local.completed(userId)

    suspend fun markCompleted(
        userId: String?,
        tourId: String,
    ) {
        local.setCompleted(userId, local.completed(userId) + tourId)
        val account = account(userId) ?: return
        local.setPending(account, local.pending(account) + PendingTourOp.Mark(tourId))
        flushPending(account)
    }

    suspend fun reset(userId: String?) {
        local.setCompleted(userId, emptySet())
        val account = account(userId) ?: return
        // Marks queued before the reset would be erased by it anyway.
        local.setPending(account, listOf(PendingTourOp.Reset))
        flushPending(account)
    }

    /**
     * Sign-in / app-start reconciliation: replay pending ops in order, then union the
     * server list with the cache and upload local ids the server is missing. Offline
     * (or with ops still pending) the local cache stands alone.
     */
    suspend fun sync(userId: String?) {
        val account = account(userId) ?: return
        if (!flushPending(account)) return
        val remoteIds = softly("fetch") { remote.fetchCompleted(account) } ?: return
        val localIds = local.completed(account)
        local.setCompleted(account, localIds + remoteIds)
        for (id in localIds - remoteIds) {
            if (softly("upload $id") { remote.markCompleted(id) } == null) {
                local.setPending(account, local.pending(account) + PendingTourOp.Mark(id))
            }
        }
    }

    /** @return true when nothing is left pending. */
    private suspend fun flushPending(userId: String): Boolean {
        var ops = local.pending(userId)
        while (ops.isNotEmpty()) {
            val op = ops.first()
            val sent =
                when (op) {
                    is PendingTourOp.Mark -> softly("mark ${op.tourId}") { remote.markCompleted(op.tourId) } != null
                    PendingTourOp.Reset -> softly("reset") { remote.reset() } != null
                }
            if (!sent) return false
            ops = ops.drop(1)
            local.setPending(userId, ops)
        }
        return true
    }

    private suspend fun <T> softly(
        what: String,
        block: suspend () -> T,
    ): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            DebugLog.warn(TAG, "tour $what failed, kept locally: ${e::class.simpleName}")
            null
        }

    private fun account(userId: String?): String? = userId?.takeIf { it.isNotBlank() && !ActiveUserProvider.isLocalUserId(it) }

    private companion object {
        const val TAG = "TourRepository"
    }
}
