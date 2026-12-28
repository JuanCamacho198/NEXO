package com.nexo.data.audiobook

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.nexo.data.update.ApkDownloadEngine
import com.nexo.data.update.ApkDownloadRequest
import com.nexo.data.update.UpdateDownloader
import com.nexo.data.update.UpdateFeedService
import com.nexo.domain.update.UpdateDownloadState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File

sealed interface AsrPluginInstallState {
    data object Idle : AsrPluginInstallState

    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long?,
        val fraction: Float,
    ) : AsrPluginInstallState

    data class ReadyToInstall(
        val apkFile: File,
    ) : AsrPluginInstallState

    data object PermissionRequired : AsrPluginInstallState

    data class Failed(
        val message: String,
    ) : AsrPluginInstallState
}

/**
 * Downloads and launches installation of the optional `com.nexo.asr.plugin` APK
 * using [ApkDownloadEngine], [UpdateFeedService] (with stable GitHub release
 * fallback), and Android's `FileProvider` package installer flow.
 */
class AsrPluginInstaller(
    private val context: Context,
    private val downloadEngine: ApkDownloadEngine,
    private val updateFeedService: UpdateFeedService? = null,
) {
    private val appContext: Context = context.applicationContext

    fun apkFile(): File = File(File(appContext.filesDir, UpdateDownloader.UPDATES_DIR), APK_FILE_NAME)

    fun canRequestPackageInstalls(): Boolean = appContext.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings() {
        runCatching {
            appContext.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${appContext.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun launchInstall(apk: File = apkFile()): Boolean {
        if (!apk.isFile) return false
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
        } catch (_: Exception) {
            false
        }
    }

    fun downloadPlugin(): Flow<AsrPluginInstallState> =
        flow {
            val release = updateFeedService?.fetchAsrPluginRelease()
            val url = release?.url?.takeIf { it.isNotBlank() } ?: FALLBACK_APK_URL
            val expectedSize = release?.size ?: 0L
            val sha256 = release?.sha256.orEmpty()
            val target = apkFile()

            emit(AsrPluginInstallState.Downloading(0L, expectedSize.takeIf { it > 0L }, 0f))

            downloadEngine
                .download(
                    ApkDownloadRequest(
                        url = url,
                        target = target,
                        expectedSize = expectedSize,
                        sha256 = sha256,
                    ),
                ).collect { state ->
                    when (state) {
                        UpdateDownloadState.Idle -> {
                            emit(AsrPluginInstallState.Idle)
                        }

                        is UpdateDownloadState.Downloading -> {
                            val total = state.totalBytes?.takeIf { it > 0L } ?: APPROX_PLUGIN_SIZE_BYTES
                            val fraction = (state.downloadedBytes.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
                            emit(AsrPluginInstallState.Downloading(state.downloadedBytes, state.totalBytes, fraction))
                        }

                        is UpdateDownloadState.Ready -> {
                            if (canRequestPackageInstalls()) {
                                emit(AsrPluginInstallState.ReadyToInstall(target))
                            } else {
                                emit(AsrPluginInstallState.PermissionRequired)
                            }
                        }

                        is UpdateDownloadState.Stalled -> {
                            emit(AsrPluginInstallState.Failed("Download stalled"))
                        }

                        is UpdateDownloadState.Failed -> {
                            emit(AsrPluginInstallState.Failed(state.error.name))
                        }
                    }
                }
        }

    companion object {
        const val FALLBACK_APK_URL =
            "https://github.com/JuanCamacho198/NEXO/releases/download/android-latest/nexo-asr-plugin-arm64.apk"
        const val APK_FILE_NAME = "nexo-asr-plugin-arm64.apk"
        private const val APPROX_PLUGIN_SIZE_BYTES = 27L * 1024L * 1024L
        private const val FILE_PROVIDER_SUFFIX = ".fileprovider"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
