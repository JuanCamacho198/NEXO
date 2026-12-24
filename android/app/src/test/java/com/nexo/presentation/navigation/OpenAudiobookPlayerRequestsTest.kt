package com.nexo.presentation.navigation

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.nexo.MainActivity
import com.nexo.presentation.feature.audiobook.AudiobookPlaybackService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenAudiobookPlayerRequestsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        OpenAudiobookPlayerRequests.consume()
    }

    @Test
    fun `isOpenPlayerIntent reads the notification extra strictly`() {
        val open = Intent().putExtra(OpenAudiobookPlayerRequests.EXTRA_OPEN_AUDIOBOOK_PLAYER, true)
        val closed = Intent().putExtra(OpenAudiobookPlayerRequests.EXTRA_OPEN_AUDIOBOOK_PLAYER, false)

        assertTrue(OpenAudiobookPlayerRequests.isOpenPlayerIntent(open))
        assertFalse(OpenAudiobookPlayerRequests.isOpenPlayerIntent(closed))
        assertFalse(OpenAudiobookPlayerRequests.isOpenPlayerIntent(Intent()))
        assertFalse(OpenAudiobookPlayerRequests.isOpenPlayerIntent(null))
    }

    @Test
    fun `session activity intent is single top and targets MainActivity`() {
        val intent = AudiobookPlaybackService.openPlayerIntent(context)

        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertTrue(OpenAudiobookPlayerRequests.isOpenPlayerIntent(intent))
    }

    @Test
    fun `session activity pending intent preserves the open-player extra`() {
        val pendingIntent = AudiobookPlaybackService.openPlayerPendingIntent(context)
        val savedIntent = shadowOf(pendingIntent).savedIntent

        assertNotNull(savedIntent)
        assertTrue(OpenAudiobookPlayerRequests.isOpenPlayerIntent(savedIntent))
    }

    @Test
    fun `request is consumed at most once`() {
        OpenAudiobookPlayerRequests.request()

        assertTrue(OpenAudiobookPlayerRequests.pending.value)
        assertTrue(OpenAudiobookPlayerRequests.consume())
        assertFalse(OpenAudiobookPlayerRequests.pending.value)
        assertFalse(OpenAudiobookPlayerRequests.consume())
    }

    @Test
    fun `request false does not enqueue a navigation`() {
        OpenAudiobookPlayerRequests.request(open = false)

        assertFalse(OpenAudiobookPlayerRequests.pending.value)
    }

    @Test
    fun `routeForActiveBook routes only a non-blank active book`() {
        assertEquals("audiobookPlayer/book-1", OpenAudiobookPlayerRequests.routeForActiveBook("book-1"))
        assertNull(OpenAudiobookPlayerRequests.routeForActiveBook(null))
        assertNull(OpenAudiobookPlayerRequests.routeForActiveBook("  "))
    }
}
