package com.nexo.presentation.viewmodel.library

import com.nexo.domain.model.Book
import com.nexo.domain.model.DrmProtectedBookException
import com.nexo.domain.model.DuplicateBookException
import java.io.File
import java.io.InputStream

/** Per-item outcome for a multi-file library import batch. */
enum class BatchImportOutcome {
    IMPORTED,
    DUPLICATE,
    DRM_SKIPPED,
    FAILED,
}

/** Accumulated counters emitted at the end of a multi-file import batch. */
data class BatchImportCounters(
    val imported: Int = 0,
    val duplicates: Int = 0,
    val drmSkipped: Int = 0,
    val failed: Int = 0,
) {
    val total: Int
        get() = imported + duplicates + drmSkipped + failed
}

/** Localized singular/plural labels used to format [BatchImportCounters]. */
data class BatchImportSummaryLabels(
    val importedOne: String,
    val importedOther: (Int) -> String,
    val duplicateOne: String,
    val duplicateOther: (Int) -> String,
    val drmOne: String,
    val drmOther: (Int) -> String,
    val failedOne: String,
    val failedOther: (Int) -> String,
)

/** Narrow import execution boundary passed to each task in a batch. */
interface BatchImportExecutor {
    suspend fun importEpub(
        sourcePath: String,
        fallbackTitle: String?,
        inputStreamProvider: suspend () -> InputStream?,
    ): Result<Book>

    suspend fun importPdf(
        sourcePath: String,
        fallbackTitle: String?,
        pdfFile: File,
    ): Result<Book>

    suspend fun importCbz(
        sourcePath: String,
        fallbackTitle: String?,
        cbzFile: File,
    ): Result<Book>
}

/** Classifies a per-file import exception into its batch counter bucket. */
fun classifyImportError(error: Throwable): BatchImportOutcome {
    var current: Throwable? = error
    while (current != null) {
        when (current) {
            is DrmProtectedBookException -> return BatchImportOutcome.DRM_SKIPPED
            is DuplicateBookException -> return BatchImportOutcome.DUPLICATE
        }
        current = current.cause
    }
    return BatchImportOutcome.FAILED
}

/**
 * Formats non-zero batch import counters into a single concise localized line
 * joined by `" · "` (e.g. `"46 imported · 2 already existed · 2 skipped (DRM)"`).
 */
fun formatBatchImportSummary(
    counters: BatchImportCounters,
    labels: BatchImportSummaryLabels,
): String {
    val parts = mutableListOf<String>()
    if (counters.imported > 0) {
        parts.add(if (counters.imported == 1) labels.importedOne else labels.importedOther(counters.imported))
    }
    if (counters.duplicates > 0) {
        parts.add(if (counters.duplicates == 1) labels.duplicateOne else labels.duplicateOther(counters.duplicates))
    }
    if (counters.drmSkipped > 0) {
        parts.add(if (counters.drmSkipped == 1) labels.drmOne else labels.drmOther(counters.drmSkipped))
    }
    if (counters.failed > 0) {
        parts.add(if (counters.failed == 1) labels.failedOne else labels.failedOther(counters.failed))
    }
    return parts.joinToString(" · ")
}
