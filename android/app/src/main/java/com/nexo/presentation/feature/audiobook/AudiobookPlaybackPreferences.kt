package com.nexo.presentation.feature.audiobook

import android.content.Context
import com.nexo.data.audiobook.TranscriptionModels

/** Volume boost levels mapped to LoudnessEnhancer target gain in millibels. */
enum class AudiobookVolumeBoost(
    val gainMillibels: Int,
) {
    OFF(0),
    MEDIUM(600),
    HIGH(1200),
    ;

    companion object {
        fun fromName(raw: String?): AudiobookVolumeBoost = entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: OFF
    }
}

data class AudiobookAudioSettings(
    val skipSilence: Boolean = false,
    val volumeBoost: AudiobookVolumeBoost = AudiobookVolumeBoost.OFF,
    val skipBackSeconds: Int = DEFAULT_SKIP_BACK_SECONDS,
    val skipForwardSeconds: Int = DEFAULT_SKIP_FORWARD_SECONDS,
)

interface AudiobookAudioSettingsStore {
    fun load(): AudiobookAudioSettings

    fun save(settings: AudiobookAudioSettings)
}

class SharedPreferencesAudiobookAudioSettingsStore(
    context: Context,
) : AudiobookAudioSettingsStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): AudiobookAudioSettings =
        AudiobookAudioSettings(
            skipSilence = prefs.getBoolean(KEY_SKIP_SILENCE, false),
            volumeBoost = AudiobookVolumeBoost.fromName(prefs.getString(KEY_VOLUME_BOOST, null)),
            skipBackSeconds =
                prefs
                    .getInt(KEY_SKIP_BACK_SECONDS, DEFAULT_SKIP_BACK_SECONDS)
                    .takeIf { it in AUDIOBOOK_SKIP_INTERVAL_SECONDS }
                    ?: DEFAULT_SKIP_BACK_SECONDS,
            skipForwardSeconds =
                prefs
                    .getInt(KEY_SKIP_FORWARD_SECONDS, DEFAULT_SKIP_FORWARD_SECONDS)
                    .takeIf { it in AUDIOBOOK_SKIP_INTERVAL_SECONDS }
                    ?: DEFAULT_SKIP_FORWARD_SECONDS,
        )

    override fun save(settings: AudiobookAudioSettings) {
        prefs
            .edit()
            .putBoolean(KEY_SKIP_SILENCE, settings.skipSilence)
            .putString(KEY_VOLUME_BOOST, settings.volumeBoost.name)
            .putInt(KEY_SKIP_BACK_SECONDS, settings.skipBackSeconds)
            .putInt(KEY_SKIP_FORWARD_SECONDS, settings.skipForwardSeconds)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "audiobook_audio_settings"
        const val KEY_SKIP_SILENCE = "skip_silence"
        const val KEY_VOLUME_BOOST = "volume_boost"
        const val KEY_SKIP_BACK_SECONDS = "skip_back_seconds"
        const val KEY_SKIP_FORWARD_SECONDS = "skip_forward_seconds"
    }
}

/** Per-book playback speed persistence; a missing entry falls back to the default speed. */
interface AudiobookPlaybackSpeedStore {
    fun loadSpeed(bookId: String): Float?

    fun saveSpeed(
        bookId: String,
        speed: Float,
    )
}

class SharedPreferencesAudiobookPlaybackSpeedStore(
    context: Context,
) : AudiobookPlaybackSpeedStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadSpeed(bookId: String): Float? {
        val key = keyFor(bookId)
        return if (prefs.contains(key)) prefs.getFloat(key, DEFAULT_SPEED) else null
    }

    override fun saveSpeed(
        bookId: String,
        speed: Float,
    ) {
        prefs.edit().putFloat(keyFor(bookId), speed).apply()
    }

    private fun keyFor(bookId: String): String = "$KEY_SPEED_PREFIX$bookId"

    private companion object {
        const val PREFS_NAME = "audiobook_playback_speeds"
        const val KEY_SPEED_PREFIX = "speed_"
        const val DEFAULT_SPEED = 1.0f
    }
}

/** Active on-device transcription model selection. */
class TranscriptionPreferences(
    context: Context,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun activeModelId(): String {
        val saved = prefs.getString(KEY_ACTIVE_MODEL, null)
        return TranscriptionModels.find(saved)?.id ?: TranscriptionModels.TINYASR_MODEL_ID
    }

    fun setActiveModelId(modelId: String) {
        if (TranscriptionModels.find(modelId) == null) return
        prefs.edit().putString(KEY_ACTIVE_MODEL, modelId).apply()
    }

    private companion object {
        const val PREFS_NAME = "transcription_settings"
        const val KEY_ACTIVE_MODEL = "active_model_id"
    }
}
