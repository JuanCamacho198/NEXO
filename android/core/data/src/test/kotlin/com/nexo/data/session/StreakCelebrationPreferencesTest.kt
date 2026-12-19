package com.nexo.data.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreakCelebrationPreferencesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        context
            .getSharedPreferences("nexo_streak_celebration", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun `account that never celebrated has no day`() {
        assertNull(StreakCelebrationPreferences(context).lastCelebratedDay("user-a"))
    }

    @Test
    fun `marked day is read back`() {
        val prefs = StreakCelebrationPreferences(context)
        prefs.markCelebrated("user-a", "2026-12-19")
        assertEquals("2026-12-19", prefs.lastCelebratedDay("user-a"))
    }

    @Test
    fun `celebration day is kept per account`() {
        val prefs = StreakCelebrationPreferences(context)
        prefs.markCelebrated("user-a", "2026-12-19")
        assertNull(prefs.lastCelebratedDay("user-b"))
    }
}
