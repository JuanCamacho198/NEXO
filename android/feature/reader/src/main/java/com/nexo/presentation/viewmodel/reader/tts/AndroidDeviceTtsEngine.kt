package com.nexo.presentation.viewmodel.reader.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume

/**
 * Built-in Android [TextToSpeech] implementation (`Voz del dispositivo`).
 * Works on day one with 0 MB downloaded and surfaces initialization or
 * synthesis errors explicitly (never silent no-ops).
 */
class AndroidDeviceTtsEngine(
    context: Context,
) : TtsEngine {
    override val id: String = VoicePackEngine.DEVICE.wireId

    private val appContext = context.applicationContext
    private val initDeferred = CompletableDeferred<Boolean>()
    private val pendingContinuations = ConcurrentHashMap<String, UtteranceCallback>()

    @Volatile
    private var isShutdown: Boolean = false

    @Volatile
    private var isInitializedSuccess: Boolean = false

    private var tts: TextToSpeech? = null

    private data class UtteranceCallback(
        val onStart: () -> Unit,
        val continuation: Continuation<Result<Unit>>,
    )

    init {
        val instance =
            runCatching {
                TextToSpeech(appContext) { status ->
                    val ok = status == TextToSpeech.SUCCESS && !isShutdown
                    isInitializedSuccess = ok
                    if (ok) {
                        tts?.setOnUtteranceProgressListener(progressListener)
                    } else {
                        Log.w(TAG, "Android TextToSpeech init failed with status=$status")
                    }
                    initDeferred.complete(ok)
                }
            }.onFailure { err ->
                Log.e(TAG, "Failed to construct Android TextToSpeech", err)
                initDeferred.complete(false)
            }.getOrNull()
        tts = instance
    }

    private val progressListener =
        object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                val id = utteranceId ?: return
                pendingContinuations[id]?.onStart?.invoke()
            }

            override fun onDone(utteranceId: String?) {
                val id = utteranceId ?: return
                pendingContinuations.remove(id)?.continuation?.resume(Result.success(Unit))
            }

            @Deprecated("Deprecated in Android API")
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(utteranceId: String?) {
                val id = utteranceId ?: return
                pendingContinuations
                    .remove(id)
                    ?.continuation
                    ?.resume(Result.failure(IllegalStateException("Device TTS synthesis error")))
            }

            override fun onError(
                utteranceId: String?,
                errorCode: Int,
            ) {
                val id = utteranceId ?: return
                val message = "Device TTS synthesis error (code $errorCode)"
                Log.w(TAG, "$message for utterance=$id")
                pendingContinuations
                    .remove(id)
                    ?.continuation
                    ?.resume(Result.failure(IllegalStateException(message)))
            }

            override fun onStop(
                utteranceId: String?,
                interrupted: Boolean,
            ) {
                val id = utteranceId ?: return
                pendingContinuations.remove(id)?.continuation?.resume(Result.success(Unit))
            }
        }

    override fun isAvailable(): Boolean = !isShutdown && (isInitializedSuccess || !initDeferred.isCompleted)

    override suspend fun speak(
        text: String,
        languageTag: String?,
        speed: Float,
        onStart: () -> Unit,
    ): Result<Unit> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Result.success(Unit)
        if (isShutdown) return Result.failure(IllegalStateException("TTS engine has been shut down"))

        val ready = initDeferred.await()
        val engine = tts
        if (!ready || engine == null || isShutdown) {
            return Result.failure(IllegalStateException("Device TTS engine is not available on this device"))
        }

        val targetLocale = resolveLocale(languageTag)
        applyVoiceOrLocale(engine, targetLocale)
        engine.setSpeechRate(speed.coerceIn(0.5f, 2.5f))

        val utteranceId = "nexo-tts-${UUID.randomUUID()}"

        return suspendCancellableCoroutine { cont ->
            pendingContinuations[utteranceId] = UtteranceCallback(onStart = onStart, continuation = cont)

            cont.invokeOnCancellation {
                pendingContinuations.remove(utteranceId)
                runCatching { engine.stop() }
            }

            val resultCode =
                runCatching {
                    engine.speak(trimmed, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                }.getOrElse { err ->
                    pendingContinuations.remove(utteranceId)
                    cont.resume(Result.failure(err))
                    return@suspendCancellableCoroutine
                }

            if (resultCode != TextToSpeech.SUCCESS) {
                pendingContinuations.remove(utteranceId)
                cont.resume(
                    Result.failure(IllegalStateException("Device TTS failed to queue utterance (code $resultCode)")),
                )
            }
        }
    }

    override fun stop() {
        runCatching { tts?.stop() }
        val keys = pendingContinuations.keys.toList()
        for (key in keys) {
            pendingContinuations.remove(key)?.continuation?.resume(Result.success(Unit))
        }
    }

    override fun shutdown() {
        isShutdown = true
        isInitializedSuccess = false
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        if (!initDeferred.isCompleted) {
            initDeferred.complete(false)
        }
    }

    private fun resolveLocale(languageTag: String?): Locale {
        val clean = languageTag?.trim().orEmpty()
        return if (clean.isNotEmpty() && clean != "multi") {
            Locale.forLanguageTag(clean)
        } else {
            Locale.getDefault()
        }
    }

    private fun applyVoiceOrLocale(
        engine: TextToSpeech,
        targetLocale: Locale,
    ) {
        runCatching {
            val voices = engine.voices
            val exactVoice =
                voices
                    ?.filter { !it.isNetworkConnectionRequired }
                    ?.firstOrNull { voice ->
                        voice.locale.language.equals(targetLocale.language, ignoreCase = true) &&
                            (targetLocale.country.isEmpty() || voice.locale.country.equals(targetLocale.country, ignoreCase = true))
                    }
                    ?: voices
                        ?.filter { !it.isNetworkConnectionRequired }
                        ?.firstOrNull { it.locale.language.equals(targetLocale.language, ignoreCase = true) }

            if (exactVoice != null) {
                engine.voice = exactVoice
                return
            }

            val availability = engine.isLanguageAvailable(targetLocale)
            if (availability >= TextToSpeech.LANG_AVAILABLE) {
                engine.language = targetLocale
            } else {
                engine.language = Locale.getDefault()
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to apply locale $targetLocale on device TTS", err)
        }
    }

    companion object {
        private const val TAG = "AndroidDeviceTtsEngine"
    }
}
