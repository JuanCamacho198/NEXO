package com.nexo.data.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.nexo.data.R
import com.nexo.domain.update.UpdateDownloadState
import com.nexo.domain.update.percent
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn

/**
 * Downloads the update APK as expedited foreground work, so leaving the app (or a
 * vendor freezer) does not stop it. The result is published through
 * [UpdateDownloadCoordinator]; this worker always ends "successfully" because a
 * stall or failure is a state the reader resolves with Retry, not a work retry.
 */
@HiltWorker
class UpdateDownloadWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val engine: ApkDownloadEngine,
        private val coordinator: UpdateDownloadCoordinator,
        private val downloader: UpdateDownloader,
    ) : CoroutineWorker(appContext, params) {
        private val version get() = inputData.getString(KEY_VERSION).orEmpty()

        override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(null)

        override suspend fun doWork(): Result {
            val url = inputData.getString(KEY_URL) ?: return Result.failure()
            val fileName = inputData.getString(KEY_FILE) ?: return Result.failure()
            val request =
                ApkDownloadRequest(
                    url = url,
                    target = downloader.apkFile(fileName),
                    expectedSize = inputData.getLong(KEY_SIZE, 0L),
                    sha256 = inputData.getString(KEY_SHA256).orEmpty(),
                )
            runCatching { setForeground(foregroundInfo(null)) }
            var lastPercent = -1
            engine.download(request).flowOn(Dispatchers.IO).collect { state ->
                coordinator.publish(state)
                if (state is UpdateDownloadState.Downloading) {
                    val percent = state.percent ?: -1
                    if (percent != lastPercent) {
                        lastPercent = percent
                        runCatching { setForeground(foregroundInfo(percent.takeIf { it >= 0 })) }
                    }
                }
            }
            announceOutcome(coordinator.state.value)
            return Result.success()
        }

        private fun foregroundInfo(percent: Int?): ForegroundInfo {
            val text =
                if (percent == null) {
                    applicationContext.getString(R.string.update_download_starting, version)
                } else {
                    applicationContext.getString(R.string.update_download_progress, version, percent)
                }
            val notification =
                baseNotification(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setProgress(PROGRESS_MAX, percent ?: 0, percent == null)
                    .build()
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            return ForegroundInfo(NOTIFICATION_ID, notification, type)
        }

        private fun announceOutcome(state: UpdateDownloadState) {
            val text =
                when (state) {
                    is UpdateDownloadState.Ready -> applicationContext.getString(R.string.update_download_ready, version)
                    is UpdateDownloadState.Stalled -> applicationContext.getString(R.string.update_download_stalled)
                    is UpdateDownloadState.Failed -> applicationContext.getString(R.string.update_download_failed)
                    else -> return
                }
            val notification = baseNotification(text).setAutoCancel(true).build()
            runCatching {
                applicationContext
                    .getSystemService(NotificationManager::class.java)
                    .notify(OUTCOME_NOTIFICATION_ID, notification)
            }
        }

        private fun baseNotification(text: String): NotificationCompat.Builder {
            ensureChannel()
            val launch =
                applicationContext.packageManager
                    .getLaunchIntentForPackage(applicationContext.packageName)
                    ?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(EXTRA_OPEN_UPDATES, true)
                    }
            val pending =
                launch?.let {
                    PendingIntent.getActivity(
                        applicationContext,
                        OUTCOME_NOTIFICATION_ID,
                        it,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                }
            return NotificationCompat
                .Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(applicationContext.applicationInfo.loadLabel(applicationContext.packageManager))
                .setContentText(text)
                .setContentIntent(pending)
        }

        private fun ensureChannel() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    applicationContext.getString(R.string.update_download_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                )
            applicationContext.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        companion object {
            const val WORK_NAME = "update-download"
            const val KEY_VERSION = "version"
            const val KEY_URL = "url"
            const val KEY_FILE = "file"
            const val KEY_SIZE = "size"
            const val KEY_SHA256 = "sha256"
            const val EXTRA_OPEN_UPDATES = "nexo.open.updates"
            private const val CHANNEL_ID = "nexo_update_download"
            private const val NOTIFICATION_ID = 7410
            private const val OUTCOME_NOTIFICATION_ID = 7411
            private const val PROGRESS_MAX = 100
        }
    }
