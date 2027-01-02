package com.nexo.data.download

import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogDownloadOption
import com.nexo.domain.usecase.DownloadImportState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** Lifecycle state of a cross-device cloud book download managed in the background. */
sealed interface CloudBookDownloadState {
    data object Idle : CloudBookDownloadState

    data object Downloading : CloudBookDownloadState

    data class Success(
        val title: String,
    ) : CloudBookDownloadState

    data class Error(
        val bookId: String,
        val message: String,
    ) : CloudBookDownloadState
}

/**
 * App-scoped background ebook download manager seam.
 *
 * Keeps catalog ebook downloads (Discover / DiscoverSection) and cross-device
 * cloud book downloads (Library) alive across sheet dismissal and navigation,
 * while surfacing live Android progress notifications.
 */
interface EbookBackgroundDownloader {
    fun enqueueCatalogDownload(
        userId: String,
        book: CatalogBook,
        selectedOption: CatalogDownloadOption? = null,
    )

    fun observeCatalogDownload(bookId: String): Flow<DownloadImportState>

    fun cancelCatalogDownload(bookId: String)

    fun enqueueCloudBookDownload(
        bookId: String,
        title: String,
    )

    val cloudDownloads: StateFlow<Map<String, CloudBookDownloadState>>

    fun dismissCloudDownload(bookId: String)
}

/** Sentinel no-op implementation used as a default parameter in unit tests. */
object NoOpEbookBackgroundDownloader : EbookBackgroundDownloader {
    override fun enqueueCatalogDownload(
        userId: String,
        book: CatalogBook,
        selectedOption: CatalogDownloadOption?,
    ) = Unit

    override fun observeCatalogDownload(bookId: String): Flow<DownloadImportState> = emptyFlow()

    override fun cancelCatalogDownload(bookId: String) = Unit

    override fun enqueueCloudBookDownload(
        bookId: String,
        title: String,
    ) = Unit

    override val cloudDownloads: StateFlow<Map<String, CloudBookDownloadState>> = MutableStateFlow(emptyMap())

    override fun dismissCloudDownload(bookId: String) = Unit
}
