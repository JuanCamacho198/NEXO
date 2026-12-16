package com.nexo.presentation.screen.readium

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.nexo.domain.model.ReaderSettings
import com.nexo.feature.reader.R
import org.readium.r2.navigator.epub.EpubNavigatorFragment

/** How long after a touch or key a page change still counts as the reader's own turn. */
private const val TURN_INPUT_WINDOW_MS = 1_500L

private const val SOUND_VOLUME = 0.6f

private val PAGE_FLIP_SOUNDS = listOf(R.raw.page_flip_1, R.raw.page_flip_2, R.raw.page_flip_3)

/**
 * Whether a page turn makes a sound: only with the option on, in paginated mode,
 * and never while the phone is on silent or vibrate.
 */
internal fun shouldPlayPageTurnSound(
    enabled: Boolean,
    paginated: Boolean,
    ringerMode: Int,
): Boolean = enabled && paginated && ringerMode == AudioManager.RINGER_MODE_NORMAL

/** A page as the navigator reports it: the chapter and the position inside it. */
internal data class PageKey(
    val href: String,
    val progression: Double?,
)

/**
 * Tells real page turns apart from every other locator change.
 *
 * Opening a book, restoring the saved position and following a link all move
 * the locator without the reader touching the page; a turn is a page change
 * that follows a touch or key on the reading view, counted once per input.
 */
internal class PageTurnDetector(
    private val inputWindowMs: Long = TURN_INPUT_WINDOW_MS,
) {
    private var lastPage: PageKey? = null
    private var consumedInputAt = Long.MIN_VALUE

    fun onPage(
        page: PageKey,
        lastInputAt: Long,
        now: Long,
    ): Boolean {
        val previous = lastPage
        lastPage = page
        val isTurn =
            previous != null &&
                previous != page &&
                lastInputAt > consumedInputAt &&
                now - lastInputAt in 0..inputWindowMs
        if (isTurn) consumedInputAt = lastInputAt
        return isTurn
    }
}

/** Short paper sounds on the media stream; one at a time, a random variant each turn. */
internal class PageTurnSoundPlayer(
    context: Context,
) {
    private val pool =
        SoundPool
            .Builder()
            .setMaxStreams(1)
            .setAudioAttributes(
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            ).build()
    private val ready = mutableSetOf<Int>()

    init {
        pool.setOnLoadCompleteListener { _, sampleId, status -> if (status == 0) ready += sampleId }
        PAGE_FLIP_SOUNDS.forEach { pool.load(context, it, 1) }
    }

    fun play() {
        val sample = ready.randomOrNull() ?: return
        pool.play(sample, SOUND_VOLUME, SOUND_VOLUME, 1, 0, 1f)
    }

    fun release() = pool.release()
}

/**
 * Plays the page-turn sound on every real turn while [ReaderSettings.pageTurnSound]
 * is on. The sounds load only while the option is on.
 *
 * @param lastInputAt uptime of the reader's last touch or key on the reading view
 */
@Composable
fun rememberPageTurnSound(
    navigatorFragment: EpubNavigatorFragment?,
    settings: ReaderSettings,
    lastInputAt: () -> Long,
) {
    val context = LocalContext.current
    val enabled = settings.pageTurnSound
    val paginated by rememberUpdatedState(settings.isPaginated)
    val currentLastInputAt by rememberUpdatedState(lastInputAt)
    var player by remember { mutableStateOf<PageTurnSoundPlayer?>(null) }

    DisposableEffect(enabled) {
        val created = if (enabled) PageTurnSoundPlayer(context.applicationContext) else null
        player = created
        onDispose {
            created?.release()
            player = null
        }
    }

    LaunchedEffect(navigatorFragment) {
        val frag = navigatorFragment ?: return@LaunchedEffect
        val audioManager = context.getSystemService(AudioManager::class.java)
        val detector = PageTurnDetector()
        frag.currentLocator.collect { locator ->
            val page = PageKey(locator.href.toString(), locator.locations.progression)
            val turned = detector.onPage(page, currentLastInputAt(), SystemClock.uptimeMillis())
            val sound = player
            if (turned && shouldPlayPageTurnSound(sound != null, paginated, audioManager.ringerMode)) {
                sound?.play()
            }
        }
    }
}
