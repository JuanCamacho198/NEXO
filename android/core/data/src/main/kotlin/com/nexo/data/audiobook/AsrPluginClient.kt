package com.nexo.data.audiobook

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.nexo.asr.contract.AsrPluginContract
import com.nexo.asr.contract.INexoAsrCallback
import com.nexo.asr.contract.INexoAsrService
import com.nexo.asr.contract.SigningCertVerifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.coroutines.resume

/**
 * Abstraction over the out-of-process NEXO ASR plugin Binder service so
 * engines, model managers, and UI can be unit-tested without real IPC.
 */
interface AsrPluginGateway {
    fun isPluginInstalled(): Boolean

    suspend fun isModelInstalled(modelId: String): Boolean

    suspend fun getModelSizeBytes(modelId: String): Long

    suspend fun deleteModel(modelId: String): Boolean

    suspend fun installModel(
        modelId: String,
        archiveFile: File,
        onProgress: (Float) -> Unit = {},
    ): Result<Unit>

    suspend fun transcribe(
        audioFile: File,
        modelId: String,
        language: String? = null,
        onProgress: (Float) -> Unit = {},
    ): Result<String>
}

/**
 * Android Binder client for `com.nexo.asr.plugin`.
 *
 * Verifies package presence and matching signing certificate before binding,
 * binds on demand with `BIND_AUTO_CREATE`, and guarantees that both
 * `ServiceConnection` and `ParcelFileDescriptor` instances are always released.
 */
class AndroidAsrPluginClient(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AsrPluginGateway {
    private val appContext: Context = context.applicationContext

    override fun isPluginInstalled(): Boolean {
        val pm = appContext.packageManager
        if (!packageExists(pm, AsrPluginContract.PLUGIN_PACKAGE)) return false
        return SigningCertVerifier.haveMatchingSignature(
            pm,
            appContext.packageName,
            AsrPluginContract.PLUGIN_PACKAGE,
        )
    }

    override suspend fun isModelInstalled(modelId: String): Boolean {
        if (!isPluginInstalled()) return false
        return withContext(ioDispatcher) {
            runCatching {
                withBoundService { service -> service.isModelInstalled(modelId) }
            }.getOrDefault(false)
        }
    }

    override suspend fun getModelSizeBytes(modelId: String): Long {
        if (!isPluginInstalled()) return 0L
        return withContext(ioDispatcher) {
            runCatching {
                withBoundService { service -> service.getModelSizeBytes(modelId) }
            }.getOrDefault(0L)
        }
    }

    override suspend fun deleteModel(modelId: String): Boolean {
        if (!isPluginInstalled()) return false
        return withContext(ioDispatcher) {
            runCatching {
                withBoundService { service -> service.deleteModel(modelId) }
            }.getOrDefault(false)
        }
    }

    override suspend fun installModel(
        modelId: String,
        archiveFile: File,
        onProgress: (Float) -> Unit,
    ): Result<Unit> {
        if (!isPluginInstalled()) {
            return Result.failure(TranscriptionRuntimeUnavailableException(AsrPluginContract.ENGINE_PARAKEET))
        }
        return withContext(ioDispatcher) {
            try {
                ParcelFileDescriptor.open(archiveFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    withBoundService { service ->
                        awaitJob(
                            service = service,
                            onProgress = onProgress,
                            startJob = { callback -> service.installModel(modelId, pfd, callback) },
                        ).map { Unit }
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                Result.failure(err)
            }
        }
    }

    override suspend fun transcribe(
        audioFile: File,
        modelId: String,
        language: String?,
        onProgress: (Float) -> Unit,
    ): Result<String> {
        if (!isPluginInstalled()) {
            return Result.failure(TranscriptionRuntimeUnavailableException(AsrPluginContract.ENGINE_PARAKEET))
        }
        return withContext(ioDispatcher) {
            try {
                ParcelFileDescriptor.open(audioFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    withBoundService { service ->
                        awaitJob(
                            service = service,
                            onProgress = onProgress,
                            startJob = { callback -> service.transcribe(pfd, modelId, language, callback) },
                        )
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                Result.failure(err)
            }
        }
    }

    private suspend fun awaitJob(
        service: INexoAsrService,
        onProgress: (Float) -> Unit,
        startJob: (INexoAsrCallback) -> String?,
    ): Result<String> =
        suspendCancellableCoroutine { cont ->
            val binder = service.asBinder()
            val deathRecipient =
                IBinder.DeathRecipient {
                    if (cont.isActive) {
                        cont.resume(Result.failure(IllegalStateException("ASR plugin process died")))
                    }
                }
            runCatching { binder.linkToDeath(deathRecipient, 0) }
            val unlinkDeath: () -> Unit = { runCatching { binder.unlinkToDeath(deathRecipient, 0) } }

            val callback =
                object : INexoAsrCallback.Stub() {
                    override fun onProgress(
                        fraction: Float,
                        stage: String?,
                    ) {
                        onProgress(fraction.coerceIn(0f, 1f))
                    }

                    override fun onComplete(webVtt: String?) {
                        unlinkDeath()
                        if (cont.isActive) {
                            cont.resume(Result.success(webVtt.orEmpty()))
                        }
                    }

                    override fun onError(
                        code: String?,
                        message: String?,
                    ) {
                        unlinkDeath()
                        if (cont.isActive) {
                            val detail =
                                listOfNotNull(code?.takeIf { it.isNotBlank() }, message?.takeIf { it.isNotBlank() })
                                    .joinToString(": ")
                                    .ifBlank { "ASR plugin error" }
                            cont.resume(Result.failure(IllegalStateException(detail)))
                        }
                    }
                }

            val jobId =
                try {
                    startJob(callback)
                } catch (err: Throwable) {
                    unlinkDeath()
                    if (cont.isActive) {
                        cont.resume(Result.failure(err))
                    }
                    return@suspendCancellableCoroutine
                }

            cont.invokeOnCancellation {
                unlinkDeath()
                if (!jobId.isNullOrBlank()) {
                    runCatching { service.cancel(jobId) }
                }
            }
        }

    private suspend fun <T> withBoundService(block: suspend (INexoAsrService) -> T): T {
        val connected = CompletableDeferred<INexoAsrService>()
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(
                    name: ComponentName?,
                    binder: IBinder?,
                ) {
                    val service = INexoAsrService.Stub.asInterface(binder)
                    if (service != null) {
                        connected.complete(service)
                    } else {
                        connected.completeExceptionally(
                            IllegalStateException("ASR plugin returned null binder"),
                        )
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    if (!connected.isCompleted) {
                        connected.completeExceptionally(
                            IllegalStateException("ASR plugin disconnected before ready"),
                        )
                    }
                }

                override fun onBindingDied(name: ComponentName?) {
                    if (!connected.isCompleted) {
                        connected.completeExceptionally(
                            IllegalStateException("ASR plugin binding died"),
                        )
                    }
                }

                override fun onNullBinding(name: ComponentName?) {
                    if (!connected.isCompleted) {
                        connected.completeExceptionally(
                            IllegalStateException("ASR plugin rejected binding"),
                        )
                    }
                }
            }

        val intent =
            Intent(AsrPluginContract.ACTION_BIND_ASR)
                .setPackage(AsrPluginContract.PLUGIN_PACKAGE)
        val bound = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        if (!bound) {
            runCatching { appContext.unbindService(connection) }
            throw TranscriptionRuntimeUnavailableException(AsrPluginContract.ENGINE_PARAKEET)
        }

        return try {
            val service = withTimeout(BIND_TIMEOUT_MS) { connected.await() }
            block(service)
        } finally {
            withContext(NonCancellable) {
                runCatching { appContext.unbindService(connection) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun packageExists(
        pm: PackageManager,
        packageName: String,
    ): Boolean =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                pm.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    private companion object {
        const val BIND_TIMEOUT_MS = 10_000L
    }
}
