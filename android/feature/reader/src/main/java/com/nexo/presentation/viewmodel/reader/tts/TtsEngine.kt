package com.nexo.presentation.viewmodel.reader.tts

/**
 * Synthesis backend abstraction decoupled from reader UI & playback orchestration
 * (`docs/READ-ALOUD-CONTRACT.md` §4.2).
 */
interface TtsEngine {
    val id: String

    fun isAvailable(): Boolean

    /**
     * Speaks [text] at [speed] (1.0f = normal) using a voice matching [languageTag]
     * if available. Suspends until utterance playback finishes, fails, or is cancelled.
     */
    suspend fun speak(
        text: String,
        languageTag: String?,
        speed: Float,
        onStart: () -> Unit = {},
    ): Result<Unit>

    fun stop()

    fun shutdown()
}
