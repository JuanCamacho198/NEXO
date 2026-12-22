package com.nexo.presentation.viewmodel.reader.tts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import com.nexo.feature.reader.R

/**
 * Snapshot of metadata and playback state rendered in the Read Aloud foreground
 * notification and lock-screen [MediaSessionCompat].
 */
data class ReadAloudNotificationState(
    val title: String,
    val subtitle: String,
    val isPlaying: Boolean,
    val isLoading: Boolean,
    val speed: Float,
    val currentSentenceIndex: Int,
    val totalSentences: Int,
)

/**
 * Foreground `mediaPlayback` service hosting [MediaSessionCompat] and the persistent
 * Read Aloud notification (`docs/READ-ALOUD-CONTRACT.md` §6 Phase 3).
 *
 * Provides lock-screen controls, notification shade buttons (Previous, Play/Pause,
 * Next, Stop), and Bluetooth/wired headset media button routing.
 */
class ReadAloudPlaybackService : Service() {
    /**
     * Callbacks implemented by the active reader session (`ReadAloudManager` / `ReaderViewModel`).
     */
    interface Controls {
        fun onPlay()

        fun onPause()

        fun onNext()

        fun onPrevious()

        fun onStop()
    }

    private lateinit var mediaSession: MediaSessionCompat
    private var currentState: ReadAloudNotificationState? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        mediaSession =
            MediaSessionCompat(this, SESSION_TAG).apply {
                setCallback(
                    object : MediaSessionCompat.Callback() {
                        override fun onPlay() {
                            activeControls?.onPlay()
                        }

                        override fun onPause() {
                            activeControls?.onPause()
                        }

                        override fun onSkipToNext() {
                            activeControls?.onNext()
                        }

                        override fun onSkipToPrevious() {
                            activeControls?.onPrevious()
                        }

                        override fun onStop() {
                            activeControls?.onStop()
                            stopPlaybackAndSelf()
                        }
                    },
                )
                isActive = true
            }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent == null) {
            stopPlaybackAndSelf()
            return START_NOT_STICKY
        }

        // Route hardware / Bluetooth headset media button events to MediaSessionCompat.
        if (Intent.ACTION_MEDIA_BUTTON == intent.action) {
            MediaButtonReceiver.handleIntent(mediaSession, intent)
            return START_NOT_STICKY
        }

        when (intent.action) {
            ACTION_UPDATE -> {
                val state =
                    ReadAloudNotificationState(
                        title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                        subtitle = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty(),
                        isPlaying = intent.getBooleanExtra(EXTRA_IS_PLAYING, false),
                        isLoading = intent.getBooleanExtra(EXTRA_IS_LOADING, false),
                        speed = intent.getFloatExtra(EXTRA_SPEED, 1.0f),
                        currentSentenceIndex = intent.getIntExtra(EXTRA_SENTENCE_INDEX, 0),
                        totalSentences = intent.getIntExtra(EXTRA_TOTAL_SENTENCES, 0),
                    )
                currentState = state
                updateMediaSession(state)
                val notification = buildNotification(state)
                startOrUpdateForeground(notification)
            }
            ACTION_PLAY_PAUSE -> {
                val playing = currentState?.isPlaying == true
                if (playing) {
                    activeControls?.onPause()
                } else {
                    activeControls?.onPlay()
                }
            }
            ACTION_PREVIOUS -> activeControls?.onPrevious()
            ACTION_NEXT -> activeControls?.onNext()
            ACTION_STOP -> {
                activeControls?.onStop()
                stopPlaybackAndSelf()
            }
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching {
            mediaSession.isActive = false
            mediaSession.release()
        }
        super.onDestroy()
    }

    private fun startOrUpdateForeground(notification: Notification) {
        val foregroundType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, foregroundType)
        }.onFailure { err ->
            Log.w(TAG, "Failed to start ReadAloudPlaybackService in foreground", err)
        }
    }

    private fun stopPlaybackAndSelf() {
        currentState = null
        runCatching {
            mediaSession.setPlaybackState(
                PlaybackStateCompat
                    .Builder()
                    .setState(PlaybackStateCompat.STATE_STOPPED, 0L, 0f)
                    .build(),
            )
            mediaSession.isActive = false
        }
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun updateMediaSession(state: ReadAloudNotificationState) {
        val playbackState =
            when {
                state.isLoading -> PlaybackStateCompat.STATE_BUFFERING
                state.isPlaying -> PlaybackStateCompat.STATE_PLAYING
                else -> PlaybackStateCompat.STATE_PAUSED
            }

        val actions =
            PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_STOP

        mediaSession.setPlaybackState(
            PlaybackStateCompat
                .Builder()
                .setActions(actions)
                .setState(
                    playbackState,
                    state.currentSentenceIndex.toLong(),
                    if (state.isPlaying) state.speed else 0f,
                ).build(),
        )

        val resolvedTitle = state.title.ifBlank { getString(R.string.read_aloud_title) }
        val resolvedSubtitle = state.subtitle.ifBlank { getString(R.string.read_aloud_title) }

        mediaSession.setMetadata(
            MediaMetadataCompat
                .Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, resolvedTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, resolvedSubtitle)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, resolvedTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, resolvedSubtitle)
                .build(),
        )
        mediaSession.isActive = true
    }

    private fun buildNotification(state: ReadAloudNotificationState): Notification {
        val title = state.title.ifBlank { getString(R.string.read_aloud_title) }
        val subtitle = state.subtitle

        val prevAction =
            NotificationCompat.Action(
                android.R.drawable.ic_media_previous,
                getString(R.string.read_aloud_prev_sentence),
                servicePendingIntent(ACTION_PREVIOUS, REQUEST_PREVIOUS),
            )

        val playPauseAction =
            if (state.isPlaying) {
                NotificationCompat.Action(
                    android.R.drawable.ic_media_pause,
                    getString(R.string.read_aloud_pause),
                    servicePendingIntent(ACTION_PLAY_PAUSE, REQUEST_PLAY_PAUSE),
                )
            } else {
                NotificationCompat.Action(
                    android.R.drawable.ic_media_play,
                    getString(R.string.read_aloud_play),
                    servicePendingIntent(ACTION_PLAY_PAUSE, REQUEST_PLAY_PAUSE),
                )
            }

        val nextAction =
            NotificationCompat.Action(
                android.R.drawable.ic_media_next,
                getString(R.string.read_aloud_next_sentence),
                servicePendingIntent(ACTION_NEXT, REQUEST_NEXT),
            )

        val stopAction =
            NotificationCompat.Action(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.read_aloud_notification_stop),
                servicePendingIntent(ACTION_STOP, REQUEST_STOP),
            )

        val launchIntent =
            packageManager
                .getLaunchIntentForPackage(packageName)
                ?.apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
        val contentIntent =
            launchIntent?.let {
                PendingIntent.getActivity(
                    this,
                    REQUEST_CONTENT,
                    it,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }

        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_read_aloud_notification)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(contentIntent)
            .setDeleteIntent(servicePendingIntent(ACTION_STOP, REQUEST_STOP))
            .setOngoing(state.isPlaying)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .addAction(stopAction)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            ).build()
    }

    private fun servicePendingIntent(
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(this, ReadAloudPlaybackService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.read_aloud_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.read_aloud_notification_channel_description)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "ReadAloudPlaybackSvc"
        private const val SESSION_TAG = "NexoReadAloudSession"

        const val CHANNEL_ID = "nexo_read_aloud"
        const val NOTIFICATION_ID = 4201

        private const val ACTION_UPDATE = "com.nexo.readaloud.ACTION_UPDATE"
        private const val ACTION_PLAY_PAUSE = "com.nexo.readaloud.ACTION_PLAY_PAUSE"
        private const val ACTION_PREVIOUS = "com.nexo.readaloud.ACTION_PREVIOUS"
        private const val ACTION_NEXT = "com.nexo.readaloud.ACTION_NEXT"
        private const val ACTION_STOP = "com.nexo.readaloud.ACTION_STOP"

        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_SUBTITLE = "extra_subtitle"
        private const val EXTRA_IS_PLAYING = "extra_is_playing"
        private const val EXTRA_IS_LOADING = "extra_is_loading"
        private const val EXTRA_SPEED = "extra_speed"
        private const val EXTRA_SENTENCE_INDEX = "extra_sentence_index"
        private const val EXTRA_TOTAL_SENTENCES = "extra_total_sentences"

        private const val REQUEST_CONTENT = 100
        private const val REQUEST_PREVIOUS = 101
        private const val REQUEST_PLAY_PAUSE = 102
        private const val REQUEST_NEXT = 103
        private const val REQUEST_STOP = 104

        @Volatile
        private var activeControls: Controls? = null

        @Volatile
        private var serviceStarted: Boolean = false

        fun bindControls(controls: Controls?) {
            activeControls = controls
        }

        fun startOrUpdate(
            context: Context,
            state: ReadAloudNotificationState,
        ) {
            val appContext = context.applicationContext
            val intent =
                Intent(appContext, ReadAloudPlaybackService::class.java).apply {
                    action = ACTION_UPDATE
                    putExtra(EXTRA_TITLE, state.title)
                    putExtra(EXTRA_SUBTITLE, state.subtitle)
                    putExtra(EXTRA_IS_PLAYING, state.isPlaying)
                    putExtra(EXTRA_IS_LOADING, state.isLoading)
                    putExtra(EXTRA_SPEED, state.speed)
                    putExtra(EXTRA_SENTENCE_INDEX, state.currentSentenceIndex)
                    putExtra(EXTRA_TOTAL_SENTENCES, state.totalSentences)
                }
            runCatching {
                ContextCompat.startForegroundService(appContext, intent)
                serviceStarted = true
            }.onFailure { err ->
                runCatching { Log.w(TAG, "Unable to start/update ReadAloudPlaybackService", err) }
            }
        }

        fun stop(context: Context) {
            if (!serviceStarted) return
            serviceStarted = false
            val appContext = context.applicationContext
            runCatching {
                appContext.stopService(Intent(appContext, ReadAloudPlaybackService::class.java))
            }.onFailure { err ->
                runCatching { Log.w(TAG, "Unable to stop ReadAloudPlaybackService", err) }
            }
        }
    }
}
