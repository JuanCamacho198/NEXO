package com.nexo.data.download

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nexo.R
import com.nexo.data.remote.supabase.SupabaseBookCatalogSync
import com.nexo.debug.DebugLog
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogDownloadOption
import com.nexo.domain.usecase.DownloadAndImportBookUseCase
import com.nexo.domain.usecase.DownloadImportState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/** Notification seam for background ebook downloads so manager logic is unit-testable. */
interface EbookDownloadNotifier {
    fun showProgress(
        bookId: String,
        title: String,
        bytesDownloaded: Long,
        totalBytes: Long?,
        importing: Boolean = false,
    )

    fun showCompleted(
        bookId: String,
        title: String,
    )

    fun showFailed(
        bookId: String,
        title: String,
    )

    fun cancel(bookId: String)
}

/**
 * Publishes low-priority Android progress notifications for background ebook
 * downloads (`IMPORTANCE_LOW`, `setProgress`), guarding against missing
 * `POST_NOTIFICATIONS` permission on Android 13+ and any [SecurityException].
 */
class AndroidEbookDownloadNotifier(
    private val appContext: Context,
) : EbookDownloadNotifier {
    override fun showProgress(
        bookId: String,
        title: String,
        bytesDownloaded: Long,
        totalBytes: Long?,
        importing: Boolean,
    ) {
        ensureChannel()
        val contentTitle =
            if (importing) {
                appContext.getString(R.string.ebook_download_notification_importing, title)
            } else {
                appContext.getString(R.string.ebook_download_notification_downloading, title)
            }
        val indeterminate = importing || totalBytes == null || totalBytes <= 0L
        val progressPercent =
            if (indeterminate) {
                0
            } else {
                ((bytesDownloaded.toDouble() / totalBytes!!.toDouble()) * PROGRESS_MAX)
                    .roundToInt()
                    .coerceIn(0, PROGRESS_MAX)
            }
        val notification =
            NotificationCompat
                .Builder(appContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(contentTitle)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(PROGRESS_MAX, progressPercent, indeterminate)
                .build()
        notifySafely(notificationIdFor(bookId), notification)
    }

    override fun showCompleted(
        bookId: String,
        title: String,
    ) {
        ensureChannel()
        val notification =
            NotificationCompat
                .Builder(appContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(appContext.getString(R.string.ebook_download_notification_ready, title))
                .setOngoing(false)
                .setAutoCancel(true)
                .setProgress(0, 0, false)
                .build()
        notifySafely(notificationIdFor(bookId), notification)
    }

    override fun showFailed(
        bookId: String,
        title: String,
    ) {
        ensureChannel()
        val notification =
            NotificationCompat
                .Builder(appContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(appContext.getString(R.string.ebook_download_notification_failed, title))
                .setOngoing(false)
                .setAutoCancel(true)
                .setProgress(0, 0, false)
                .build()
        notifySafely(notificationIdFor(bookId), notification)
    }

    override fun cancel(bookId: String) {
        try {
            NotificationManagerCompat.from(appContext).cancel(notificationIdFor(bookId))
        } catch (_: SecurityException) {
            // Permission revoked mid-flight; ignore safely.
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                appContext.getString(R.string.ebook_download_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            }
        manager.createNotificationChannel(channel)
    }

    private fun notifySafely(
        id: Int,
        notification: android.app.Notification,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(appContext).notify(id, notification)
        } catch (_: SecurityException) {
            // Gracefully skip notification when POST_NOTIFICATIONS is denied.
        }
    }

    private fun notificationIdFor(bookId: String): Int = NOTIFICATION_ID_BASE + (bookId.hashCode() and NOTIFICATION_ID_MASK)

    companion object {
        const val CHANNEL_ID = "ebook_downloads"
        private const val NOTIFICATION_ID_BASE = 7500
        private const val NOTIFICATION_ID_MASK = 0x0FFF
        private const val PROGRESS_MAX = 100
    }
}

/**
 * App-scoped Singleton managing background ebook downloads for Discover,
 * DiscoverSection, and Library cross-device cloud books.
 */
class EbookBackgroundDownloadManager(
    private val catalogDownloadFlow: suspend (
        userId: String,
        book: CatalogBook,
        selectedOption: CatalogDownloadOption?,
    ) -> Flow<DownloadImportState>,
    private val cloudDownloadAction: suspend (bookId: String) -> Result<Unit>,
    private val notifier: EbookDownloadNotifier,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : EbookBackgroundDownloader {
    constructor(
        downloadAndImportBookUseCase: DownloadAndImportBookUseCase,
        catalogSync: SupabaseBookCatalogSync,
        notifier: EbookDownloadNotifier,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(
        catalogDownloadFlow = { userId, book, option -> downloadAndImportBookUseCase(userId, book, option) },
        cloudDownloadAction = { bookId -> catalogSync.downloadRemoteBook(bookId).map { Unit } },
        notifier = notifier,
        scope = scope,
    )

    private val catalogStates = MutableStateFlow<Map<String, DownloadImportState>>(emptyMap())
    private val catalogJobs = ConcurrentHashMap<String, Job>()

    private val _cloudDownloads = MutableStateFlow<Map<String, CloudBookDownloadState>>(emptyMap())
    override val cloudDownloads: StateFlow<Map<String, CloudBookDownloadState>> = _cloudDownloads.asStateFlow()
    private val cloudJobs = ConcurrentHashMap<String, Job>()

    override fun enqueueCatalogDownload(
        userId: String,
        book: CatalogBook,
        selectedOption: CatalogDownloadOption?,
    ) {
        if (catalogJobs[book.id]?.isActive == true) {
            DebugLog.warn(TAG, "enqueueCatalogDownload ignored: already active for ${book.id}")
            return
        }
        catalogStates.update { it + (book.id to DownloadImportState.Downloading(0L, null)) }
        notifier.showProgress(book.id, book.title, 0L, null, importing = false)

        val job =
            scope.launch {
                try {
                    catalogDownloadFlow(userId, book, selectedOption).collect { state ->
                        if (state is DownloadImportState.Idle) return@collect
                        catalogStates.update { it + (book.id to state) }
                        when (state) {
                            is DownloadImportState.Downloading ->
                                notifier.showProgress(
                                    bookId = book.id,
                                    title = book.title,
                                    bytesDownloaded = state.bytesSoFar,
                                    totalBytes = state.totalBytes,
                                    importing = false,
                                )
                            DownloadImportState.Importing ->
                                notifier.showProgress(
                                    bookId = book.id,
                                    title = book.title,
                                    bytesDownloaded = 0L,
                                    totalBytes = null,
                                    importing = true,
                                )
                            is DownloadImportState.Success,
                            is DownloadImportState.Duplicate,
                            -> notifier.showCompleted(book.id, book.title)
                            is DownloadImportState.Failure -> notifier.showFailed(book.id, book.title)
                            DownloadImportState.Idle -> Unit
                        }
                    }
                } catch (err: CancellationException) {
                    throw err
                } catch (err: Throwable) {
                    DebugLog.error(TAG, "Catalog background download failed for ${book.id}: ${err.message}")
                    catalogStates.update { it + (book.id to DownloadImportState.Failure(null)) }
                    notifier.showFailed(book.id, book.title)
                } finally {
                    catalogJobs.remove(book.id)
                }
            }
        catalogJobs[book.id] = job
    }

    override fun observeCatalogDownload(bookId: String): Flow<DownloadImportState> =
        catalogStates
            .map { states -> states[bookId] ?: DownloadImportState.Idle }
            .distinctUntilChanged()

    override fun cancelCatalogDownload(bookId: String) {
        catalogJobs.remove(bookId)?.cancel()
        catalogStates.update { it + (bookId to DownloadImportState.Idle) }
        notifier.cancel(bookId)
    }

    override fun enqueueCloudBookDownload(
        bookId: String,
        title: String,
    ) {
        if (cloudJobs[bookId]?.isActive == true) return
        val displayTitle = title.ifBlank { bookId }
        _cloudDownloads.update { it + (bookId to CloudBookDownloadState.Downloading) }
        notifier.showProgress(bookId, displayTitle, 0L, null, importing = false)

        val job =
            scope.launch {
                try {
                    cloudDownloadAction(bookId)
                        .onSuccess {
                            _cloudDownloads.update { it + (bookId to CloudBookDownloadState.Success(displayTitle)) }
                            notifier.showCompleted(bookId, displayTitle)
                        }.onFailure { err ->
                            val message = err.message ?: "Download failed"
                            _cloudDownloads.update { it + (bookId to CloudBookDownloadState.Error(bookId, message)) }
                            notifier.showFailed(bookId, displayTitle)
                        }
                } catch (err: CancellationException) {
                    notifier.cancel(bookId)
                    throw err
                } catch (err: Throwable) {
                    val message = err.message ?: "Download failed"
                    _cloudDownloads.update { it + (bookId to CloudBookDownloadState.Error(bookId, message)) }
                    notifier.showFailed(bookId, displayTitle)
                } finally {
                    cloudJobs.remove(bookId)
                }
            }
        cloudJobs[bookId] = job
    }

    override fun dismissCloudDownload(bookId: String) {
        _cloudDownloads.update { it - bookId }
    }

    private companion object {
        const val TAG = "EbookBackgroundDownloadManager"
    }
}
