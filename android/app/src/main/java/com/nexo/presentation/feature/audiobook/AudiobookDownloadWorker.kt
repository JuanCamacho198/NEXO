package com.nexo.presentation.feature.audiobook

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.nexo.R
import com.nexo.data.audiobook.AudiobookDownloadState
import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.domain.model.CatalogErrorCode
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

/**
 * Downloads an audiobook in a foreground data-sync worker so backgrounding or
 * process minimization never cancels the run. Progress is published both to the
 * system notification (determinate bar + Cancel action) and to WorkManager's
 * progress/output data, which the UI observes reactively.
 */
@HiltWorker
class AudiobookDownloadWorker
    @AssistedInject
    constructor(
        @Assisted private val appContext: Context,
        @Assisted params: WorkerParameters,
        private val downloader: AudiobookDownloader,
    ) : CoroutineWorker(appContext, params) {
        private val payloadStore by lazy { AudiobookDownloadPayloadStore(appContext) }

        override suspend fun doWork(): Result {
            val userId = inputData.getString(AudiobookDownloadWork.KEY_USER_ID).orEmpty()
            val payloadKey = inputData.getString(AudiobookDownloadWork.KEY_CATALOG_BOOK_PAYLOAD)
            val catalogBook = payloadStore.load(payloadKey)
            if (userId.isBlank() || catalogBook == null) {
                payloadStore.delete(payloadKey)
                return Result.failure(AudiobookDownloadWork.failureData(CatalogErrorCode.UNAVAILABLE_DOWNLOAD))
            }
            val title = catalogBook.title
            val workName =
                inputData.getString(AudiobookDownloadWork.KEY_WORK_NAME)
                    ?: AudiobookDownloadWork.uniqueWorkName(catalogBook.id)
            val totalChapters = catalogBook.tracks.size.coerceAtLeast(1)
            ensureChannel()
            runCatching {
                setForeground(
                    foregroundInfo(
                        title = title,
                        completedChapters = 0,
                        totalChapters = totalChapters,
                        fraction = 0f,
                        workName = workName,
                    ),
                )
            }
            var result: Result = Result.failure(AudiobookDownloadWork.failureData(CatalogErrorCode.UPSTREAM_ERROR))
            try {
                downloader.download(userId, catalogBook).collect { state ->
                    when (state) {
                        AudiobookDownloadState.Idle -> Unit
                        is AudiobookDownloadState.Downloading -> {
                            val progress = state.progress
                            setProgress(AudiobookDownloadWork.progressData(progress))
                            publishProgress(
                                title = title,
                                completedChapters = progress.chaptersCompleted,
                                totalChapters = progress.totalChapters.coerceAtLeast(1),
                                fraction = progress.fraction,
                                workName = workName,
                            )
                        }
                        is AudiobookDownloadState.Success -> {
                            result = Result.success(AudiobookDownloadWork.successData(state.book))
                        }
                        is AudiobookDownloadState.Failure -> {
                            result = Result.failure(AudiobookDownloadWork.failureData(state.error))
                        }
                    }
                }
            } catch (err: CancellationException) {
                throw err
            } catch (_: Throwable) {
                result = Result.failure(AudiobookDownloadWork.failureData(CatalogErrorCode.UPSTREAM_ERROR))
            } finally {
                clearNotification()
                payloadStore.delete(payloadKey)
            }
            return result
        }

        override suspend fun getForegroundInfo(): ForegroundInfo {
            val title = inputData.getString(AudiobookDownloadWork.KEY_TITLE).orEmpty()
            val workName =
                inputData.getString(AudiobookDownloadWork.KEY_WORK_NAME)
                    ?: AudiobookDownloadWork.uniqueWorkName(inputData.getString(AudiobookDownloadWork.KEY_CATALOG_BOOK_ID).orEmpty())
            ensureChannel()
            val total = inputData.getInt(AudiobookDownloadWork.KEY_TOTAL_CHAPTERS, 1).coerceAtLeast(1)
            return foregroundInfo(
                title = title,
                completedChapters = inputData.getInt(AudiobookDownloadWork.KEY_CHAPTERS_COMPLETED, 0),
                totalChapters = total,
                fraction = inputData.getFloat(AudiobookDownloadWork.KEY_FRACTION, 0f),
                workName = workName,
            )
        }

        private fun foregroundInfo(
            title: String,
            completedChapters: Int,
            totalChapters: Int,
            fraction: Float,
            workName: String,
        ): ForegroundInfo {
            val notification =
                progressNotification(
                    title = title,
                    completedChapters = completedChapters,
                    totalChapters = totalChapters,
                    fraction = fraction,
                    workName = workName,
                )
            val type =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
            return ForegroundInfo(NOTIFICATION_ID, notification, type)
        }

        private fun publishProgress(
            title: String,
            completedChapters: Int,
            totalChapters: Int,
            fraction: Float,
            workName: String,
        ) {
            val notification =
                progressNotification(
                    title = title,
                    completedChapters = completedChapters,
                    totalChapters = totalChapters,
                    fraction = fraction,
                    workName = workName,
                )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    appContext,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            runCatching {
                NotificationManagerCompat.from(appContext).notify(NOTIFICATION_ID, notification)
            }
        }

        private fun progressNotification(
            title: String,
            completedChapters: Int,
            totalChapters: Int,
            fraction: Float,
            workName: String,
        ): android.app.Notification {
            val safeTotal = totalChapters.coerceAtLeast(1)
            val currentChapter = (completedChapters + 1).coerceAtMost(safeTotal)
            val text =
                appContext.getString(
                    R.string.audiobook_download_notification_title,
                    title,
                    currentChapter,
                    safeTotal,
                )
            val cancelIntent =
                PendingIntent.getBroadcast(
                    appContext,
                    REQUEST_CODE_CANCEL,
                    Intent(appContext, AudiobookDownloadCancelReceiver::class.java)
                        .setAction(AudiobookDownloadCancelReceiver.ACTION_CANCEL_AUDIOBOOK_DOWNLOAD)
                        .putExtra(AudiobookDownloadCancelReceiver.EXTRA_WORK_NAME, workName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val cancelAction =
                NotificationCompat.Action(
                    android.R.drawable.ic_delete,
                    appContext.getString(R.string.audiobook_download_cancel),
                    cancelIntent,
                )
            return NotificationCompat
                .Builder(appContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(text)
                .setContentText(title)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(PROGRESS_MAX, (fraction.coerceIn(0f, 1f) * PROGRESS_MAX).roundToInt(), false)
                .addAction(cancelAction)
                .build()
        }

        private fun ensureChannel() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = appContext.getSystemService(NotificationManager::class.java)
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    appContext.getString(R.string.audiobook_download_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    setShowBadge(false)
                }
            manager.createNotificationChannel(channel)
        }

        private fun clearNotification() {
            runCatching {
                NotificationManagerCompat.from(appContext).cancel(NOTIFICATION_ID)
            }
        }

        companion object {
            const val CHANNEL_ID = "audiobook_downloads"
            const val NOTIFICATION_ID = 7420
            private const val PROGRESS_MAX = 100
            private const val REQUEST_CODE_CANCEL = 7421
        }
    }
