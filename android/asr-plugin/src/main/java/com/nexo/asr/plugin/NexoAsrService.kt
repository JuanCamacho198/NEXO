package com.nexo.asr.plugin

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.nexo.asr.contract.AsrPluginContract
import com.nexo.asr.contract.INexoAsrCallback
import com.nexo.asr.contract.INexoAsrService
import com.nexo.asr.contract.SigningCertVerifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Bound AIDL service exposing on-device speech recognition backed by `sherpa-onnx`
 * (NeMo Parakeet TDT). Every Binder entry point verifies the caller's signing certificate
 * against [AsrPluginContract.HOST_PACKAGE].
 */
class NexoAsrService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val recognizerLock = Any()
    private var cachedModelId: String? = null
    private var cachedRecognizer: OfflineRecognizer? = null

    private val modelsRootDir: File
        get() = File(filesDir, MODELS_DIR_NAME)

    private val binder =
        object : INexoAsrService.Stub() {
            override fun getProtocolVersion(): Int {
                enforceCallerSignature()
                return AsrPluginContract.PROTOCOL_VERSION
            }

            override fun getSupportedEngines(): Array<String> {
                enforceCallerSignature()
                return arrayOf(AsrPluginContract.ENGINE_PARAKEET)
            }

            override fun isModelInstalled(modelId: String): Boolean {
                enforceCallerSignature()
                ModelArchiveExtractor.validateModelId(modelId)
                return resolveModelFiles(File(modelsRootDir, modelId)) != null
            }

            override fun getModelSizeBytes(modelId: String): Long {
                enforceCallerSignature()
                ModelArchiveExtractor.validateModelId(modelId)
                val dir = File(modelsRootDir, modelId)
                if (!dir.exists()) return 0L
                return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            }

            override fun deleteModel(modelId: String): Boolean {
                enforceCallerSignature()
                ModelArchiveExtractor.validateModelId(modelId)
                releaseRecognizerIfMatches(modelId)
                val dir = File(modelsRootDir, modelId)
                if (!dir.exists()) return false
                return dir.deleteRecursively()
            }

            override fun installModel(
                modelId: String,
                archivePfd: ParcelFileDescriptor?,
                callback: INexoAsrCallback?,
            ): String {
                enforceCallerSignature()
                ModelArchiveExtractor.validateModelId(modelId)
                requireNotNull(archivePfd) { "archivePfd must not be null" }

                val jobId = UUID.randomUUID().toString()
                val job =
                    serviceScope.launch {
                        try {
                            archivePfd.use { pfd ->
                                safeProgress(callback, 0f, STAGE_EXTRACTING)
                                releaseRecognizerIfMatches(modelId)
                                ModelArchiveExtractor.extractTarBz2(
                                    archivePfd = pfd,
                                    modelsRootDir = modelsRootDir,
                                    modelId = modelId,
                                    onProgress = { fraction ->
                                        safeProgress(callback, fraction, STAGE_EXTRACTING)
                                    },
                                    isCancelled = { !isActive },
                                )
                                if (resolveModelFiles(File(modelsRootDir, modelId)) == null) {
                                    File(modelsRootDir, modelId).deleteRecursively()
                                    safeError(
                                        callback,
                                        ERR_INVALID_MODEL,
                                        "Extracted archive is missing required ONNX/tokens files",
                                    )
                                    return@launch
                                }
                                safeProgress(callback, 1f, STAGE_COMPLETE)
                                safeComplete(callback, "")
                            }
                        } catch (_: CancellationException) {
                            safeError(callback, ERR_CANCELLED, "Model installation cancelled")
                        } catch (e: SecurityException) {
                            Log.w(TAG, "Blocked unsafe model archive for $modelId", e)
                            safeError(callback, ERR_SECURITY, e.message ?: "Unsafe model archive")
                        } catch (t: Throwable) {
                            Log.e(TAG, "Failed to install model $modelId", t)
                            safeError(callback, ERR_INSTALL_FAILED, t.message ?: "Model installation failed")
                        } finally {
                            activeJobs.remove(jobId)
                        }
                    }
                activeJobs[jobId] = job
                return jobId
            }

            override fun transcribe(
                audioPfd: ParcelFileDescriptor?,
                modelId: String,
                language: String?,
                callback: INexoAsrCallback?,
            ): String {
                enforceCallerSignature()
                ModelArchiveExtractor.validateModelId(modelId)
                requireNotNull(audioPfd) { "audioPfd must not be null" }

                val jobId = UUID.randomUUID().toString()
                val job =
                    serviceScope.launch {
                        try {
                            audioPfd.use { pfd ->
                                val modelDir = File(modelsRootDir, modelId)
                                val modelFiles = resolveModelFiles(modelDir)
                                if (modelFiles == null) {
                                    safeError(callback, ERR_MODEL_NOT_INSTALLED, "Model '$modelId' is not installed")
                                    return@launch
                                }

                                safeProgress(callback, 0.02f, STAGE_DECODING)
                                val samples =
                                    AudioPcmDecoder.decodeToMono16k(
                                        audioPfd = pfd,
                                        isCancelled = { !isActive },
                                    )
                                if (samples.isEmpty()) {
                                    safeProgress(callback, 1f, STAGE_COMPLETE)
                                    safeComplete(callback, "WEBVTT\n")
                                    return@launch
                                }

                                safeProgress(callback, 0.15f, STAGE_LOADING_MODEL)
                                val recognizer = getOrCreateRecognizer(modelId, modelFiles)

                                val chunkSize = CHUNK_DURATION_SEC * AudioPcmDecoder.TARGET_SAMPLE_RATE
                                val totalChunks = ((samples.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
                                val allTokens = mutableListOf<WebVttFormatter.TimedToken>()

                                for (chunkIndex in 0 until totalChunks) {
                                    if (!isActive) {
                                        throw CancellationException("Transcription cancelled")
                                    }

                                    val startSample = chunkIndex * chunkSize
                                    val endSample = minOf(startSample + chunkSize, samples.size)
                                    val chunk = samples.copyOfRange(startSample, endSample)
                                    val chunkOffsetSec = startSample.toFloat() / AudioPcmDecoder.TARGET_SAMPLE_RATE

                                    val stream = recognizer.createStream()
                                    try {
                                        stream.acceptWaveform(chunk, AudioPcmDecoder.TARGET_SAMPLE_RATE)
                                        recognizer.decode(stream)
                                        val result = recognizer.getResult(stream)
                                        allTokens.addAll(
                                            WebVttFormatter.toTimedTokens(
                                                tokens = result.tokens,
                                                timestamps = result.timestamps,
                                                durations = result.durations,
                                                timeOffsetSec = chunkOffsetSec,
                                            ),
                                        )
                                    } finally {
                                        stream.release()
                                    }

                                    val progress = 0.15f + 0.80f * ((chunkIndex + 1).toFloat() / totalChunks.toFloat())
                                    safeProgress(callback, progress.coerceIn(0.15f, 0.95f), STAGE_TRANSCRIBING)
                                }

                                safeProgress(callback, 0.98f, STAGE_FORMATTING)
                                val webVtt = WebVttFormatter.formatTimedTokens(allTokens)
                                safeProgress(callback, 1f, STAGE_COMPLETE)
                                safeComplete(callback, webVtt)
                            }
                        } catch (_: CancellationException) {
                            safeError(callback, ERR_CANCELLED, "Transcription cancelled")
                        } catch (t: Throwable) {
                            Log.e(TAG, "Transcription failed for model=$modelId", t)
                            safeError(callback, ERR_TRANSCRIBE_FAILED, t.message ?: "Transcription failed")
                        } finally {
                            activeJobs.remove(jobId)
                        }
                    }
                activeJobs[jobId] = job
                return jobId
            }

            override fun cancel(jobId: String) {
                enforceCallerSignature()
                activeJobs.remove(jobId)?.cancel()
            }
        }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        synchronized(recognizerLock) {
            runCatching { cachedRecognizer?.release() }
            cachedRecognizer = null
            cachedModelId = null
        }
    }

    private fun enforceCallerSignature() {
        val callingUid = Binder.getCallingUid()
        if (!SigningCertVerifier.isCallerAllowed(this, callingUid, AsrPluginContract.HOST_PACKAGE)) {
            throw SecurityException("Caller UID $callingUid is not authorized to access NexoAsrService")
        }
    }

    private fun getOrCreateRecognizer(
        modelId: String,
        modelFiles: ParakeetModelFiles,
    ): OfflineRecognizer =
        synchronized(recognizerLock) {
            val existing = cachedRecognizer
            if (existing != null && cachedModelId == modelId) {
                return@synchronized existing
            }
            runCatching { existing?.release() }
            cachedRecognizer = null
            cachedModelId = null

            val numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val config =
                OfflineRecognizerConfig(
                    featConfig =
                        FeatureConfig(
                            sampleRate = AudioPcmDecoder.TARGET_SAMPLE_RATE,
                            featureDim = 80,
                        ),
                    modelConfig =
                        OfflineModelConfig(
                            transducer =
                                OfflineTransducerModelConfig(
                                    encoder = modelFiles.encoder.absolutePath,
                                    decoder = modelFiles.decoder.absolutePath,
                                    joiner = modelFiles.joiner.absolutePath,
                                ),
                            tokens = modelFiles.tokens.absolutePath,
                            modelType = MODEL_TYPE_NEMO_TRANSDUCER,
                            numThreads = numThreads,
                            provider = "cpu",
                            debug = false,
                        ),
                    decodingMethod = "greedy_search",
                )
            val created = OfflineRecognizer(assetManager = null, config = config)
            cachedRecognizer = created
            cachedModelId = modelId
            created
        }

    private fun releaseRecognizerIfMatches(modelId: String) {
        synchronized(recognizerLock) {
            if (cachedModelId == modelId) {
                runCatching { cachedRecognizer?.release() }
                cachedRecognizer = null
                cachedModelId = null
            }
        }
    }

    private fun resolveModelFiles(modelDir: File): ParakeetModelFiles? {
        if (!modelDir.isDirectory) return null
        val tokens = File(modelDir, "tokens.txt").takeIf { it.isFile } ?: return null
        val encoder = findOnnxFile(modelDir, "encoder") ?: return null
        val decoder = findOnnxFile(modelDir, "decoder") ?: return null
        val joiner = findOnnxFile(modelDir, "joiner") ?: return null
        return ParakeetModelFiles(
            encoder = encoder,
            decoder = decoder,
            joiner = joiner,
            tokens = tokens,
        )
    }

    private fun findOnnxFile(
        modelDir: File,
        prefix: String,
    ): File? {
        val int8 = File(modelDir, "$prefix.int8.onnx")
        if (int8.isFile) return int8
        val full = File(modelDir, "$prefix.onnx")
        if (full.isFile) return full
        return modelDir
            .listFiles()
            ?.firstOrNull { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".onnx") }
    }

    private fun safeProgress(
        callback: INexoAsrCallback?,
        fraction: Float,
        stage: String,
    ) {
        if (callback == null) return
        try {
            callback.onProgress(fraction, stage)
        } catch (e: RemoteException) {
            Log.w(TAG, "Callback onProgress failed", e)
        }
    }

    private fun safeComplete(
        callback: INexoAsrCallback?,
        webVtt: String,
    ) {
        if (callback == null) return
        try {
            callback.onComplete(webVtt)
        } catch (e: RemoteException) {
            Log.w(TAG, "Callback onComplete failed", e)
        }
    }

    private fun safeError(
        callback: INexoAsrCallback?,
        code: String,
        message: String,
    ) {
        if (callback == null) return
        try {
            callback.onError(code, message)
        } catch (e: RemoteException) {
            Log.w(TAG, "Callback onError failed", e)
        }
    }

    private data class ParakeetModelFiles(
        val encoder: File,
        val decoder: File,
        val joiner: File,
        val tokens: File,
    )

    companion object {
        private const val TAG = "NexoAsrService"
        private const val MODELS_DIR_NAME = "models"
        private const val MODEL_TYPE_NEMO_TRANSDUCER = "nemo_transducer"
        private const val CHUNK_DURATION_SEC = 30

        private const val STAGE_EXTRACTING = "extracting"
        private const val STAGE_DECODING = "decoding"
        private const val STAGE_LOADING_MODEL = "loading_model"
        private const val STAGE_TRANSCRIBING = "transcribing"
        private const val STAGE_FORMATTING = "formatting"
        private const val STAGE_COMPLETE = "complete"

        private const val ERR_CANCELLED = "CANCELLED"
        private const val ERR_SECURITY = "SECURITY_ERROR"
        private const val ERR_INVALID_MODEL = "INVALID_MODEL"
        private const val ERR_MODEL_NOT_INSTALLED = "MODEL_NOT_INSTALLED"
        private const val ERR_INSTALL_FAILED = "INSTALL_FAILED"
        private const val ERR_TRANSCRIBE_FAILED = "TRANSCRIBE_FAILED"
    }
}
