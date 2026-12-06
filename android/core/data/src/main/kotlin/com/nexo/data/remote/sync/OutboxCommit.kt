package com.nexo.data.remote.sync

import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.debug.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Outbox persistence policy shared by
 * [com.nexo.data.remote.supabase.SupabaseProgressSync] and
 * [com.nexo.data.remote.supabase.SupabaseBookCatalogSync]. Mirrors desktop
 * (`desktop/src-tauri/src/commands/outbox.rs`: `listSyncOutboxReady`, `pruneSyncOutbox`).
 *
 * Single-item contract (`commit`):
 * - [ApplyOutcome.Ok] → `deleteById` + [CommitOutcome.Acked].
 * - [ApplyOutcome.Retryable] with a [SyncFailureKind.Transient] cause (offline,
 *   timeout, 5xx, 429) → no DAO write at all + [CommitOutcome.Retryable]. The row
 *   waits for the next pass with its count untouched, so being offline can never
 *   drop a change.
 * - [ApplyOutcome.Retryable] otherwise → `incrementRetryCount` + [CommitOutcome.Retryable],
 *   or `deleteById` + [CommitOutcome.Poison] once the row [isPoisoned].
 * - [ApplyOutcome.Poison] → `deleteById` + [CommitOutcome.Poison] (caller-declared unrecoverable).
 *
 * A Supabase rejection of the session token (see [isExpiredSessionFailure])
 * gets one forced refresh and one more [apply] before the policy above runs.
 *
 * NO backoff policy is enforced here — the helper returns typed outcomes and
 * leaves delay/scheduling decisions to the per-domain caller.
 */
class OutboxCommit(
    private val outboxDao: SyncOutboxDao,
    private val clock: () -> Long = System::currentTimeMillis,
    private val discarded: DiscardedChangesStore = InMemoryDiscardedChangesStore(),
    private val refreshRejectedSession: suspend () -> Boolean = { false },
) {
    suspend fun commit(
        item: SyncOutboxEntity,
        apply: suspend () -> ApplyOutcome,
    ): CommitOutcome =
        when (val outcome = applyRenewingRejectedSession(apply)) {
            is ApplyOutcome.Ok -> {
                outboxDao.deleteById(item.id, item.userId)
                CommitOutcome.Acked
            }

            is ApplyOutcome.Retryable -> {
                if (classifySyncFailure(outcome.cause) == SyncFailureKind.Transient) {
                    CommitOutcome.Retryable(outcome.cause)
                } else {
                    outboxDao.incrementRetryCount(item.id, item.userId, errorText(outcome.cause))
                    if (isPoisoned(item.copy(retryCount = item.retryCount + 1))) {
                        discard(item, "retries_exhausted", errorText(outcome.cause))
                        CommitOutcome.Poison(outcome.cause)
                    } else {
                        CommitOutcome.Retryable(outcome.cause)
                    }
                }
            }

            is ApplyOutcome.Poison -> {
                discard(item, "rejected", errorText(outcome.cause))
                CommitOutcome.Poison(outcome.cause)
            }
        }

    /**
     * Runs [block]; when the server rejected the session token, refreshes once and
     * runs it once more. A failed refresh rethrows the original failure.
     */
    suspend fun <T> retryOnceIfSessionRejected(block: suspend () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isExpiredSessionFailure(e) || !refreshRejectedSession()) throw e
            block()
        }

    private suspend fun applyRenewingRejectedSession(apply: suspend () -> ApplyOutcome): ApplyOutcome {
        val first = apply()
        if (first !is ApplyOutcome.Retryable || !isExpiredSessionFailure(first.cause)) return first
        return if (refreshRejectedSession()) apply() else first
    }

    /**
     * Start-of-pass filter, matching desktop's prune + ready read: deletes rows
     * that [isPoisoned] and returns the rest minus rows at [SKIP_RETRIES].
     */
    suspend fun selectPushable(items: List<SyncOutboxEntity>): List<SyncOutboxEntity> =
        items.filter { item ->
            if (isPoisoned(item)) {
                discard(item, "retries_exhausted", item.lastError)
                false
            } else {
                item.retryCount < SKIP_RETRIES
            }
        }

    /** Reading sessions are never dropped, as on desktop. */
    fun isPoisoned(item: SyncOutboxEntity): Boolean =
        item.entityType != SyncEntityType.READING_SESSION.name &&
            item.retryCount >= POISON_MIN_RETRIES &&
            item.createdAtEpochMillis < clock() - POISON_MIN_AGE_MS

    fun processOutboxStream(
        items: Flow<List<SyncOutboxEntity>>,
        apply: suspend (SyncOutboxEntity) -> ApplyOutcome,
    ): Flow<CommitEvent> =
        flow {
            items.collect { batch ->
                for (item in batch) {
                    when (val outcome = commit(item) { apply(item) }) {
                        is CommitOutcome.Acked ->
                            emit(CommitEvent.Acked(itemId = item.id))

                        is CommitOutcome.Retryable -> {
                            val counted = classifySyncFailure(outcome.cause) != SyncFailureKind.Transient
                            emit(
                                CommitEvent.Retried(
                                    itemId = item.id,
                                    retryCount = if (counted) item.retryCount + 1 else item.retryCount,
                                    error = errorText(outcome.cause),
                                ),
                            )
                        }

                        is CommitOutcome.Poison ->
                            emit(CommitEvent.Pruned(itemId = item.id, error = errorText(outcome.cause)))
                    }
                }
            }
        }

    private suspend fun discard(
        item: SyncOutboxEntity,
        reason: String,
        error: String?,
    ) {
        outboxDao.deleteById(item.id, item.userId)
        discarded.increment(item.userId)
        DebugLog.warn(
            TAG,
            "sync.outboxDiscarded entityType=${item.entityType} reason=$reason error=$error",
        )
    }

    private fun errorText(cause: Throwable): String = cause.message ?: cause::class.simpleName.orEmpty()

    companion object {
        private const val TAG = "OutboxCommit"

        /** Desktop `pruneSyncOutbox`: `retry_count >= 10`. */
        const val POISON_MIN_RETRIES: Int = 10

        /** Desktop `pruneSyncOutbox`: `created_at < now - 7 days`. */
        const val POISON_MIN_AGE_MS: Long = 7L * 24 * 60 * 60 * 1000

        /** Desktop `listSyncOutboxReady`: `retry_count < 50`. */
        const val SKIP_RETRIES: Int = 50
    }
}

/** Outcome the per-domain caller reports after attempting a remote write. */
sealed interface ApplyOutcome {
    data object Ok : ApplyOutcome

    data class Retryable(
        val cause: Throwable,
    ) : ApplyOutcome

    data class Poison(
        val cause: Throwable,
    ) : ApplyOutcome
}

/** Outcome [OutboxCommit] returns to the caller (already persisted in DAO). */
sealed interface CommitOutcome {
    data object Acked : CommitOutcome

    data class Retryable(
        val cause: Throwable,
    ) : CommitOutcome

    data class Poison(
        val cause: Throwable,
    ) : CommitOutcome
}

/** Per-item event emitted by [OutboxCommit.processOutboxStream]. */
sealed interface CommitEvent {
    data class Acked(
        val itemId: String,
    ) : CommitEvent

    data class Retried(
        val itemId: String,
        val retryCount: Int,
        val error: String,
    ) : CommitEvent

    data class Pruned(
        val itemId: String,
        val error: String,
    ) : CommitEvent
}
