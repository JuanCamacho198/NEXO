package com.nexo.data.audiobook

import com.nexo.domain.model.CatalogBook
import kotlinx.coroutines.flow.Flow

/**
 * Port over background audiobook downloads so both `:app` and `:feature:discover`
 * can enqueue, observe, and cancel multi-track offline audiobook work without
 * depending on WorkManager or `:app` directly.
 */
interface AudiobookBackgroundDownloader {
    fun enqueue(
        userId: String,
        catalogBook: CatalogBook,
    )

    /** Reactive state for one catalog book's unique download work. */
    fun observe(catalogBookId: String): Flow<AudiobookDownloadState>

    fun cancel(catalogBookId: String)
}
