package com.nexo.presentation.feature.audiobook

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.audiofx.LoudnessEnhancer
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.nexo.MainActivity
import com.nexo.presentation.navigation.OpenAudiobookPlayerRequests
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Background playback host for offline and streamed audiobooks.
 *
 * The [MediaSession] lets Android render the notification, lockscreen,
 * Bluetooth and headphone controls without custom notification code.
 * Skip-silence is applied directly to the native [ExoPlayer], and volume boost
 * uses [LoudnessEnhancer] against the player audio session (guarded so devices
 * without audiofx never crash).
 */
@OptIn(UnstableApi::class)
class AudiobookPlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var voiceLevelProcessor: AudiobookVoiceLevelProcessor? = null

    private val playerListener =
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                applyVolumeBoost()
                if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                    voiceLevelProcessor?.resetLevels()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    applyVolumeBoost()
                } else {
                    voiceLevelProcessor?.resetLevels()
                }
            }
        }

    override fun onCreate() {
        super.onCreate()
        val audioAttributes =
            AudioAttributes
                .Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build()
        val audioSettings = SharedPreferencesAudiobookAudioSettingsStore(this).load()
        val processor =
            AudiobookVoiceLevelProcessor(
                onLevelsUpdated = { levels -> _voiceLevels.value = levels },
            )
        voiceLevelProcessor = processor
        val renderersFactory =
            object : DefaultRenderersFactory(this) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): AudioSink =
                    DefaultAudioSink
                        .Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(arrayOf(processor))
                        .build()
            }
        val player =
            ExoPlayer
                .Builder(this, renderersFactory)
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .setSeekBackIncrementMs(audioSettings.skipBackSeconds * MILLIS_PER_SECOND)
                .setSeekForwardIncrementMs(audioSettings.skipForwardSeconds * MILLIS_PER_SECOND)
                .build()
        player.addListener(playerListener)
        bindPlayer(player)
        mediaSession =
            MediaSession
                .Builder(this, player)
                .setBitmapLoader(CacheBitmapLoader(CoilMediaBitmapLoader(this)))
                .setSessionActivity(openPlayerPendingIntent(this))
                .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        val shouldStop =
            player == null ||
                !player.playWhenReady ||
                player.mediaItemCount == 0 ||
                player.playbackState == Player.STATE_ENDED
        if (shouldStop) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        voiceLevelProcessor?.resetLevels()
        voiceLevelProcessor = null
        mediaSession?.run {
            player.removeListener(playerListener)
            player.release()
            release()
        }
        mediaSession = null
        unbindPlayer()
        super.onDestroy()
    }

    companion object {
        private const val MILLIS_PER_SECOND = 1_000L
        private const val PLAYER_OPEN_REQUEST_CODE = 7412

        private val _voiceLevels =
            MutableStateFlow(FloatArray(AudiobookVoiceLevelProcessor.DEFAULT_BAR_COUNT))
        val voiceLevels: StateFlow<FloatArray> = _voiceLevels.asStateFlow()

        /**
         * Launch intent for the media notification card: single-top so an
         * existing MainActivity receives [onNewIntent] instead of a new task.
         */
        internal fun openPlayerIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(OpenAudiobookPlayerRequests.EXTRA_OPEN_AUDIOBOOK_PLAYER, true)
            }

        internal fun openPlayerPendingIntent(context: Context): PendingIntent =
            PendingIntent.getActivity(
                context.applicationContext,
                PLAYER_OPEN_REQUEST_CODE,
                openPlayerIntent(context.applicationContext),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        @Volatile
        private var activePlayer: ExoPlayer? = null

        @Volatile
        private var activeEnhancer: LoudnessEnhancer? = null

        @Volatile
        private var enhancerSessionId: Int = 0

        @Volatile
        var skipSilenceEnabled: Boolean = false
            private set

        @Volatile
        var volumeBoostMillibels: Int = 0
            private set

        fun setSkipSilenceEnabled(enabled: Boolean) {
            skipSilenceEnabled = enabled
            runCatching { activePlayer?.skipSilenceEnabled = enabled }
        }

        fun setVolumeBoostMillibels(gainMillibels: Int) {
            volumeBoostMillibels = gainMillibels.coerceAtLeast(0)
            applyVolumeBoost()
        }

        internal fun refreshVolumeBoost() {
            applyVolumeBoost()
        }

        private fun bindPlayer(player: ExoPlayer) {
            activePlayer = player
            runCatching { player.skipSilenceEnabled = skipSilenceEnabled }
            applyVolumeBoost()
        }

        private fun unbindPlayer() {
            releaseEnhancer()
            activePlayer = null
        }

        private fun applyVolumeBoost() {
            val player = activePlayer ?: return
            val gain = volumeBoostMillibels
            val sessionId = runCatching { player.audioSessionId }.getOrDefault(0)
            if (gain <= 0 || sessionId <= 0) {
                releaseEnhancer()
                return
            }
            try {
                val existing = activeEnhancer
                if (existing != null && enhancerSessionId == sessionId) {
                    existing.setTargetGain(gain)
                    existing.enabled = true
                    return
                }
                releaseEnhancer()
                val enhancer = LoudnessEnhancer(sessionId)
                enhancer.setTargetGain(gain)
                enhancer.enabled = true
                activeEnhancer = enhancer
                enhancerSessionId = sessionId
            } catch (_: Throwable) {
                releaseEnhancer()
            }
        }

        private fun releaseEnhancer() {
            runCatching {
                activeEnhancer?.enabled = false
                activeEnhancer?.release()
            }
            activeEnhancer = null
            enhancerSessionId = 0
        }
    }
}
