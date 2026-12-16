package com.nexo.presentation.tour

import com.nexo.domain.model.Book
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.usecase.DownloadImportState
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

class SampleBookOutcomeTest {
    private val book = mockk<Book>()

    @Test
    fun sampleBookOutcome_successOrOwnedDuplicate_opensTheBook() {
        assertEquals(SampleBookOutcome.Opened(book), sampleBookOutcome(DownloadImportState.Success(book)))
        assertEquals(SampleBookOutcome.Opened(book), sampleBookOutcome(DownloadImportState.Duplicate("dup", book)))
    }

    @Test
    fun sampleBookOutcome_networkError_isOffline() {
        assertEquals(SampleBookOutcome.Offline, sampleBookOutcome(DownloadImportState.Failure(CatalogErrorCode.NETWORK_ERROR)))
    }

    @Test
    fun sampleBookOutcome_nonNetworkFailure_isGenericFailure() {
        assertEquals(SampleBookOutcome.Failed, sampleBookOutcome(DownloadImportState.Failure(null)))
        assertEquals(SampleBookOutcome.Failed, sampleBookOutcome(DownloadImportState.Failure(CatalogErrorCode.UPSTREAM_ERROR)))
        assertEquals(SampleBookOutcome.Failed, sampleBookOutcome(DownloadImportState.Duplicate("dup", existing = null)))
    }
}
