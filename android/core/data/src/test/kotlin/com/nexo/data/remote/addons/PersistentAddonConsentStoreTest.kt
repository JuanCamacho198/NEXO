package com.nexo.data.remote.addons

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * `library_meta` is its own scope: per addon, default off, stored beside the
 * disclosure consent and never implied by it.
 */
@RunWith(RobolectricTestRunner::class)
class PersistentAddonConsentStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun libraryMetaConsent_defaultsOff() {
        val store = PersistentAddonConsentStore(context)

        assertFalse(store.hasLibraryMetaConsent("addon-default-off"))
    }

    @Test
    fun libraryMetaConsent_isNeverImpliedByStreamConsent() {
        val store = PersistentAddonConsentStore(context)

        store.recordConsent("addon-stream-only")

        assertTrue(store.hasConsent("addon-stream-only"))
        assertFalse(store.hasLibraryMetaConsent("addon-stream-only"))
    }

    @Test
    fun libraryMetaConsent_survivesRestart() {
        PersistentAddonConsentStore(context).setLibraryMetaConsent("addon-durable", true)

        assertTrue(PersistentAddonConsentStore(context).hasLibraryMetaConsent("addon-durable"))
    }

    @Test
    fun libraryMetaConsent_isRevocable() {
        val store = PersistentAddonConsentStore(context)
        store.setLibraryMetaConsent("addon-revoked", true)

        store.setLibraryMetaConsent("addon-revoked", false)

        assertFalse(store.hasLibraryMetaConsent("addon-revoked"))
    }

    @Test
    fun consentMutations_stampUpdatedAt_andClearRemovesBothScopes() {
        var clock = 1_000L
        val store = PersistentAddonConsentStore(context, now = { clock })
        store.recordConsent("addon-stamp")
        assertEquals(1_000L, store.consentUpdatedAt("addon-stamp"))
        clock = 2_000L
        store.setLibraryMetaConsent("addon-stamp", true)
        assertEquals(2_000L, store.consentUpdatedAt("addon-stamp"))

        store.setConsentSnapshot("addon-snap", streamConsent = true, libraryMetaConsent = false, updatedAtMillis = 5_000L)
        assertTrue(store.hasConsent("addon-snap"))
        assertFalse(store.hasLibraryMetaConsent("addon-snap"))
        assertEquals(5_000L, store.consentUpdatedAt("addon-snap"))

        store.clearConsent("addon-stamp")
        assertFalse(store.hasConsent("addon-stamp"))
        assertFalse(store.hasLibraryMetaConsent("addon-stamp"))
        assertEquals(0L, store.consentUpdatedAt("addon-stamp"))
    }
}
