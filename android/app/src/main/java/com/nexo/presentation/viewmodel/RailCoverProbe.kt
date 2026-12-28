package com.nexo.presentation.viewmodel

import android.content.Context
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Size
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Answers whether a rail book's cover image actually loads.
 *
 * A cover URL is not proof of a cover: Gutenberg derives one for every book and
 * answers 404 (no cover) or 503 (outage) for many of them. Discover asks this
 * before showing a shelf, so a shelf only carries books with a real cover.
 */
fun interface RailCoverProbe {
    suspend fun loads(url: String): Boolean
}

/**
 * Production probe: fetches the cover through the app's Coil loader with bounded
 * global concurrency and both memory and disk caches disabled.
 *
 * Skipping the disk cache avoids cold-start `DiskLruCache.initialize()` lock
 * contention when all Discover rails start simultaneously, while the semaphore
 * prevents dozens of concurrent requests from saturating OkHttp or upstream
 * hosts (e.g. Wikimedia / Internet Archive) and causing false timeouts.
 * The per-request timeout runs inside the semaphore permit so queued probes are
 * never timed out while waiting for a slot.
 */
class CoilRailCoverProbe internal constructor(
    maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    private val requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
    private val executeRequest: suspend (String) -> Boolean,
) : RailCoverProbe {
    constructor(context: Context) : this(
        maxConcurrency = DEFAULT_MAX_CONCURRENCY,
        requestTimeoutMs = DEFAULT_REQUEST_TIMEOUT_MS,
        executeRequest = { url ->
            val appContext = context.applicationContext
            val request = buildProbeRequest(appContext, url)
            SingletonImageLoader.get(appContext).execute(request) is SuccessResult
        },
    )

    private val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))

    override suspend fun loads(url: String): Boolean =
        semaphore.withPermit {
            withTimeoutOrNull(requestTimeoutMs) {
                executeRequest(url)
            } == true
        }

    internal companion object {
        const val DEFAULT_MAX_CONCURRENCY = 4
        const val DEFAULT_REQUEST_TIMEOUT_MS = 5_000L
        const val PROBE_WIDTH_PX = 200
        const val PROBE_HEIGHT_PX = 300

        internal fun buildProbeRequest(
            context: Context,
            url: String,
        ): ImageRequest =
            ImageRequest
                .Builder(context)
                .data(url)
                .size(Size(PROBE_WIDTH_PX, PROBE_HEIGHT_PX))
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
    }
}
