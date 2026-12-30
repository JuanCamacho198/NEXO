package com.nexo.ui.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.SystemClock
import androidx.annotation.RawRes
import androidx.compose.runtime.staticCompositionLocalOf
import com.nexo.ui.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Soft, warm sonification volume for synthesized micro-sounds (WAV peak ~0.4–0.9). */
private const val UI_SOUND_VOLUME = 0.16f
private const val SOUND_POOL_MAX_STREAMS = 4

/** Ascending pentatonic-like playback rate multipliers for 1..5 star ratings. */
internal val STAR_PLAYBACK_RATES = floatArrayOf(1.0f, 1.12f, 1.26f, 1.50f, 1.68f)

/**
 * Tactile UI micro-sound events inspired by cuelume.dev.
 *
 * Each event declares its own anti-spam cooldown window in milliseconds,
 * matching Desktop's `UI_SOUND_COOLDOWN_MS`.
 */
enum class UiSound(
    val cooldownMs: Long,
    @param:RawRes internal val rawRes: Int,
) {
    TAP(cooldownMs = 60L, rawRes = R.raw.sfx_tap),
    TOGGLE_OFF(cooldownMs = 60L, rawRes = R.raw.sfx_toggle_off),
    FAVORITE(cooldownMs = 120L, rawRes = R.raw.sfx_favorite),
    BOOKMARK(cooldownMs = 120L, rawRes = R.raw.sfx_bookmark),
    PILL(cooldownMs = 50L, rawRes = R.raw.sfx_pill),
    PLAY(cooldownMs = 120L, rawRes = R.raw.sfx_play),
    PAUSE(cooldownMs = 120L, rawRes = R.raw.sfx_pause),
    SHEET(cooldownMs = 150L, rawRes = R.raw.sfx_sheet),
    MILESTONE(cooldownMs = 600L, rawRes = R.raw.sfx_milestone),
    STAR(cooldownMs = 50L, rawRes = R.raw.sfx_pill),
}

/** SharedPreferences persistence for the user-facing "Interface sounds" toggle. */
object UiSoundPrefs {
    private const val PREFS_NAME = "nexo_ui_sounds"
    const val KEY_ENABLED = "ui_sounds_enabled"

    fun isEnabled(context: Context): Boolean =
        context
            .applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        context
            .applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }
}

/**
 * Pure, JVM-testable decision gate for UI micro-sounds.
 *
 * Enforces all guardrails before a sound is allowed to trigger:
 * 1. User preference (`ui_sounds_enabled`) is on.
 * 2. Device ringer mode is [AudioManager.RINGER_MODE_NORMAL] (silent in Vibrate/Silent).
 * 3. No active media playback (audiobook or Read Aloud TTS).
 * 4. Per-sound anti-spam cooldown window has elapsed.
 */
class UiSoundGate(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lastPlayedAt = mutableMapOf<UiSound, Long>()

    @Synchronized
    fun shouldPlay(
        sound: UiSound,
        enabled: Boolean,
        ringerMode: Int,
        isMediaPlaying: Boolean,
    ): Boolean {
        if (!enabled) return false
        if (ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        if (isMediaPlaying) return false

        val now = clock()
        val previous = lastPlayedAt[sound]
        if (previous != null && now - previous < sound.cooldownMs) {
            return false
        }
        lastPlayedAt[sound] = now
        return true
    }

    @Synchronized
    fun reset() {
        lastPlayedAt.clear()
    }

    companion object {
        /** Maps a 1..5 star rating to a SoundPool playback rate multiplier. */
        fun starPlaybackRate(star: Int): Float {
            val index = (star - 1).coerceIn(0, STAR_PLAYBACK_RATES.lastIndex)
            return STAR_PLAYBACK_RATES[index]
        }
    }
}

/** Abstraction for playing UI micro-sounds from Compose UI without coupling to [SoundPool]. */
interface UiSoundPlayer {
    val enabled: StateFlow<Boolean>

    fun setEnabled(enabled: Boolean)

    fun play(sound: UiSound)

    fun playStar(star: Int)

    fun release()
}

/** No-op player used by Compose previews and unit tests without an Android audio stack. */
object NoOpUiSoundPlayer : UiSoundPlayer {
    private val _enabled = MutableStateFlow(true)
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    override fun setEnabled(enabled: Boolean) {
        _enabled.value = enabled
    }

    override fun play(sound: UiSound) = Unit

    override fun playStar(star: Int) = Unit

    override fun release() = Unit
}

/** Provides the active [UiSoundPlayer] throughout the Compose tree (defaults to [NoOpUiSoundPlayer]). */
val LocalUiSoundPlayer = staticCompositionLocalOf<UiSoundPlayer> { NoOpUiSoundPlayer }

/**
 * [SoundPool]-backed UI micro-sound player.
 *
 * Uses [AudioAttributes.USAGE_ASSISTANCE_SONIFICATION] +
 * [AudioAttributes.CONTENT_TYPE_SONIFICATION] and never requests AudioFocus,
 * so it never ducks or interrupts external music or podcasts.
 */
class AndroidUiSoundPlayer(
    context: Context,
    private val isMediaPlaying: () -> Boolean,
    scope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : UiSoundPlayer {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val gate = UiSoundGate(clock = SystemClock::uptimeMillis)

    private val _enabled = MutableStateFlow(UiSoundPrefs.isEnabled(appContext))
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val pool: SoundPool =
        SoundPool
            .Builder()
            .setMaxStreams(SOUND_POOL_MAX_STREAMS)
            .setAudioAttributes(
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            ).build()

    private val rawResToSampleId = ConcurrentHashMap<Int, Int>()
    private val loadedSamples = ConcurrentHashMap.newKeySet<Int>()

    @Volatile
    private var released = false

    init {
        pool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0 && !released) {
                loadedSamples.add(sampleId)
            }
        }
        val uniqueRawRes = UiSound.entries.map { it.rawRes }.distinct()
        scope.launch(ioDispatcher) {
            for (rawRes in uniqueRawRes) {
                if (released) break
                runCatching {
                    val sampleId = pool.load(appContext, rawRes, 1)
                    if (sampleId != 0) {
                        rawResToSampleId[rawRes] = sampleId
                    }
                }
            }
        }
    }

    override fun setEnabled(enabled: Boolean) {
        _enabled.value = enabled
        UiSoundPrefs.setEnabled(appContext, enabled)
    }

    override fun play(sound: UiSound) {
        playInternal(sound = sound, rate = 1.0f)
    }

    override fun playStar(star: Int) {
        playInternal(sound = UiSound.STAR, rate = UiSoundGate.starPlaybackRate(star))
    }

    private fun playInternal(
        sound: UiSound,
        rate: Float,
    ) {
        if (released) return
        val ringerMode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        val mediaPlaying = runCatching { isMediaPlaying() }.getOrDefault(false)
        if (!gate.shouldPlay(sound, _enabled.value, ringerMode, mediaPlaying)) return

        val sampleId = rawResToSampleId[sound.rawRes] ?: return
        if (!loadedSamples.contains(sampleId)) return
        runCatching {
            pool.play(sampleId, UI_SOUND_VOLUME, UI_SOUND_VOLUME, 1, 0, rate)
        }
    }

    override fun release() {
        if (released) return
        released = true
        loadedSamples.clear()
        rawResToSampleId.clear()
        runCatching { pool.release() }
    }
}
