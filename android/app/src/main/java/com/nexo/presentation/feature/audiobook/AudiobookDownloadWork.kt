package com.nexo.presentation.feature.audiobook

import androidx.work.Data
import androidx.work.WorkInfo
import com.nexo.data.audiobook.AudiobookDownloadProgress
import com.nexo.data.audiobook.AudiobookDownloadState
import com.nexo.domain.model.Book
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Pure WorkManager contract for background audiobook downloads: unique work
 * naming, input/output data encoding, and WorkInfo → UI state mapping. Kept
 * free of Android services so enqueue/progress/cancellation mapping stays
 * unit-testable without a device.
 */
object AudiobookDownloadWork {
    const val KEY_USER_ID = "user_id"
    const val KEY_CATALOG_BOOK_ID = "catalog_book_id"
    const val KEY_CATALOG_BOOK_PAYLOAD = "catalog_book_payload"
    const val KEY_TITLE = "title"
    const val KEY_WORK_NAME = "work_name"

    const val KEY_CHAPTERS_COMPLETED = "chapters_completed"
    const val KEY_TOTAL_CHAPTERS = "total_chapters"
    const val KEY_BYTES_DOWNLOADED = "bytes_downloaded"
    const val KEY_TOTAL_BYTES = "total_bytes"
    const val KEY_FRACTION = "fraction"
    const val KEY_ERROR_CODE = "error_code"

    const val KEY_BOOK_ID = "book_id"
    const val KEY_BOOK_TITLE = "book_title"
    const val KEY_BOOK_AUTHOR = "book_author"
    const val KEY_BOOK_COVER_PATH = "book_cover_path"
    const val KEY_BOOK_FILE_PATH = "book_file_path"
    const val KEY_BOOK_FORMAT = "book_format"
    const val KEY_BOOK_CHAPTER_COUNT = "book_chapter_count"
    const val KEY_BOOK_UPDATED_AT = "book_updated_at"
    const val KEY_BOOK_DESCRIPTION = "book_description"
    const val KEY_BOOK_LANGUAGE = "book_language"
    const val KEY_BOOK_SOURCE_ITEM_ID = "book_source_item_id"
    const val KEY_BOOK_SOURCE_ADDON_ID = "book_source_addon_id"

    private const val WORK_NAME_PREFIX = "audiobook-download-"

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun uniqueWorkName(catalogBookId: String): String = "$WORK_NAME_PREFIX$catalogBookId"

    fun inputData(
        userId: String,
        catalogBookId: String,
        title: String,
        workName: String,
        payloadKey: String,
    ): Data =
        Data
            .Builder()
            .putString(KEY_USER_ID, userId)
            .putString(KEY_CATALOG_BOOK_ID, catalogBookId)
            .putString(KEY_TITLE, title)
            .putString(KEY_WORK_NAME, workName)
            .putString(KEY_CATALOG_BOOK_PAYLOAD, payloadKey)
            .build()

    fun encodeCatalogBook(catalogBook: CatalogBook): String = json.encodeToString(catalogBook)

    fun decodeCatalogBook(raw: String?): CatalogBook? =
        raw
            ?.takeIf { it.isNotBlank() }
            ?.let { encoded -> runCatching { json.decodeFromString<CatalogBook>(encoded) }.getOrNull() }

    fun progressData(progress: AudiobookDownloadProgress): Data =
        Data
            .Builder()
            .putInt(KEY_CHAPTERS_COMPLETED, progress.chaptersCompleted)
            .putInt(KEY_TOTAL_CHAPTERS, progress.totalChapters)
            .putLong(KEY_BYTES_DOWNLOADED, progress.bytesDownloaded)
            .putLong(KEY_TOTAL_BYTES, progress.totalBytes)
            .putFloat(KEY_FRACTION, progress.fraction)
            .build()

    fun readProgress(data: Data): AudiobookDownloadProgress? {
        val totalChapters = data.getInt(KEY_TOTAL_CHAPTERS, -1)
        if (totalChapters < 0) return null
        return AudiobookDownloadProgress(
            chaptersCompleted = data.getInt(KEY_CHAPTERS_COMPLETED, 0),
            totalChapters = totalChapters,
            bytesDownloaded = data.getLong(KEY_BYTES_DOWNLOADED, 0L),
            totalBytes = data.getLong(KEY_TOTAL_BYTES, 0L),
            fraction = data.getFloat(KEY_FRACTION, 0f).coerceIn(0f, 1f),
        )
    }

    fun successData(book: Book): Data =
        Data
            .Builder()
            .putString(KEY_BOOK_ID, book.id)
            .putString(KEY_BOOK_TITLE, book.title)
            .putString(KEY_BOOK_AUTHOR, book.author)
            .putString(KEY_BOOK_COVER_PATH, book.coverPath)
            .putString(KEY_BOOK_FILE_PATH, book.filePath)
            .putString(KEY_BOOK_FORMAT, book.format)
            .putInt(KEY_BOOK_CHAPTER_COUNT, book.chapterCount ?: 0)
            .putLong(KEY_BOOK_UPDATED_AT, book.updatedAtEpochMillis)
            .putString(KEY_BOOK_DESCRIPTION, book.description)
            .putString(KEY_BOOK_LANGUAGE, book.language)
            .putString(KEY_BOOK_SOURCE_ITEM_ID, book.sourceItemId)
            .putString(KEY_BOOK_SOURCE_ADDON_ID, book.sourceAddonId)
            .build()

    fun readBook(data: Data): Book? {
        val id = data.getString(KEY_BOOK_ID)?.takeIf { it.isNotBlank() } ?: return null
        return Book(
            id = id,
            title = data.getString(KEY_BOOK_TITLE).orEmpty(),
            author = data.getString(KEY_BOOK_AUTHOR),
            coverPath = data.getString(KEY_BOOK_COVER_PATH),
            filePath = data.getString(KEY_BOOK_FILE_PATH).orEmpty(),
            format = data.getString(KEY_BOOK_FORMAT).orEmpty().ifBlank { "audiobook" },
            chapterCount = data.getInt(KEY_BOOK_CHAPTER_COUNT, 0).takeIf { it > 0 },
            updatedAtEpochMillis = data.getLong(KEY_BOOK_UPDATED_AT, 0L),
            description = data.getString(KEY_BOOK_DESCRIPTION),
            language = data.getString(KEY_BOOK_LANGUAGE),
            sourceItemId = data.getString(KEY_BOOK_SOURCE_ITEM_ID),
            sourceAddonId = data.getString(KEY_BOOK_SOURCE_ADDON_ID),
        )
    }

    fun failureData(error: CatalogErrorCode?): Data =
        Data
            .Builder()
            .putString(KEY_ERROR_CODE, (error ?: CatalogErrorCode.UPSTREAM_ERROR).name)
            .build()

    fun readFailureCode(data: Data): CatalogErrorCode {
        val raw = data.getString(KEY_ERROR_CODE) ?: return CatalogErrorCode.UPSTREAM_ERROR
        return CatalogErrorCode.entries.firstOrNull { it.name == raw } ?: CatalogErrorCode.UPSTREAM_ERROR
    }

    /** Maps a WorkInfo snapshot to the same state machine the in-process downloader emits. */
    fun mapWorkInfo(info: WorkInfo?): AudiobookDownloadState {
        if (info == null) return AudiobookDownloadState.Idle
        return when (info.state) {
            WorkInfo.State.ENQUEUED,
            WorkInfo.State.BLOCKED,
            WorkInfo.State.RUNNING,
            -> {
                val progress = readProgress(info.progress)
                AudiobookDownloadState.Downloading(
                    progress ?: AudiobookDownloadProgress(0, 0, 0L, 0L, 0f),
                )
            }
            WorkInfo.State.SUCCEEDED -> {
                val book = readBook(info.outputData)
                if (book != null) {
                    AudiobookDownloadState.Success(book)
                } else {
                    AudiobookDownloadState.Failure(CatalogErrorCode.UPSTREAM_ERROR)
                }
            }
            WorkInfo.State.FAILED -> AudiobookDownloadState.Failure(readFailureCode(info.outputData))
            WorkInfo.State.CANCELLED -> AudiobookDownloadState.Idle
        }
    }
}
