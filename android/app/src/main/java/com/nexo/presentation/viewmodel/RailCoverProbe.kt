package com.nexo.presentation.viewmodel

import android.content.Context
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Size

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
 * Production probe: fetches the cover through the app's Coil loader, so a
 * cover that passes is already in the disk cache when the card paints it.
 *
 * The probe decodes at card size and skips the memory cache: the card asks
 * for its own size anyway, and a shelf's worth of full-size bitmaps held only
 * to answer yes or no would be wasted memory.
 */
class CoilRailCoverProbe(
    context: Context,
) : RailCoverProbe {
    private val appContext = context.applicationContext

    override suspend fun loads(url: String): Boolean {
        val request =
            ImageRequest
                .Builder(appContext)
                .data(url)
                .size(Size(PROBE_WIDTH_PX, PROBE_HEIGHT_PX))
                .memoryCachePolicy(CachePolicy.DISABLED)
                .build()
        return SingletonImageLoader.get(appContext).execute(request) is SuccessResult
    }

    private companion object {
        const val PROBE_WIDTH_PX = 200
        const val PROBE_HEIGHT_PX = 300
    }
}
