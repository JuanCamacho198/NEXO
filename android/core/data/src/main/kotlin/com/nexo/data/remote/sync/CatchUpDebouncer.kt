package com.nexo.data.remote.sync

/** Lets a lifecycle trigger start a catch-up pull at most once per [minIntervalMs]. */
class CatchUpDebouncer(
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastRunAt: Long? = null

    @Synchronized
    fun tryAcquire(): Boolean {
        val now = clock()
        val last = lastRunAt
        if (last != null && now - last < minIntervalMs) return false
        lastRunAt = now
        return true
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS: Long = 30_000L
    }
}
