package com.nexo.data.session

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** A tour write that has not reached the server yet. Replayed in order (docs/guided-tours.md). */
sealed interface PendingTourOp {
    data class Mark(
        val tourId: String,
    ) : PendingTourOp

    data object Reset : PendingTourOp
}

/** Per-owner cache of completed guided tours plus the queue of unsent writes. */
interface TourLocalStore {
    fun completed(owner: String?): Set<String>

    fun setCompleted(
        owner: String?,
        tourIds: Set<String>,
    )

    fun pending(owner: String?): List<PendingTourOp>

    fun setPending(
        owner: String?,
        ops: List<PendingTourOp>,
    )
}

/**
 * SharedPreferences cache in `nexo_tours__{userId}`; the anonymous/local session
 * (no account owner) uses `nexo_tours__local`, so it still remembers what it saw.
 */
@Singleton
class TourPreferences
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : TourLocalStore {
        private val appContext = context.applicationContext

        override fun completed(owner: String?): Set<String> = prefs(owner).getStringSet(KEY_COMPLETED, emptySet()).orEmpty().toSet()

        override fun setCompleted(
            owner: String?,
            tourIds: Set<String>,
        ) {
            prefs(owner).edit().putStringSet(KEY_COMPLETED, tourIds).apply()
        }

        override fun pending(owner: String?): List<PendingTourOp> =
            prefs(owner)
                .getString(KEY_PENDING, null)
                .orEmpty()
                .lines()
                .mapNotNull(::decode)

        override fun setPending(
            owner: String?,
            ops: List<PendingTourOp>,
        ) {
            prefs(owner).edit().putString(KEY_PENDING, ops.joinToString("\n", transform = ::encode)).apply()
        }

        private fun prefs(owner: String?) =
            appContext.getSharedPreferences(
                AccountPreferences.fileNameForOwner(PREFS_NAME, owner) ?: "${PREFS_NAME}__local",
                Context.MODE_PRIVATE,
            )

        private fun encode(op: PendingTourOp): String =
            when (op) {
                is PendingTourOp.Mark -> "$MARK_PREFIX${op.tourId}"
                PendingTourOp.Reset -> RESET
            }

        private fun decode(line: String): PendingTourOp? =
            when {
                line == RESET -> PendingTourOp.Reset
                line.startsWith(MARK_PREFIX) -> PendingTourOp.Mark(line.removePrefix(MARK_PREFIX))
                else -> null
            }

        private companion object {
            const val PREFS_NAME = "nexo_tours"
            const val KEY_COMPLETED = "completed"
            const val KEY_PENDING = "pending"
            const val MARK_PREFIX = "mark:"
            const val RESET = "reset"
        }
    }
