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

    val all: List<TranscriptionModel> =
        listOf(
            TranscriptionModel(
                id = "whisper-base-q5_0",
                engine = "whisper",
                label = "Whisper Base (Fast)",
                approxSizeBytes = 59_768_832L,
                languages = listOf("es", "en", "multi"),
                downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_0.bin",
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

class ParakeetTranscriptionEngine : AudiobookTranscriptionEngine {
    override val engineId: String = "parakeet"

    override fun isAvailable(): Boolean = false

    override suspend fun transcribeChapter(
        audioFile: File,
        modelDir: File,
        language: String?,
    ): Result<String> = Result.failure(TranscriptionRuntimeUnavailableException(engineId))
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
) {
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
            try {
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
                    fileSource.download(model.downloadUrl, part) { bytesSoFar, totalBytes ->
                        val total = totalBytes?.takeIf { it > 0L } ?: model.approxSizeBytes
                        val fraction = if (total > 0L) (bytesSoFar.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
                        producer.trySend(
                            TranscriptionDownloadState.Downloading(
                                modelId = modelId,
                                bytesDownloaded = bytesSoFar,
                                totalBytes = totalBytes,
                                fraction = fraction,
                            ),
                        )
                    }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        throw IllegalStateException("Could not finalize model download")
                    }
                }
                producer.send(TranscriptionDownloadState.Success(modelId, target.length()))
            } catch (err: CancellationException) {
                withContext(NonCancellable + ioDispatcher) {
                    part.delete()
                }
                throw err
            } catch (err: Throwable) {
                withContext(ioDispatcher) {
                    part.delete()
                }
                producer.send(TranscriptionDownloadState.Failed(modelId, err.message ?: "Model download failed"))
            }
        }

    suspend fun deleteModel(modelId: String): Boolean =
        withContext(ioDispatcher) {
            val dir = modelDir(modelId)
            if (!dir.exists()) true else dir.deleteRecursively()
        }

    fun fileNameFor(model: TranscriptionModel): String =
        model.downloadUrl
            .substringBefore('?')
            .substringAfterLast('/')
            .ifBlank { "${model.id}.bin" }
}
