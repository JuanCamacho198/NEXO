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

/**
 * Decoded mono 32-bit float PCM waveform produced by offline neural TTS engines.
 */
data class SynthesizedAudio(
    val samples: FloatArray,
    val sampleRate: Int,
) {
    val isEmpty: Boolean
        get() = samples.isEmpty() || sampleRate <= 0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SynthesizedAudio) return false
        return sampleRate == other.sampleRate && samples.contentEquals(other.samples)
    }

    override fun hashCode(): Int {
        var result = samples.contentHashCode()
        result = 31 * result + sampleRate
        return result
    }
}

/**
 * Extension of [TtsEngine] for PCM-producing offline neural engines (`sherpa-onnx`)
 * that support decoupled synthesis and playback so [ReadAloudManager] can run
 * 1-sentence lookahead prefetch while the current sentence plays (`§4.2–4.3`).
 */
interface PcmTtsEngine : TtsEngine {
    /**
     * Synthesizes [text] into PCM float audio for [packId] and [speakerIndex] at [speed].
     * Runs off the main thread and caches loaded model weights per [packId].
     */
    suspend fun synthesize(
        text: String,
        packId: String,
        speakerIndex: Int,
        speed: Float,
    ): Result<SynthesizedAudio>

    /**
     * Streams [audio] to the audio output device until completion, cancellation, or error.
     */
    suspend fun playPcm(
        audio: SynthesizedAudio,
        onStart: () -> Unit = {},
        onDone: () -> Unit = {},
        onError: (Throwable) -> Unit = {},
    ): Result<Unit>

    fun pause()

    fun resume()

    /**
     * Adjusts output gain in `[0f, 1f]` (used for `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`).
     */
    fun setVolume(gain: Float) = Unit
}
