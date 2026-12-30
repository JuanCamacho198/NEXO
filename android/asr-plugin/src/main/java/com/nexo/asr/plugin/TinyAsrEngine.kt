package com.nexo.asr.plugin

import java.io.File
import java.util.concurrent.CancellationException

/**
 * Backend abstraction over [TinyAsrNative] so [TinyAsrEngine] can be unit-tested on
 * the JVM without requiring `libnexo_tinyasr.so`.
 */
internal interface TinyAsrBackend {
    fun isAvailable(): Boolean

    fun load(
        asrPath: String,
        vadPath: String,
        paraPath: String?,
        lidPath: String?,
        threads: Int,
    ): Long

    fun release(modelsHandle: Long)

    fun supportedLangs(modelsHandle: Long): Array<String>

    fun detectLanguage(
        modelsHandle: Long,
        pcm16k: FloatArray,
    ): String?

    fun startSession(
        modelsHandle: Long,
        language: String?,
        beam: Int,
    ): Long

    fun pushPcm(
        sessionHandle: Long,
        pcm16k: FloatArray,
    ): Array<TinyAsrWord>

    fun finishSession(sessionHandle: Long): Array<TinyAsrWord>

    fun closeSession(sessionHandle: Long)
}

internal object JniTinyAsrBackend : TinyAsrBackend {
    override fun isAvailable(): Boolean = TinyAsrNative.isLibraryLoaded

    override fun load(
        asrPath: String,
        vadPath: String,
        paraPath: String?,
        lidPath: String?,
        threads: Int,
    ): Long = TinyAsrNative.nativeLoad(asrPath, vadPath, paraPath, lidPath, threads)

    override fun release(modelsHandle: Long) = TinyAsrNative.nativeRelease(modelsHandle)

    override fun supportedLangs(modelsHandle: Long): Array<String> = TinyAsrNative.nativeSupportedLangs(modelsHandle)

    override fun detectLanguage(
        modelsHandle: Long,
        pcm16k: FloatArray,
    ): String? = TinyAsrNative.nativeDetectLanguage(modelsHandle, pcm16k)

    override fun startSession(
        modelsHandle: Long,
        language: String?,
        beam: Int,
    ): Long = TinyAsrNative.nativeStartSession(modelsHandle, language, beam)

    override fun pushPcm(
        sessionHandle: Long,
        pcm16k: FloatArray,
    ): Array<TinyAsrWord> = TinyAsrNative.nativePushPcm(sessionHandle, pcm16k)

    override fun finishSession(sessionHandle: Long): Array<TinyAsrWord> = TinyAsrNative.nativeFinishSession(sessionHandle)

    override fun closeSession(sessionHandle: Long) = TinyAsrNative.nativeCloseSession(sessionHandle)
}

/**
 * Manages cached TinyASR native models and runs chunked, constant-RAM speech recognition
 * producing WebVTT transcripts compatible with NEXO's audiobook player.
 */
internal class TinyAsrEngine(
    private val backend: TinyAsrBackend = JniTinyAsrBackend,
) {
    data class ModelFiles(
        val asr: File,
        val vad: File,
        val para: File?,
        val lid: File?,
    )

    private val lock = Any()
    private var cachedModelId: String? = null
    private var cachedHandle: Long = 0L

    fun isAvailable(): Boolean = backend.isAvailable()

    fun releaseIfMatches(modelId: String) {
        synchronized(lock) {
            if (cachedModelId == modelId && cachedHandle != 0L) {
                val handle = cachedHandle
                cachedHandle = 0L
                cachedModelId = null
                runCatching { backend.release(handle) }
            }
        }
    }

    fun releaseAll() {
        synchronized(lock) {
            if (cachedHandle != 0L) {
                val handle = cachedHandle
                cachedHandle = 0L
                cachedModelId = null
                runCatching { backend.release(handle) }
            }
        }
    }

    fun transcribeStreaming(
        modelId: String,
        modelFiles: ModelFiles,
        language: String?,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
        streamChunks: (onChunk: (FloatArray, Float) -> Unit) -> Unit,
    ): String {
        if (!backend.isAvailable()) {
            throw IllegalStateException("TinyASR native library is unavailable on this build")
        }

        val modelsHandle = getOrLoadModels(modelId, modelFiles)
        val explicitLang = normalizeExplicitLanguage(language)
        val needsAutoDetect = explicitLang == null && modelFiles.lid != null

        val pendingForLid = if (needsAutoDetect) mutableListOf<FloatArray>() else null
        var pendingSamples = 0
        var sessionHandle = 0L
        val allWords = mutableListOf<TinyAsrWord>()

        fun ensureSessionStarted(bufferedChunks: List<FloatArray>) {
            if (sessionHandle != 0L) return
            val resolvedLang =
                if (explicitLang != null) {
                    explicitLang
                } else {
                    detectLanguageOrDefault(modelsHandle, bufferedChunks)
                }
            sessionHandle = backend.startSession(modelsHandle, resolvedLang, DEFAULT_BEAM)
            if (sessionHandle == 0L) {
                throw IllegalStateException("Failed to start TinyASR transcription session")
            }
            for (buffered in bufferedChunks) {
                if (isCancelled()) throw CancellationException("Transcription cancelled")
                if (buffered.isNotEmpty()) {
                    allWords.addAll(backend.pushPcm(sessionHandle, buffered))
                }
            }
        }

        try {
            streamChunks { chunk, decodeFraction ->
                if (isCancelled()) {
                    throw CancellationException("Transcription cancelled")
                }
                if (chunk.isEmpty()) return@streamChunks

                if (sessionHandle == 0L && pendingForLid != null) {
                    pendingForLid.add(chunk)
                    pendingSamples += chunk.size
                    if (pendingSamples >= LID_PROBE_SAMPLES) {
                        val buffered = pendingForLid.toList()
                        pendingForLid.clear()
                        ensureSessionStarted(buffered)
                    }
                } else {
                    if (sessionHandle == 0L) {
                        ensureSessionStarted(emptyList())
                    }
                    allWords.addAll(backend.pushPcm(sessionHandle, chunk))
                }
                onProgress(decodeFraction.coerceIn(0f, MAX_STREAM_PROGRESS))
            }

            if (isCancelled()) {
                throw CancellationException("Transcription cancelled")
            }

            if (sessionHandle == 0L) {
                val buffered = pendingForLid?.toList().orEmpty()
                pendingForLid?.clear()
                if (buffered.isEmpty()) {
                    return "WEBVTT\n"
                }
                ensureSessionStarted(buffered)
            }

            allWords.addAll(backend.finishSession(sessionHandle))
            return WebVttFormatter.formatTinyAsrWords(allWords)
        } finally {
            if (sessionHandle != 0L) {
                runCatching { backend.closeSession(sessionHandle) }
            }
        }
    }

    private fun getOrLoadModels(
        modelId: String,
        modelFiles: ModelFiles,
    ): Long =
        synchronized(lock) {
            if (cachedHandle != 0L && cachedModelId == modelId) {
                return@synchronized cachedHandle
            }
            if (cachedHandle != 0L) {
                val old = cachedHandle
                cachedHandle = 0L
                cachedModelId = null
                runCatching { backend.release(old) }
            }
            val numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val handle =
                backend.load(
                    asrPath = modelFiles.asr.absolutePath,
                    vadPath = modelFiles.vad.absolutePath,
                    paraPath = modelFiles.para?.absolutePath,
                    lidPath = modelFiles.lid?.absolutePath,
                    threads = numThreads,
                )
            if (handle == 0L) {
                throw IllegalStateException("Failed to load TinyASR model '$modelId'")
            }
            cachedHandle = handle
            cachedModelId = modelId
            handle
        }

    private fun detectLanguageOrDefault(
        modelsHandle: Long,
        chunks: List<FloatArray>,
    ): String? {
        if (chunks.isEmpty()) return null
        val total = chunks.sumOf { it.size }.coerceAtMost(LID_PROBE_SAMPLES)
        if (total == 0) return null
        val probe = FloatArray(total)
        var offset = 0
        for (chunk in chunks) {
            val copyLen = minOf(chunk.size, total - offset)
            if (copyLen <= 0) break
            System.arraycopy(chunk, 0, probe, offset, copyLen)
            offset += copyLen
        }
        return runCatching { backend.detectLanguage(modelsHandle, probe) }.getOrNull()
    }

    private fun normalizeExplicitLanguage(language: String?): String? {
        val trimmed = language?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("auto", ignoreCase = true)) {
            return null
        }
        return trimmed
    }

    companion object {
        const val MODEL_ID_PREFIX = "tinyasr-"
        const val DEFAULT_ASR_FILE_NAME = "en-es-it-pt.tzf"
        const val VAD_FILE_NAME = "silero_vad.onnx"
        const val PARA_FILE_NAME = "tinypar.tpar"
        const val LID_FILE_NAME = "tinylid.bin"
        private const val DEFAULT_BEAM = 4
        private const val LID_PROBE_SAMPLES = AudioPcmDecoder.TARGET_SAMPLE_RATE * 20
        private const val MAX_STREAM_PROGRESS = 0.95f

        val KNOWN_SHA256_BY_FILE: Map<String, String> =
            mapOf(
                "en-es-it-pt.tzf.gz" to "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20",
                "silero_vad.onnx.gz" to "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
                "tinypar.tpar.gz" to "cc84c450dd4e4fd84932e09f1e4154cced22ce2026a2e949d26ceeca072a4d50",
                "tinylid.bin.gz" to "40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876",
            )

        fun isTinyAsrModelId(modelId: String): Boolean = modelId.startsWith(MODEL_ID_PREFIX)

        fun resolveModelFiles(modelDir: File): ModelFiles? {
            if (!modelDir.isDirectory) return null
            val asr =
                File(modelDir, DEFAULT_ASR_FILE_NAME).takeIf { it.isFile }
                    ?: modelDir
                        .listFiles()
                        ?.firstOrNull { it.isFile && it.name.endsWith(".tzf") }
                    ?: return null
            val vad = File(modelDir, VAD_FILE_NAME).takeIf { it.isFile } ?: return null
            val para = File(modelDir, PARA_FILE_NAME).takeIf { it.isFile }
            val lid = File(modelDir, LID_FILE_NAME).takeIf { it.isFile }
            return ModelFiles(asr = asr, vad = vad, para = para, lid = lid)
        }
    }
}
