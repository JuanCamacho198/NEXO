package com.nexo.presentation.viewmodel.reader.tts

import android.content.Context
import android.content.SharedPreferences

/**
 * Per-device persistence for Read Aloud settings (speed, selected voice pack, speaker)
 * as specified in `docs/READ-ALOUD-CONTRACT.md` §4.3.
 */
interface ReadAloudPreferences {
    fun loadSpeed(): Float

    fun saveSpeed(speed: Float)

    fun loadSelectedPackId(): String

    fun saveSelectedPackId(packId: String)

    fun loadSelectedSpeakerId(): String?

    fun saveSelectedSpeakerId(speakerId: String?)
}

class SharedPrefsReadAloudPreferences(
    context: Context,
) : ReadAloudPreferences {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadSpeed(): Float = prefs.getFloat(KEY_SPEED, 1.0f).coerceIn(0.75f, 2.0f)

    override fun saveSpeed(speed: Float) {
        prefs.edit().putFloat(KEY_SPEED, speed).apply()
    }

    override fun loadSelectedPackId(): String = prefs.getString(KEY_PACK_ID, VoicePackCatalog.DEVICE_ID) ?: VoicePackCatalog.DEVICE_ID

    override fun saveSelectedPackId(packId: String) {
        prefs.edit().putString(KEY_PACK_ID, packId).apply()
    }

    override fun loadSelectedSpeakerId(): String? = prefs.getString(KEY_SPEAKER_ID, null)

    override fun saveSelectedSpeakerId(speakerId: String?) {
        prefs.edit().apply {
            if (speakerId == null) remove(KEY_SPEAKER_ID) else putString(KEY_SPEAKER_ID, speakerId)
            apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "nexo_read_aloud_prefs"
        private const val KEY_SPEED = "speed"
        private const val KEY_PACK_ID = "selected_pack_id"
        private const val KEY_SPEAKER_ID = "selected_speaker_id"
    }
}
