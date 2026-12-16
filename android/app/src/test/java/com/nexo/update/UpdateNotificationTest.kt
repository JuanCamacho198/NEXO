package com.nexo.update

import com.nexo.domain.notification.Category
import com.nexo.domain.notification.Interruption
import com.nexo.domain.notification.NotificationSource
import com.nexo.domain.update.UpdateCandidate
import com.nexo.presentation.notification.UPDATE_AVAILABLE_KEY
import com.nexo.presentation.notification.UpdatePromptRequests
import com.nexo.presentation.notification.updateAvailableDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateNotificationTest {
    private fun candidate(version: String) = UpdateCandidate(version = version, versionCode = 703, notes = "", assetUrl = "https://x/nexo.apk")

    @Test
    fun aNewVersion_isAnOsNotificationNamingIt() {
        val draft = updateAvailableDraft(candidate("0.7.3"))

        assertEquals(NotificationSource.UPDATE, draft.source)
        assertEquals(UPDATE_AVAILABLE_KEY, draft.i18nKey)
        assertEquals(mapOf("p1" to "0.7.3"), draft.i18nParams)
        assertEquals(Category.SYSTEM, draft.category)
        assertEquals(Interruption.SYSTEM, draft.interruption)
    }

    @Test
    fun eachVersionIsAnnouncedOnce_andANewerOneSpeaksAgain() {
        assertEquals(updateAvailableDraft(candidate("0.7.3")).dedupKey, updateAvailableDraft(candidate("0.7.3")).dedupKey)
        assertNotEquals(updateAvailableDraft(candidate("0.7.3")).dedupKey, updateAvailableDraft(candidate("0.7.4")).dedupKey)
    }

    @Test
    fun aTapIsHeldUntilTheUiConsumesIt() {
        UpdatePromptRequests.request()
        assertTrue(UpdatePromptRequests.pending.value)
        UpdatePromptRequests.consume()
        assertFalse(UpdatePromptRequests.pending.value)
    }
}
