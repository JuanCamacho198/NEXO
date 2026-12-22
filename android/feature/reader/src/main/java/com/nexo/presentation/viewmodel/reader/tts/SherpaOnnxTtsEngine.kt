package com.nexo.presentation.viewmodel.reader.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.lang.reflect.Method

/**
 * Abstraction over a loaded `sherpa-onnx` [com.k2fsa.sherpa.onnx.OfflineTts] instance.
 */
interface SherpaOnnxSession {
    fun generate(
        text: String,
        speakerId: Int,
        speed: Float,
    ): SynthesizedAudio

    fun release()
}

/**
 * Runtime adapter for `sherpa-onnx` Android AAR (`com.k2fsa.sherpa.onnx.OfflineTts`).
 * Decouples [SherpaOnnxTtsEngine] from the optional native AAR so the build remains
 * self-contained and testable while automatically binding the AAR at runtime when bundled.
 */
interface SherpaOnnxRuntimeAdapter {
    fun isRuntimePresent(): Boolean

    fun unavailableReason(): String

    fun createSession(
        modelFiles: InstalledModelFiles,
        numThreads: Int = DEFAULT_NUM_THREADS,
        provider: String = DEFAULT_PROVIDER,
    ): SherpaOnnxSession

    companion object {
        const val DEFAULT_NUM_THREADS = 2
        const val DEFAULT_PROVIDER = "cpu"
    }
}

/**
 * Reflection-backed bridge that automatically binds `com.k2fsa.sherpa.onnx.OfflineTts`
 * when the official `sherpa-onnx-*.aar` is dropped into `android/app/libs/`.
 * Reports a clear actionable error when the AAR is not yet bundled.
 */
class SherpaOnnxReflectiveBridge : SherpaOnnxRuntimeAdapter {
    private val offlineTtsClass: Class<*>? by lazy {
        runCatching { Class.forName(CLASS_OFFLINE_TTS) }.getOrNull()
    }

    override fun isRuntimePresent(): Boolean = offlineTtsClass != null

    override fun unavailableReason(): String =
        "Neural voice runtime (sherpa-onnx AAR) is not bundled in this build. " +
            "Add sherpa-onnx-*.aar to android/app/libs/ to enable offline Kokoro/Piper voices."

    override fun createSession(
        modelFiles: InstalledModelFiles,
        numThreads: Int,
        provider: String,
    ): SherpaOnnxSession {
        val ttsCls =
            offlineTtsClass
                ?: throw IllegalStateException(unavailableReason())

        val modelConfig = buildModelConfig(modelFiles, numThreads, provider)
        val ttsConfig = buildTtsConfig(modelConfig)

        val assetManagerClass = Class.forName("android.content.res.AssetManager")
        val configClass = Class.forName(CLASS_OFFLINE_TTS_CONFIG)
        val ctor = ttsCls.getConstructor(assetManagerClass, configClass)
        val instance = ctor.newInstance(null, ttsConfig)

        val generateMethod =
            ttsCls.getMethod(
                "generate",
                String::class.java,
                Int::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
            )
        val releaseMethod = runCatching { ttsCls.getMethod("release") }.getOrNull()

        return ReflectiveSherpaOnnxSession(
            instance = instance,
            generateMethod = generateMethod,
            releaseMethod = releaseMethod,
        )
    }

    private fun buildModelConfig(
        modelFiles: InstalledModelFiles,
        numThreads: Int,
        provider: String,
    ): Any {
        val modelConfigClass = Class.forName(CLASS_OFFLINE_TTS_MODEL_CONFIG)
        val modelConfig = modelConfigClass.getDeclaredConstructor().newInstance()

        when (modelFiles) {
            is InstalledModelFiles.Kokoro -> {
                val kokoroClass = Class.forName(CLASS_OFFLINE_TTS_KOKORO_MODEL_CONFIG)
                val kokoro = kokoroClass.getDeclaredConstructor().newInstance()
                invokeSetter(kokoro, "setModel", modelFiles.model.absolutePath)
                invokeSetter(kokoro, "setVoices", modelFiles.voices.absolutePath)
                invokeSetter(kokoro, "setTokens", modelFiles.tokens.absolutePath)
                invokeSetter(kokoro, "setDataDir", modelFiles.dataDir.absolutePath)
                invokeSetter(modelConfig, "setKokoro", kokoro, kokoroClass)
            }
            is InstalledModelFiles.Piper -> {
                val vitsClass = Class.forName(CLASS_OFFLINE_TTS_VITS_MODEL_CONFIG)
                val vits = vitsClass.getDeclaredConstructor().newInstance()
                invokeSetter(vits, "setModel", modelFiles.model.absolutePath)
                invokeSetter(vits, "setTokens", modelFiles.tokens.absolutePath)
                invokeSetter(vits, "setDataDir", modelFiles.dataDir.absolutePath)
                invokeSetter(modelConfig, "setVits", vits, vitsClass)
            }
        }

        invokeSetter(modelConfig, "setNumThreads", numThreads, Int::class.javaPrimitiveType!!)
        invokeSetter(modelConfig, "setProvider", provider)
        invokeSetter(modelConfig, "setDebug", false, Boolean::class.javaPrimitiveType!!)
        return modelConfig
    }

    private fun buildTtsConfig(modelConfig: Any): Any {
        val configClass = Class.forName(CLASS_OFFLINE_TTS_CONFIG)
        val modelConfigClass = Class.forName(CLASS_OFFLINE_TTS_MODEL_CONFIG)
        val config = configClass.getDeclaredConstructor().newInstance()
        invokeSetter(config, "setModel", modelConfig, modelConfigClass)
        return config
    }

    private fun invokeSetter(
        target: Any,
        methodName: String,
        value: Any,
        paramType: Class<*> = value::class.java,
    ) {
        val method = target::class.java.getMethod(methodName, paramType)
        method.invoke(target, value)
    }

    private class ReflectiveSherpaOnnxSession(
        private val instance: Any,
        private val generateMethod: Method,
        private val releaseMethod: Method?,
    ) : SherpaOnnxSession {
        override fun generate(
            text: String,
            speakerId: Int,
            speed: Float,
        ): SynthesizedAudio {
            val generated =
                generateMethod.invoke(instance, text, speakerId, speed)
                    ?: throw IllegalStateException("sherpa-onnx returned null audio")
            val samples =
                generated::class.java.getMethod("getSamples").invoke(generated) as? FloatArray
                    ?: throw IllegalStateException("sherpa-onnx audio missing float samples")
            val sampleRate =
                generated::class.java.getMethod("getSampleRate").invoke(generated) as? Int
                    ?: throw IllegalStateException("sherpa-onnx audio missing sampleRate")
            return SynthesizedAudio(samples = samples, sampleRate = sampleRate)
        }

        override fun release() {
            runCatching { releaseMethod?.invoke(instance) }
        }
    }

    companion object {
        private const val CLASS_OFFLINE_TTS = "com.k2fsa.sherpa.onnx.OfflineTts"
        private const val CLASS_OFFLINE_TTS_CONFIG = "com.k2fsa.sherpa.onnx.OfflineTtsConfig"
        private const val CLASS_OFFLINE_TTS_MODEL_CONFIG = "com.k2fsa.sherpa.onnx.OfflineTtsModelConfig"
        private const val CLASS_OFFLINE_TTS_KOKORO_MODEL_CONFIG = "com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig"
        private const val CLASS_OFFLINE_TTS_VITS_MODEL_CONFIG = "com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig"
    }
}

/**
 * Plays mono 32-bit float PCM buffers with cooperative pause/resume/stop.
 */
interface PcmAudioPlayer {
    suspend fun play(
        audio: SynthesizedAudio,
        onStart: () -> Unit = {},
        onDone: () -> Unit = {},
        onError: (Throwable) -> Unit = {},
    ): Result<Unit>

    fun pause()

    fun resume()

    fun stop()

    fun setVolume(gain: Float) = Unit
}

/**
 * Real Android [AudioTrack] PCM float player (`ENCODING_PCM_FLOAT`,
 * `USAGE_MEDIA` / `CONTENT_TYPE_SPEECH`) with clean pause, resume, and stop.
 */
class AndroidAudioTrackPcmPlayer(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PcmAudioPlayer {
    private val trackLock = Any()

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var isPaused: Boolean = false

    @Volatile
    private var isStopped: Boolean = false

    @Volatile
    private var currentVolume: Float = 1.0f

    override suspend fun play(
        audio: SynthesizedAudio,
        onStart: () -> Unit,
        onDone: () -> Unit,
        onError: (Throwable) -> Unit,
    ): Result<Unit> {
        if (audio.isEmpty) {
            onDone()
            return Result.success(Unit)
        }
        return withContext(ioDispatcher) {
            isStopped = false
            isPaused = false

            val minBufBytes =
                AudioTrack.getMinBufferSize(
                    audio.sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_FLOAT,
                )
            if (minBufBytes <= 0) {
                val err = IllegalStateException("Invalid AudioTrack min buffer size ($minBufBytes) for rate=${audio.sampleRate}")
                onError(err)
                return@withContext Result.failure(err)
            }

            val bufferBytes = maxOf(minBufBytes * 2, CHUNK_SAMPLES * Float.SIZE_BYTES)
            val track =
                runCatching {
                    AudioTrack
                        .Builder()
                        .setAudioAttributes(
                            AudioAttributes
                                .Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        ).setAudioFormat(
                            AudioFormat
                                .Builder()
                                .setSampleRate(audio.sampleRate)
                                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build(),
                        ).setBufferSizeInBytes(bufferBytes)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                }.getOrElse { err ->
                    onError(err)
                    return@withContext Result.failure(err)
                }

            synchronized(trackLock) {
                activeTrack = track
                runCatching { track.setVolume(currentVolume) }
            }

            try {
                track.play()
                onStart()

                var offset = 0
                val total = audio.samples.size
                while (offset < total && !isStopped) {
                    currentCoroutineContext().ensureActive()

                    while (isPaused && !isStopped) {
                        currentCoroutineContext().ensureActive()
                        delay(PAUSE_POLL_MS)
                    }
                    if (isStopped) break

                    val count = minOf(CHUNK_SAMPLES, total - offset)
                    val written = track.write(audio.samples, offset, count, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) {
                        val err = IllegalStateException("AudioTrack.write failed with code $written")
                        onError(err)
                        return@withContext Result.failure(err)
                    }
                    offset += written
                }

                if (!isStopped) {
                    onDone()
                }
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                runCatching { Log.e(TAG, "AudioTrack playback error", err) }
                onError(err)
                Result.failure(err)
            } finally {
                releaseTrack(track)
            }
        }
    }

    override fun pause() {
        isPaused = true
        synchronized(trackLock) {
            runCatching {
                val track = activeTrack
                if (track != null && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                }
            }
        }
    }

    override fun resume() {
        isPaused = false
        synchronized(trackLock) {
            runCatching {
                val track = activeTrack
                if (track != null && track.playState == AudioTrack.PLAYSTATE_PAUSED) {
                    track.play()
                }
            }
        }
    }

    override fun stop() {
        isStopped = true
        isPaused = false
        synchronized(trackLock) {
            val track = activeTrack
            if (track != null) {
                runCatching { track.pause() }
                runCatching { track.flush() }
                runCatching { track.stop() }
            }
        }
    }

    override fun setVolume(gain: Float) {
        val clamped = gain.coerceIn(0f, 1f)
        currentVolume = clamped
        synchronized(trackLock) {
            runCatching { activeTrack?.setVolume(clamped) }
        }
    }

    private fun releaseTrack(track: AudioTrack) {
        synchronized(trackLock) {
            if (activeTrack === track) {
                activeTrack = null
            }
        }
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.stop()
            }
        }
        runCatching { track.flush() }
        runCatching { track.release() }
    }

    companion object {
        private const val TAG = "AndroidAudioTrackPlayer"
        private const val CHUNK_SAMPLES = 2048
        private const val PAUSE_POLL_MS = 25L
    }
}

/**
 * Offline neural TTS engine backed by `sherpa-onnx` (Kokoro-82M & Piper VITS)
 * and Android [AudioTrack] (`docs/READ-ALOUD-CONTRACT.md` §4.2, §6 Phase 2).
 *
 * - Runs ONNX synthesis on [synthDispatcher] (`Dispatchers.Default`) with CPU thread cap (`numThreads = 2`).
 * - Caches the initialized [SherpaOnnxSession] per `packId` so consecutive sentences synthesize
 *   without reloading model weights.
 * - Surfaces clear, actionable errors when the runtime AAR or model files are unavailable.
 */
class SherpaOnnxTtsEngine(
    private val voicePackManager: VoicePackManager,
    private val runtimeAdapter: SherpaOnnxRuntimeAdapter = SherpaOnnxReflectiveBridge(),
    private val pcmPlayer: PcmAudioPlayer = AndroidAudioTrackPcmPlayer(),
    private val synthDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val numThreads: Int = SherpaOnnxRuntimeAdapter.DEFAULT_NUM_THREADS,
    private val provider: String = SherpaOnnxRuntimeAdapter.DEFAULT_PROVIDER,
) : PcmTtsEngine {
    override val id: String = "sherpa-onnx"

    private val sessionMutex = Mutex()
    private var cachedPackId: String? = null
    private var cachedSession: SherpaOnnxSession? = null

    @Volatile
    private var isShutdown: Boolean = false

    override fun isAvailable(): Boolean = !isShutdown && runtimeAdapter.isRuntimePresent()

    override suspend fun synthesize(
        text: String,
        packId: String,
        speakerIndex: Int,
        speed: Float,
    ): Result<SynthesizedAudio> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return Result.success(SynthesizedAudio(FloatArray(0), DEFAULT_SAMPLE_RATE))
        }
        if (isShutdown) {
            return Result.failure(IllegalStateException("Neural TTS engine has been shut down"))
        }
        if (!runtimeAdapter.isRuntimePresent()) {
            return Result.failure(IllegalStateException(runtimeAdapter.unavailableReason()))
        }

        return withContext(synthDispatcher) {
            runCatching {
                val session = getOrCreateSession(packId)
                val clampedSpeed = speed.coerceIn(0.5f, 2.5f)
                session.generate(
                    text = trimmed,
                    speakerId = speakerIndex.coerceAtLeast(0),
                    speed = clampedSpeed,
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                runCatching { Log.e(TAG, "sherpa-onnx synthesis failed for pack=$packId", err) }
            }
        }
    }

    override suspend fun playPcm(
        audio: SynthesizedAudio,
        onStart: () -> Unit,
        onDone: () -> Unit,
        onError: (Throwable) -> Unit,
    ): Result<Unit> {
        if (isShutdown) {
            val err = IllegalStateException("Neural TTS engine has been shut down")
            onError(err)
            return Result.failure(err)
        }
        return pcmPlayer.play(
            audio = audio,
            onStart = onStart,
            onDone = onDone,
            onError = onError,
        )
    }

    override suspend fun speak(
        text: String,
        languageTag: String?,
        speed: Float,
        onStart: () -> Unit,
    ): Result<Unit> {
        val packId =
            cachedPackId
                ?: VoicePackCatalog.packs
                    .firstOrNull { !it.isBuiltIn && voicePackManager.isInstalled(it.id) }
                    ?.id
                ?: return Result.failure(IllegalStateException("No installed neural voice pack available"))
        val audioResult = synthesize(text = text, packId = packId, speakerIndex = 0, speed = speed)
        val audio = audioResult.getOrElse { return Result.failure(it) }
        return playPcm(audio = audio, onStart = onStart)
    }

    override fun pause() {
        pcmPlayer.pause()
    }

    override fun resume() {
        pcmPlayer.resume()
    }

    override fun stop() {
        pcmPlayer.stop()
    }

    override fun setVolume(gain: Float) {
        pcmPlayer.setVolume(gain)
    }

    override fun shutdown() {
        isShutdown = true
        pcmPlayer.stop()
        val sessionToRelease = cachedSession
        cachedSession = null
        cachedPackId = null
        runCatching { sessionToRelease?.release() }
    }

    private suspend fun getOrCreateSession(packId: String): SherpaOnnxSession =
        sessionMutex.withLock {
            if (isShutdown) {
                throw IllegalStateException("Neural TTS engine has been shut down")
            }
            if (cachedPackId == packId && cachedSession != null) {
                return@withLock cachedSession!!
            }

            val modelFiles =
                voicePackManager.resolveModelFiles(packId)
                    ?: throw IllegalStateException("Installed voice pack '$packId' is missing required model files")

            cachedSession?.let { old ->
                runCatching { old.release() }
            }
            cachedSession = null
            cachedPackId = null

            val created =
                runtimeAdapter.createSession(
                    modelFiles = modelFiles,
                    numThreads = numThreads,
                    provider = provider,
                )
            cachedPackId = packId
            cachedSession = created
            created
        }

    companion object {
        private const val TAG = "SherpaOnnxTtsEngine"
        private const val DEFAULT_SAMPLE_RATE = 24_000
    }
}
