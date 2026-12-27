@file:Suppress("TooManyFunctions")

package com.nexo.data.audiobook

import com.nexo.domain.model.CatalogFileSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import java.io.File

/** Canonical on-demand transcription model registry (matches audiobook-transcript.json). */
data class TranscriptionModel(
    val id: String,
    val engine: String,
    val label: String,
    val approxSizeBytes: Long,
    val languages: List<String>,
    val downloadUrl: String,
    val isDefault: Boolean,
)

object TranscriptionModels {
    const val DEFAULT_MODEL_ID = "whisper-base-q5_0"
    const val PARAKEET_MODEL_ID = "parakeet-tdt-0.6b-v3-int8"

    val all: List<TranscriptionModel> =
        listOf(
            TranscriptionModel(
                id = "whisper-base-q5_0",
                engine = "whisper",
                label = "Whisper Base (Fast)",
                approxSizeBytes = 59_768_832L,
                languages = listOf("es", "en", "multi"),
                downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin",
                isDefault = true,
            ),
            TranscriptionModel(
                id = "parakeet-tdt-0.6b-v3-int8",
                engine = "parakeet",
                label = "Parakeet TDT 0.6B v3 (High Accuracy)",
                approxSizeBytes = 640_000_000L,
                languages = listOf("es", "en", "eu-25"),
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
                isDefault = false,
            ),
        )

    fun find(id: String?): TranscriptionModel? = all.firstOrNull { it.id == id }

    fun defaultModel(): TranscriptionModel = all.first { it.id == DEFAULT_MODEL_ID }

    fun resolveOrDefault(id: String?): TranscriptionModel = find(id) ?: defaultModel()
}

/** Structured failure raised when the on-device transcription runtime is absent. */
class TranscriptionRuntimeUnavailableException(
    val engineId: String,
) : Exception("RuntimeUnavailable: transcription runtime for $engineId is not installed on this build")

/** Pluggable on-device transcription adapter (native bundles stay out of the APK). */
interface AudiobookTranscriptionEngine {
    val engineId: String

    fun isAvailable(): Boolean

    suspend fun transcribeChapter(
        audioFile: File,
        modelDir: File,
        language: String?,
    ): Result<String>
}

class WhisperTranscriptionEngine : AudiobookTranscriptionEngine {
    override val engineId: String = "whisper"

    override fun isAvailable(): Boolean = false

    override suspend fun transcribeChapter(
        audioFile: File,
        modelDir: File,
        language: String?,
    ): Result<String> = Result.failure(TranscriptionRuntimeUnavailableException(engineId))
}

class ParakeetTranscriptionEngine(
    private val pluginGateway: AsrPluginGateway? = null,
) : AudiobookTranscriptionEngine {
    override val engineId: String = "parakeet"

    override fun isAvailable(): Boolean = pluginGateway?.isPluginInstalled() == true

    override suspend fun transcribeChapter(
        audioFile: File,
        modelDir: File,
        language: String?,
    ): Result<String> {
        val gateway = pluginGateway
        if (gateway == null || !gateway.isPluginInstalled()) {
            return Result.failure(TranscriptionRuntimeUnavailableException(engineId))
        }
        return gateway.transcribe(
            audioFile = audioFile,
            modelId = TranscriptionModels.PARAKEET_MODEL_ID,
            language = language,
        )
    }
}

data class TranscriptionModelStatus(
    val model: TranscriptionModel,
    val installed: Boolean,
    val sizeBytes: Long,
)

sealed interface TranscriptionDownloadState {
    data class Downloading(
        val modelId: String,
        val bytesDownloaded: Long,
        val totalBytes: Long?,
        val fraction: Float,
    ) : TranscriptionDownloadState

    data class Success(
        val modelId: String,
        val sizeBytes: Long,
    ) : TranscriptionDownloadState

    data class Failed(
        val modelId: String,
        val message: String,
    ) : TranscriptionDownloadState
}

/**
 * On-demand transcription model manager. Stores each model under
 * `<modelsDir>/<model_id>/` and streams downloads with progress, cancellation
 * cleanup and deletion to free disk space.
 */
class TranscriptionModelManager(
    private val fileSource: CatalogFileSource,
    private val modelsDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val registry: List<TranscriptionModel> = TranscriptionModels.all,
    private val pluginGateway: AsrPluginGateway? = null,
) {
    private fun usesPlugin(modelId: String): Boolean =
        modelId == TranscriptionModels.PARAKEET_MODEL_ID && pluginGateway?.isPluginInstalled() == true

    fun models(): List<TranscriptionModel> = registry

    fun modelDir(modelId: String): File = File(modelsDir, modelId)

    fun modelFile(modelId: String): File? {
        val model = registry.firstOrNull { it.id == modelId } ?: return null
        return File(modelDir(modelId), fileNameFor(model))
    }

    fun isInstalled(modelId: String): Boolean = modelFile(modelId)?.isFile == true

    suspend fun statuses(): List<TranscriptionModelStatus> =
        withContext(ioDispatcher) {
            registry.map { model ->
                if (usesPlugin(model.id)) {
                    val gateway = pluginGateway!!
                    val installed = gateway.isModelInstalled(model.id)
                    val sizeBytes = if (installed) gateway.getModelSizeBytes(model.id) else 0L
                    TranscriptionModelStatus(model = model, installed = installed, sizeBytes = sizeBytes)
                } else {
                    val file = File(modelDir(model.id), fileNameFor(model))
                    if (file.isFile) {
                        TranscriptionModelStatus(model = model, installed = true, sizeBytes = file.length())
                    } else {
                        val partialBytes = File(file.parentFile, "${file.name}.part").let { if (it.isFile) it.length() else 0L }
                        val existingBytes =
                            file.parentFile
                                ?.listFiles()
                                ?.filter { it.isFile }
                                ?.sumOf { it.length() } ?: 0L
                        TranscriptionModelStatus(
                            model = model,
                            installed = false,
                            sizeBytes = maxOf(partialBytes, existingBytes),
                        )
                    }
                }
            }
        }

    fun download(modelId: String): Flow<TranscriptionDownloadState> =
        channelFlow {
            val producer = this
            val model = registry.firstOrNull { it.id == modelId }
            if (model == null) {
                producer.send(TranscriptionDownloadState.Failed(modelId, "Unknown model $modelId"))
                return@channelFlow
            }
            val dir = modelDir(modelId)
            val target = File(dir, fileNameFor(model))
            val part = File(dir, "${target.name}.part")
            val delegateToPlugin = usesPlugin(modelId)
            try {
                val finalSizeBytes =
                    withContext(ioDispatcher) {
                        dir.mkdirs()
                        part.delete()
                        producer.trySend(
                            TranscriptionDownloadState.Downloading(
                                modelId = modelId,
                                bytesDownloaded = 0L,
                                totalBytes = model.approxSizeBytes,
                                fraction = 0f,
                            ),
                        )
                        val downloadWeight = if (delegateToPlugin) PLUGIN_DOWNLOAD_WEIGHT else 1f
                        fileSource.download(model.downloadUrl, part) { bytesSoFar, totalBytes ->
                            val total = totalBytes?.takeIf { it > 0L } ?: model.approxSizeBytes
                            val rawFraction =
                                if (total > 0L) (bytesSoFar.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
                            producer.trySend(
                                TranscriptionDownloadState.Downloading(
                                    modelId = modelId,
                                    bytesDownloaded = bytesSoFar,
                                    totalBytes = totalBytes,
                                    fraction = rawFraction * downloadWeight,
                                ),
                            )
                        }
                        if (target.exists()) target.delete()
                        if (!part.renameTo(target)) {
                            throw IllegalStateException("Could not finalize model download")
                        }
                        if (delegateToPlugin) {
                            val gateway = pluginGateway!!
                            val installResult =
                                try {
                                    gateway.installModel(modelId, target) { extractFraction ->
                                        val combined =
                                            PLUGIN_DOWNLOAD_WEIGHT +
                                                (1f - PLUGIN_DOWNLOAD_WEIGHT) * extractFraction.coerceIn(0f, 1f)
                                        producer.trySend(
                                            TranscriptionDownloadState.Downloading(
                                                modelId = modelId,
                                                bytesDownloaded = target.length(),
                                                totalBytes = target.length(),
                                                fraction = combined.coerceIn(0f, 1f),
                                            ),
                                        )
                                    }
                                } finally {
                                    target.delete()
                                    if (dir.listFiles().isNullOrEmpty()) {
                                        dir.delete()
                                    }
                                }
                            installResult.getOrThrow()
                            gateway.getModelSizeBytes(modelId).takeIf { it > 0L } ?: model.approxSizeBytes
                        } else {
                            target.length()
                        }
                    }
                producer.send(TranscriptionDownloadState.Success(modelId, finalSizeBytes))
            } catch (err: CancellationException) {
                withContext(NonCancellable + ioDispatcher) {
                    part.delete()
                    if (delegateToPlugin) target.delete()
                }
                throw err
            } catch (err: Throwable) {
                withContext(ioDispatcher) {
                    part.delete()
                    if (delegateToPlugin) target.delete()
                }
                producer.send(TranscriptionDownloadState.Failed(modelId, err.message ?: "Model download failed"))
            }
        }

    suspend fun deleteModel(modelId: String): Boolean =
        withContext(ioDispatcher) {
            val localDeleted =
                modelDir(modelId).let { dir ->
                    if (!dir.exists()) true else dir.deleteRecursively()
                }
            if (usesPlugin(modelId)) {
                pluginGateway!!.deleteModel(modelId) && localDeleted
            } else {
                localDeleted
            }
        }

    fun fileNameFor(model: TranscriptionModel): String =
        model.downloadUrl
            .substringBefore('?')
            .substringAfterLast('/')
            .ifBlank { "${model.id}.bin" }

    private companion object {
        const val PLUGIN_DOWNLOAD_WEIGHT = 0.85f
    }
}
