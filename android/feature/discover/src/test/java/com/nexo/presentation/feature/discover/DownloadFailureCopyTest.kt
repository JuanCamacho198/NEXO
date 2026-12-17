package com.nexo.presentation.feature.discover

import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.usecase.DownloadImportState
import com.nexo.feature.discover.R
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadFailureCopyTest {
    @Test
    fun `each kind of failure names its own problem`() {
        assertEquals(R.string.discover_download_failed, downloadFailureCopy(DownloadImportState.Failure(CatalogErrorCode.NETWORK_ERROR)))
        assertEquals(R.string.discover_import_failed, downloadFailureCopy(DownloadImportState.Failure(null)))
        assertEquals(
            R.string.discover_import_unsupported,
            downloadFailureCopy(DownloadImportState.Failure(null, unsupportedFormat = true)),
        )
    }
}
