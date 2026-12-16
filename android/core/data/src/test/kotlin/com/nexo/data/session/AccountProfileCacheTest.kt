package com.nexo.data.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nexo.domain.model.AuthSession
import com.nexo.testutil.OTHER_USER_ID
import com.nexo.testutil.TEST_USER_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountProfileCacheTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = AccountProfilePreferences(context)

    private val onlineSession =
        AuthSession(
            userId = TEST_USER_ID,
            email = "reader@nextpage.app",
            displayName = "Juan Reader",
            photoUrl = "https://example.com/me.png",
        )

    private val offlineSession = AuthSession(userId = TEST_USER_ID, email = null)

    @Test
    fun `offline session shows the profile cached while online`() {
        store.save(TEST_USER_ID, onlineSession.toCachedProfile()!!)

        val shown = offlineSession.withCachedProfile(store.load(TEST_USER_ID))

        assertEquals("Juan Reader", shown.displayName)
        assertEquals("reader@nextpage.app", shown.email)
        assertEquals("https://example.com/me.png", shown.photoUrl)
    }

    @Test
    fun `without a cache the offline session keeps its empty fields for the placeholder`() {
        val shown = offlineSession.withCachedProfile(store.load(OTHER_USER_ID))

        assertNull(shown.displayName)
        assertNull(shown.email)
        assertNull(shown.photoUrl)
    }

    @Test
    fun `fields the session carries win over the cache`() {
        store.save(TEST_USER_ID, onlineSession.toCachedProfile()!!)

        val shown = onlineSession.copy(displayName = "New Name").withCachedProfile(store.load(TEST_USER_ID))

        assertEquals("New Name", shown.displayName)
    }

    @Test
    fun `sign-out clears the cached profile`() {
        store.save(TEST_USER_ID, onlineSession.toCachedProfile()!!)

        store.clear(TEST_USER_ID)

        assertNull(store.load(TEST_USER_ID))
    }

    @Test
    fun `a session without any profile field caches nothing`() {
        assertNull(offlineSession.toCachedProfile())
    }

    @Test
    fun `local and anonymous sessions persist nothing`() {
        store.save("local-123", onlineSession.toCachedProfile()!!)

        assertNull(store.load("local-123"))
        assertNull(store.load(null))
    }
}
