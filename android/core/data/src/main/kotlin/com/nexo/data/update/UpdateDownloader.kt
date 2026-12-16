package com.nexo.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.nexo.domain.update.UpdateDownloadState
import com.nexo.domain.update.UpdateInstallSource
import com.nexo.domain.update.UpdateInstallSourceReader
import java.io.File

class UpdateDownloader(
    private val appContext: Context,
    private val coordinator: UpdateDownloadCoordinator,
    private val installSource: UpdateInstallSourceReader = AndroidUpdateInstallSourceReader(appContext),
) {
    fun fileNameFor(
        version: String,
        assetUrl: String,
    ): String {
        val lastSegment = assetUrl.substringAfterLast('/').substringBefore('?')
        return lastSegment.ifBlank { "nexo-update-v$version.apk" }
    }

    fun apkFile(fileName: String): File = File(File(appContext.filesDir, UPDATES_DIR), fileName)

    /** Ready when the APK of this exact release already sits complete on disk. */
    fun existingDownload(
        version: String,
        assetUrl: String,
        sizeBytes: Long,
    ): UpdateDownloadState? {
        val name = fileNameFor(version, assetUrl)
        val file = apkFile(name)
        return if (file.isFile && sizeBytes > 0 && file.length() == sizeBytes) UpdateDownloadState.Ready(name) else null
    }

    /**
     * Refuses to start for a build a store installed. The check lives here as
     * well as in [com.nexo.domain.update.CheckForUpdatesUseCase] because the
     * download is the destructive step: a store-managed build must not even
     * fetch a replacement feed APK.
     */
    fun start(
        version: String,
        assetUrl: String,
        sizeBytes: Long,
        sha256: String,
        wifiOnly: Boolean,
    ): Boolean {
        if (installSource.current() != UpdateInstallSource.SIDELOAD) return false
        val file = apkFile(fileNameFor(version, assetUrl))
        val partial = File(file.path + ApkDownloadEngine.PART_SUFFIX).takeIf { it.exists() }?.length() ?: 0L
        coordinator.publish(UpdateDownloadState.Downloading(partial, sizeBytes.takeIf { it > 0 }))
        val request =
            OneTimeWorkRequestBuilder<UpdateDownloadWorker>()
                .setInputData(
                    workDataOf(
                        UpdateDownloadWorker.KEY_VERSION to version,
                        UpdateDownloadWorker.KEY_URL to assetUrl,
                        UpdateDownloadWorker.KEY_FILE to file.name,
                        UpdateDownloadWorker.KEY_SIZE to sizeBytes,
                        UpdateDownloadWorker.KEY_SHA256 to sha256,
                    ),
                ).setConstraints(
                    Constraints
                        .Builder()
                        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .build(),
                ).setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
        WorkManager
            .getInstance(appContext)
            .enqueueUniqueWork(UpdateDownloadWorker.WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        return true
    }

    fun cancel() {
        WorkManager.getInstance(appContext).cancelUniqueWork(UpdateDownloadWorker.WORK_NAME)
        coordinator.publish(UpdateDownloadState.Idle)
    }

    /**
     * True when Android lets NEXO install the APK it downloads ("Install unknown
     * apps" for NEXO).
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

    fun installDownloadedApk(fileName: String): Boolean {
        if (installSource.current() != UpdateInstallSource.SIDELOAD) return false
        val apk = apkFile(fileName)
        if (!apk.exists()) return false
        return try {
            val uri = FileProvider.getUriForFile(appContext, appContext.packageName + FILE_PROVIDER_SUFFIX, apk)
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

    companion object {
        const val UPDATES_DIR = "updates"
        private const val FILE_PROVIDER_SUFFIX = ".fileprovider"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
