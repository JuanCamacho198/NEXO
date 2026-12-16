package com.nexo.data.sync

import com.nexo.domain.model.DailyReadingActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One reading session reduced to what the streak needs. [dayKey] is the canonical reading-day key. */
data class SessionDay(
    val id: String,
    val dayKey: Long,
    val minutes: Int,
)

/**
 * The account's sessions as stored in the cloud, every device's included.
 *
 * The local table is not enough for an account streak: a session from another
 * device is only stored here when its book is on this device too.
 */
fun interface RemoteSessionDays {
    suspend fun fetch(userId: String): List<SessionDay>
}

/**
 * Minutes per reading day over this device's sessions and the cloud's, with
 * each session id counted once. A session present on both sides is taken from
 * the local copy, which is never older than what this device pushed.
 */
fun mergeSessionDays(
    local: List<SessionDay>,
    remote: List<SessionDay>,
): List<DailyReadingActivity> {
    val localIds = local.mapTo(HashSet()) { it.id }
    return (local + remote.filter { it.id !in localIds })
        .groupBy { it.dayKey }
        .map { (day, sessions) -> DailyReadingActivity(dateEpochMillis = day, minutesRead = sessions.sumOf { it.minutes }) }
        .sortedByDescending { it.dateEpochMillis }
}

/**
 * Keeps one account's cloud sessions for [ttlMillis], so screens that recompute
 * statistics do not query the cloud each time. A failed read (offline, signed
 * out) serves the last good answer for the same account, or nothing.
 */
class CachedRemoteSessionDays(
    private val source: RemoteSessionDays,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) : RemoteSessionDays {
    private val mutex = Mutex()
    private var cachedUserId: String? = null
    private var cachedAtMillis = 0L
    private var cached: List<SessionDay> = emptyList()

    override suspend fun fetch(userId: String): List<SessionDay> =
        mutex.withLock {
            if (userId != cachedUserId) {
                cachedUserId = userId
                cachedAtMillis = 0L
                cached = emptyList()
            }
            val now = clock()
            if (cachedAtMillis != 0L && now - cachedAtMillis < ttlMillis) return@withLock cached
            try {
                cached = source.fetch(userId)
                cachedAtMillis = now
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline or signed out: the streak falls back to what is known.
            }
            cached
        }

    /** Forgets the cached answer, e.g. after this device recorded a session. */
    suspend fun invalidate() = mutex.withLock { cachedAtMillis = 0L }

    private companion object {
        const val DEFAULT_TTL_MILLIS = 5 * 60_000L
    }
}
