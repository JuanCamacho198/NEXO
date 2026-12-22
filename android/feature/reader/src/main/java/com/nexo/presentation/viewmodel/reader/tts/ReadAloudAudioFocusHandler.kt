package com.nexo.presentation.viewmodel.reader.tts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Manages Android [AudioManager] focus (`USAGE_MEDIA`, `CONTENT_TYPE_SPEECH`)
 * and `ACTION_AUDIO_BECOMING_NOISY` (Bluetooth / wired headphone disconnect)
 * for Read Aloud (`docs/READ-ALOUD-CONTRACT.md` §6 Phase 3).
 *
 * - `AUDIOFOCUS_LOSS`: permanent loss (e.g. user started music) -> pauses and does NOT auto-resume.
 * - `AUDIOFOCUS_LOSS_TRANSIENT`: temporary interruption (e.g. incoming phone call) -> pauses and
 *   automatically resumes when `AUDIOFOCUS_GAIN` arrives.
 * - `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`: lowers volume via [onDuckStateChanged] and restores on gain.
 * - `ACTION_AUDIO_BECOMING_NOISY`: pauses immediately so audio never blares out of the speaker.
 */
class ReadAloudAudioFocusHandler(
    context: Context,
    private val onPauseForFocusLoss: (transient: Boolean) -> Unit,
    private val onResumeFromFocusGain: () -> Unit,
    private val onDuckStateChanged: (ducked: Boolean) -> Unit = {},
    private val onBecomingNoisy: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val audioManager: AudioManager? =
        runCatching { appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()

    private val audioAttributes: AudioAttributes by lazy {
        AudioAttributes
            .Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    private val focusChangeListener =
        AudioManager.OnAudioFocusChangeListener { focusChange ->
            handleAudioFocusChange(focusChange)
        }

    private val focusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest
            .Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
    }

    private val becomingNoisyReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    runCatching { Log.i(TAG, "Audio becoming noisy (headphones disconnected); pausing") }
                    resumeOnFocusGain = false
                    onBecomingNoisy()
                }
            }
        }

    @Volatile
    private var hasAudioFocus: Boolean = false

    @Volatile
    private var resumeOnFocusGain: Boolean = false

    @Volatile
    private var isDucked: Boolean = false

    @Volatile
    private var noisyReceiverRegistered: Boolean = false

    /**
     * Requests audio focus and registers the becoming-noisy receiver.
     * Returns `true` if focus was granted (or if [AudioManager] is unavailable in unit tests).
     */
    fun requestFocus(): Boolean {
        val manager = audioManager ?: return true
        val result =
            runCatching { manager.requestAudioFocus(focusRequest) }
                .onFailure { err -> runCatching { Log.w(TAG, "requestAudioFocus failed", err) } }
                .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        hasAudioFocus = granted
        if (granted) {
            resumeOnFocusGain = false
            if (isDucked) {
                isDucked = false
                onDuckStateChanged(false)
            }
            registerBecomingNoisyReceiver()
        }
        return granted
    }

    /**
     * Abandons audio focus and unregisters the becoming-noisy receiver.
     */
    fun abandonFocus() {
        unregisterBecomingNoisyReceiver()
        resumeOnFocusGain = false
        if (isDucked) {
            isDucked = false
            onDuckStateChanged(false)
        }
        if (hasAudioFocus) {
            hasAudioFocus = false
            runCatching { audioManager?.abandonAudioFocusRequest(focusRequest) }
        }
    }

    /**
     * Releases all resources when the reader closes.
     */
    fun release() {
        abandonFocus()
    }

    internal fun handleAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                resumeOnFocusGain = false
                if (isDucked) {
                    isDucked = false
                    onDuckStateChanged(false)
                }
                unregisterBecomingNoisyReceiver()
                onPauseForFocusLoss(false)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeOnFocusGain = true
                onPauseForFocusLoss(true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                isDucked = true
                onDuckStateChanged(true)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                if (isDucked) {
                    isDucked = false
                    onDuckStateChanged(false)
                }
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    onResumeFromFocusGain()
                }
            }
        }
    }

    private fun registerBecomingNoisyReceiver() {
        if (noisyReceiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                becomingNoisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiverRegistered = true
        }.onFailure { err ->
            runCatching { Log.w(TAG, "Failed to register becoming-noisy receiver", err) }
        }
    }

    private fun unregisterBecomingNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        noisyReceiverRegistered = false
        runCatching { appContext.unregisterReceiver(becomingNoisyReceiver) }
    }

    companion object {
        private const val TAG = "ReadAloudAudioFocus"
    }
}
