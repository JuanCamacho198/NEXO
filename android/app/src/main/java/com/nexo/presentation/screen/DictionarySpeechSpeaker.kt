package com.nexo.presentation.screen

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

/**
 * Lightweight Compose-friendly wrapper over Android's native [TextToSpeech] engine.
 *
 * Gracefully degrades to a silent no-op when TTS is unavailable or fails to initialize,
 * and cleans up resources via [shutdown] on dispose.
 */
class DictionarySpeechSpeaker(
    context: Context,
) {
    @Volatile
    private var isReady: Boolean = false

    private var tts: TextToSpeech? = null

    init {
        tts =
            runCatching {
                TextToSpeech(context.applicationContext) { status ->
                    isReady = status == TextToSpeech.SUCCESS
                }
            }.getOrNull()
    }

    fun speak(
        text: String,
        languageCode: String? = null,
    ) {
        val trimmed = text.trim()
        val engine = tts ?: return
        if (!isReady || trimmed.isEmpty()) return
        runCatching {
            val targetLocale = resolveLocale(languageCode)
            val availability = engine.isLanguageAvailable(targetLocale)
            if (availability >= TextToSpeech.LANG_AVAILABLE) {
                engine.language = targetLocale
            } else {
                engine.language = Locale.getDefault()
            }
            engine.speak(trimmed, TextToSpeech.QUEUE_FLUSH, null, "nexo-dict-${System.nanoTime()}")
        }
    }

    fun stop() {
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        isReady = false
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }

    private fun resolveLocale(languageCode: String?): Locale {
        val normalized = languageCode?.trim().orEmpty()
        return if (normalized.isNotEmpty()) {
            Locale.forLanguageTag(normalized)
        } else {
            Locale.getDefault()
        }
    }
}

@Composable
fun rememberDictionarySpeechSpeaker(): DictionarySpeechSpeaker {
    val context = LocalContext.current.applicationContext
    val speaker = remember(context) { DictionarySpeechSpeaker(context) }
    DisposableEffect(speaker) {
        onDispose {
            speaker.shutdown()
        }
    }
    return speaker
}
