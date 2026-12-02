package com.nexo.data.update

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.nexo.domain.update.UpdateDownloadProgress
import com.nexo.domain.update.UpdateInstallSource
import com.nexo.domain.update.UpdateInstallSourceReader
import java.io.File

class UpdateDownloader(
    private val appContext: Context,
    private val installSource: UpdateInstallSourceReader = AndroidUpdateInstallSourceReader(appContext),
) {
    fun fileNameFor(
        version: String,
        assetUrl: String,
    ): String {
        val lastSegment = assetUrl.substringAfterLast('/').substringBefore('?')
        return lastSegment.ifBlank { "nexo-update-v$version.apk" }
    }

    /**
     * Refuses to enqueue for a build a store installed. The check lives here as
     * well as in [com.nexo.domain.update.CheckForUpdatesUseCase] because the
     * download is the destructive step: a store-managed build must not even
     * fetch a replacement feed APK.
     */
    fun enqueue(
        version: String,
        assetUrl: String,
    ): Long {
        if (installSource.current() != UpdateInstallSource.SIDELOAD) return FAILED_ID
        val manager = appContext.getSystemService(DownloadManager::class.java) ?: return FAILED_ID
        return try {
            val request =
                DownloadManager
                    .Request(Uri.parse(assetUrl))
                    .setTitle("NEXO v$version")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalFilesDir(
                        appContext,
                        Environment.DIRECTORY_DOWNLOADS,
                        fileNameFor(version, assetUrl),
                    )
            manager.enqueue(request)
        } catch (err: Exception) {
            FAILED_ID
        }
    }

    fun awaitCompletion(
        downloadId: Long,
        fileName: String,
        onDone: (installed: Boolean) -> Unit,
    ) {
        if (downloadId == FAILED_ID) {
            onDone(false)
            return
        }
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    if (intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, FAILED_ID) != downloadId) return
                    runCatching { appContext.unregisterReceiver(this) }
                    onDone(installDownloadedApk(fileName))
                }
            }
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /**
     * True when Android lets NEXO install the APK it downloads ("Install unknown
     * apps" for NEXO). Asked BEFORE downloading, so the reader is not sent to
     * settings only after waiting for the whole file.
     */
    fun canInstallPackages(): Boolean = appContext.packageManager.canRequestPackageInstalls()

    /** Opens the "Install unknown apps" switch for NEXO itself. */
    fun openInstallPermissionSettings() {
        runCatching {
            appContext.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${appContext.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** Bytes downloaded so far for [downloadId], or null when the download is unknown. */
    fun progress(downloadId: Long): UpdateDownloadProgress? {
        if (downloadId == FAILED_ID) return null
        val manager = appContext.getSystemService(DownloadManager::class.java) ?: return null
        return runCatching {
            manager.query(DownloadManager.Query().setFilterById(downloadId))?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val downloaded = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                UpdateDownloadProgress(downloadedBytes = downloaded.coerceAtLeast(0), totalBytes = total.takeIf { it > 0 })
            }
        }.getOrNull()
    }

    fun installDownloadedApk(fileName: String): Boolean {
        if (installSource.current() != UpdateInstallSource.SIDELOAD) return false
        val downloadsDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return false
        val apk = File(downloadsDir, fileName)
        if (!apk.exists()) return false
        return try {
            val uri =
                FileProvider.getUriForFile(appContext, appContext.packageName + FILE_PROVIDER_SUFFIX, apk)
            val intent =
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, APK_MIME_TYPE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            appContext.startActivity(intent)
            true
        } catch (err: Exception) {
            false
        }
    }

    private companion object {
        const val FAILED_ID = -1L
        const val FILE_PROVIDER_SUFFIX = ".fileprovider"
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
