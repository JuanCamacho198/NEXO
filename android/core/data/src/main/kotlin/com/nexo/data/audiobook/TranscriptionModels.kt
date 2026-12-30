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
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

/** Single downloadable file belonging to a multi-file transcription model (e.g. TinyASR). */
data class TranscriptionModelFile(
    val fileName: String,
    val downloadUrl: String,
    val approxSizeBytes: Long,
    val sha256: String,
)

/** Canonical on-demand transcription model registry (matches audiobook-transcript.json). */
data class TranscriptionModel(
    val id: String,
    val engine: String,
    val label: String,
    val approxSizeBytes: Long,
    val languages: List<String>,
    val downloadUrl: String,
    val isDefault: Boolean,
    val companionFiles: List<TranscriptionModelFile> = emptyList(),
)

object TranscriptionModels {
    const val DEFAULT_MODEL_ID = "whisper-base-q5_0"
    const val PARAKEET_MODEL_ID = "parakeet-tdt-0.6b-v3-int8"
    const val TINYASR_MODEL_ID = "tinyasr-en-es-it-pt"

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
            TranscriptionModel(
                id = TINYASR_MODEL_ID,
                engine = "tinyasr",
                label = "TinyASR (ES/EN/IT/PT)",
                approxSizeBytes = 38_731_524L,
                languages = listOf("en", "es", "it", "pt"),
                downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-es-it-pt.tzf.gz",
                isDefault = false,
                companionFiles =
                    listOf(
                        TranscriptionModelFile(
                            fileName = "en-es-it-pt.tzf.gz",
                            downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-es-it-pt.tzf.gz",
                            approxSizeBytes = 32_201_841L,
                            sha256 = "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20",
                        ),
                        TranscriptionModelFile(
                            fileName = "silero_vad.onnx.gz",
                            downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/silero_vad.onnx.gz",
                            approxSizeBytes = 1_936_861L,
                            sha256 = "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
                        ),
                        TranscriptionModelFile(
                            fileName = "tinypar.tpar.gz",
                            downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/tinypar.tpar.gz",
                            approxSizeBytes = 714_826L,
                            sha256 = "cc84c450dd4e4fd84932e09f1e4154cced22ce2026a2e949d26ceeca072a4d50",
                        ),
                        TranscriptionModelFile(
                            fileName = "tinylid.bin.gz",
                            downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/tinylid.bin.gz",
                            approxSizeBytes = 3_877_996L,
                            sha256 = "40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876",
                        ),
                    ),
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

class TinyAsrTranscriptionEngine(
    private val pluginGateway: AsrPluginGateway? = null,
) : AudiobookTranscriptionEngine {
    override val engineId: String = "tinyasr"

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
            modelId = TranscriptionModels.TINYASR_MODEL_ID,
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
    private fun usesPlugin(modelId: String): Boolean {
        if (pluginGateway?.isPluginInstalled() != true) return false
        val model = registry.firstOrNull { it.id == modelId } ?: return false
        return model.engine == ENGINE_PARAKEET || model.engine == ENGINE_TINYASR
    }

    fun models(): List<TranscriptionModel> = registry

    fun modelDir(modelId: String): File = File(modelsDir, modelId)

    fun modelFile(modelId: String): File? {
        val model = registry.firstOrNull { it.id == modelId } ?: return null
        return File(modelDir(modelId), fileNameFor(model))
    }

    fun isInstalled(modelId: String): Boolean {
        val model = registry.firstOrNull { it.id == modelId } ?: return false
        if (model.companionFiles.isNotEmpty()) {
            val dir = modelDir(modelId)
            return model.companionFiles.all { File(dir, it.fileName).isFile }
        }
        return modelFile(modelId)?.isFile == true
    }

    suspend fun statuses(): List<TranscriptionModelStatus> =
        withContext(ioDispatcher) {
            registry.map { model ->
                if (usesPlugin(model.id)) {
                    val gateway = pluginGateway!!
                    val installed = gateway.isModelInstalled(model.id)
                    val sizeBytes = if (installed) gateway.getModelSizeBytes(model.id) else 0L
                    TranscriptionModelStatus(model = model, installed = installed, sizeBytes = sizeBytes)
                } else {
                    localStatusFor(model)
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
            val delegateToPlugin = usesPlugin(modelId)
            val tempArtifacts = mutableListOf<File>()
            try {
                val finalSizeBytes =
                    withContext(ioDispatcher) {
                        dir.mkdirs()
                        producer.trySend(
                            TranscriptionDownloadState.Downloading(
                                modelId = modelId,
                                bytesDownloaded = 0L,
                                totalBytes = model.approxSizeBytes,
                                fraction = 0f,
                            ),
                        )
                        val downloadWeight = if (delegateToPlugin) PLUGIN_DOWNLOAD_WEIGHT else 1f
                        val payloadFile =
                            if (model.companionFiles.isNotEmpty()) {
                                downloadCompanionBundle(
                                    model = model,
                                    dir = dir,
                                    delegateToPlugin = delegateToPlugin,
                                    downloadWeight = downloadWeight,
                                    tempArtifacts = tempArtifacts,
                                    emitProgress = { downloaded, total, fraction ->
                                        producer.trySend(
                                            TranscriptionDownloadState.Downloading(
                                                modelId = modelId,
                                                bytesDownloaded = downloaded,
                                                totalBytes = total,
                                                fraction = fraction,
                                            ),
                                        )
                                    },
                                )
                            } else {
                                downloadSingleFile(
                                    model = model,
                                    dir = dir,
                                    downloadWeight = downloadWeight,
                                    tempArtifacts = tempArtifacts,
                                    emitProgress = { downloaded, total, fraction ->
                                        producer.trySend(
                                            TranscriptionDownloadState.Downloading(
                                                modelId = modelId,
                                                bytesDownloaded = downloaded,
                                                totalBytes = total,
                                                fraction = fraction,
                                            ),
                                        )
                                    },
                                )
                            }

                        if (delegateToPlugin) {
                            installIntoPlugin(
                                model = model,
                                dir = dir,
                                archiveFile = payloadFile,
                                tempArtifacts = tempArtifacts,
                                emitProgress = { downloaded, total, fraction ->
                                    producer.trySend(
                                        TranscriptionDownloadState.Downloading(
                                            modelId = modelId,
                                            bytesDownloaded = downloaded,
                                            totalBytes = total,
                                            fraction = fraction,
                                        ),
                                    )
                                },
                            )
                        } else if (model.companionFiles.isNotEmpty()) {
                            model.companionFiles.sumOf { File(dir, it.fileName).length() }
                        } else {
                            payloadFile.length()
                        }
                    }
                producer.send(TranscriptionDownloadState.Success(modelId, finalSizeBytes))
            } catch (err: CancellationException) {
                withContext(NonCancellable + ioDispatcher) {
                    cleanupTempArtifacts(tempArtifacts, dir, delegateToPlugin)
                }
                throw err
            } catch (err: Throwable) {
                withContext(ioDispatcher) {
                    cleanupTempArtifacts(tempArtifacts, dir, delegateToPlugin)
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

    private fun localStatusFor(model: TranscriptionModel): TranscriptionModelStatus {
        val dir = modelDir(model.id)
        if (model.companionFiles.isNotEmpty()) {
            val allPresent = model.companionFiles.all { File(dir, it.fileName).isFile }
            val existingBytes =
                dir
                    .listFiles()
                    ?.filter { it.isFile }
                    ?.sumOf { it.length() } ?: 0L
            return TranscriptionModelStatus(model = model, installed = allPresent, sizeBytes = existingBytes)
        }
        val file = File(dir, fileNameFor(model))
        if (file.isFile) {
            return TranscriptionModelStatus(model = model, installed = true, sizeBytes = file.length())
        }
        val partialBytes = File(file.parentFile, "${file.name}.part").let { if (it.isFile) it.length() else 0L }
        val existingBytes =
            file.parentFile
                ?.listFiles()
                ?.filter { it.isFile }
                ?.sumOf { it.length() } ?: 0L
        return TranscriptionModelStatus(
            model = model,
            installed = false,
            sizeBytes = maxOf(partialBytes, existingBytes),
        )
    }

    private suspend fun downloadSingleFile(
        model: TranscriptionModel,
        dir: File,
        downloadWeight: Float,
        tempArtifacts: MutableList<File>,
        emitProgress: (Long, Long?, Float) -> Unit,
    ): File {
        val target = File(dir, fileNameFor(model))
        val part = File(dir, "${target.name}.part")
        tempArtifacts.add(part)
        tempArtifacts.add(target)
        part.delete()
        fileSource.download(model.downloadUrl, part) { bytesSoFar, totalBytes ->
            val total = totalBytes?.takeIf { it > 0L } ?: model.approxSizeBytes
            val rawFraction =
                if (total > 0L) (bytesSoFar.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
            emitProgress(bytesSoFar, totalBytes, rawFraction * downloadWeight)
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            throw IllegalStateException("Could not finalize model download")
        }
        return target
    }

    @Suppress("LongParameterList")
    private suspend fun downloadCompanionBundle(
        model: TranscriptionModel,
        dir: File,
        delegateToPlugin: Boolean,
        downloadWeight: Float,
        tempArtifacts: MutableList<File>,
        emitProgress: (Long, Long?, Float) -> Unit,
    ): File {
        val totalExpectedBytes =
            model.companionFiles
                .sumOf { it.approxSizeBytes }
                .takeIf { it > 0L } ?: model.approxSizeBytes
        val downloadedFiles = mutableListOf<File>()
        var completedBytes = 0L

        for (spec in model.companionFiles) {
            val target = File(dir, spec.fileName)
            val part = File(dir, "${spec.fileName}.part")
            tempArtifacts.add(part)
            if (delegateToPlugin) {
                tempArtifacts.add(target)
            }
            part.delete()
            fileSource.download(spec.downloadUrl, part) { bytesSoFar, _ ->
                val aggregate = completedBytes + bytesSoFar
                val rawFraction =
                    if (totalExpectedBytes > 0L) {
                        (aggregate.toDouble() / totalExpectedBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                emitProgress(aggregate, totalExpectedBytes, rawFraction * downloadWeight)
            }
            if (spec.sha256.isNotBlank()) {
                val actualSha = computeSha256Hex(part)
                if (!actualSha.equals(spec.sha256, ignoreCase = true)) {
                    part.delete()
                    throw SecurityException("SHA-256 mismatch for ${spec.fileName}: expected ${spec.sha256}, got $actualSha")
                }
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                throw IllegalStateException("Could not finalize download for ${spec.fileName}")
            }
            completedBytes += target.length()
            downloadedFiles.add(target)
        }

        if (!delegateToPlugin) {
            return downloadedFiles.first()
        }

        val bundleTar = File(dir, "${model.id}.tar")
        tempArtifacts.add(bundleTar)
        writePosixTarBundle(downloadedFiles, bundleTar)
        return bundleTar
    }

    private suspend fun installIntoPlugin(
        model: TranscriptionModel,
        dir: File,
        archiveFile: File,
        tempArtifacts: List<File>,
        emitProgress: (Long, Long?, Float) -> Unit,
    ): Long {
        val gateway = pluginGateway!!
        val installResult =
            try {
                gateway.installModel(model.id, archiveFile) { extractFraction ->
                    val combined =
                        PLUGIN_DOWNLOAD_WEIGHT +
                            (1f - PLUGIN_DOWNLOAD_WEIGHT) * extractFraction.coerceIn(0f, 1f)
                    emitProgress(archiveFile.length(), archiveFile.length(), combined.coerceIn(0f, 1f))
                }
            } finally {
                cleanupTempArtifacts(tempArtifacts, dir, deleteTargets = true)
            }
        installResult.getOrThrow()
        return gateway.getModelSizeBytes(model.id).takeIf { it > 0L } ?: model.approxSizeBytes
    }

    private fun cleanupTempArtifacts(
        artifacts: List<File>,
        dir: File,
        deleteTargets: Boolean,
    ) {
        for (file in artifacts) {
            if (deleteTargets || file.name.endsWith(".part") || file.name.endsWith(".tar")) {
                file.delete()
            }
        }
        if (dir.listFiles().isNullOrEmpty()) {
            dir.delete()
        }
    }

    private fun computeSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        val bytes = digest.digest()
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and HEX_MASK
            chars[i * 2] = HEX_ALPHABET[v ushr HEX_SHIFT]
            chars[i * 2 + 1] = HEX_ALPHABET[v and HEX_NIBBLE_MASK]
        }
        return String(chars)
    }

    /**
     * Packs downloaded `.gz` companion files into a single uncompressed POSIX ustar `.tar`
     * archive so they cross the existing `INexoAsrService.installModel` AIDL contract in one
     * `ParcelFileDescriptor` with zero re-compression overhead.
     */
    private fun writePosixTarBundle(
        files: List<File>,
        outputTar: File,
    ) {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        val zeroBlock = ByteArray(TAR_BLOCK_SIZE)
        FileOutputStream(outputTar).use { fos ->
            for (file in files) {
                val size = file.length()
                val header = buildPosixTarHeader(file.name, size)
                fos.write(header)
                FileInputStream(file).use { fis ->
                    while (true) {
                        val read = fis.read(buffer)
                        if (read == -1) break
                        fos.write(buffer, 0, read)
                    }
                }
                val rem = (size % TAR_BLOCK_SIZE).toInt()
                if (rem != 0) {
                    fos.write(zeroBlock, 0, TAR_BLOCK_SIZE - rem)
                }
            }
            // Two 512-byte zero blocks terminate a standard tar archive.
            fos.write(zeroBlock)
            fos.write(zeroBlock)
        }
    }

    private fun buildPosixTarHeader(
        name: String,
        size: Long,
    ): ByteArray {
        val header = ByteArray(TAR_BLOCK_SIZE)
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        require(nameBytes.size <= TAR_NAME_MAX_LEN) { "Tar entry name too long: $name" }
        System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)
        writeAscii(header, TAR_MODE_OFFSET, "0000644\u0000")
        writeAscii(header, TAR_UID_OFFSET, "0000000\u0000")
        writeAscii(header, TAR_GID_OFFSET, "0000000\u0000")
        writeAscii(
            header,
            TAR_SIZE_OFFSET,
            java.lang.Long
                .toOctalString(size)
                .padStart(TAR_OCTAL_FIELD_LEN, '0') + "\u0000",
        )
        writeAscii(header, TAR_MTIME_OFFSET, "00000000000\u0000")
        for (i in TAR_CHECKSUM_OFFSET until TAR_CHECKSUM_OFFSET + TAR_CHECKSUM_LEN) {
            header[i] = ' '.code.toByte()
        }
        header[TAR_TYPEFLAG_OFFSET] = '0'.code.toByte()
        writeAscii(header, TAR_MAGIC_OFFSET, "ustar\u0000")
        writeAscii(header, TAR_VERSION_OFFSET, "00")

        var checksum = 0
        for (b in header) {
            checksum += b.toInt() and HEX_MASK
        }
        val checksumStr = Integer.toOctalString(checksum).padStart(TAR_CHECKSUM_DIGITS, '0') + "\u0000 "
        writeAscii(header, TAR_CHECKSUM_OFFSET, checksumStr)
        return header
    }

    private fun writeAscii(
        target: ByteArray,
        offset: Int,
        value: String,
    ) {
        val bytes = value.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, target, offset, bytes.size)
    }

    private companion object {
        const val ENGINE_PARAKEET = "parakeet"
        const val ENGINE_TINYASR = "tinyasr"
        const val PLUGIN_DOWNLOAD_WEIGHT = 0.85f
        const val COPY_BUFFER_SIZE = 32 * 1024
        const val HEX_MASK = 0xFF
        const val HEX_NIBBLE_MASK = 0x0F
        const val HEX_SHIFT = 4
        const val HEX_ALPHABET = "0123456789abcdef"

        const val TAR_BLOCK_SIZE = 512
        const val TAR_NAME_MAX_LEN = 100
        const val TAR_MODE_OFFSET = 100
        const val TAR_UID_OFFSET = 108
        const val TAR_GID_OFFSET = 116
        const val TAR_SIZE_OFFSET = 124
        const val TAR_OCTAL_FIELD_LEN = 11
        const val TAR_MTIME_OFFSET = 136
        const val TAR_CHECKSUM_OFFSET = 148
        const val TAR_CHECKSUM_LEN = 8
        const val TAR_CHECKSUM_DIGITS = 6
        const val TAR_TYPEFLAG_OFFSET = 156
        const val TAR_MAGIC_OFFSET = 257
        const val TAR_VERSION_OFFSET = 263
    }
}
