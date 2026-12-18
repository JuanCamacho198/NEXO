package com.nexo.data.session

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleAccountTest {
    private fun isGoogle(appMetadata: String) = SupabaseSessionManager.hasGoogleProvider(Json.parseToJsonElement(appMetadata).jsonObject)

    @Test
    fun readsTheProvidersTheServerRecords() {
        assertTrue(isGoogle("""{"provider":"google","providers":["google"]}"""))
        assertTrue(isGoogle("""{"provider":"email","providers":["email","google"]}"""))
        assertTrue(isGoogle("""{"provider":"google"}"""))
        assertFalse(isGoogle("""{"provider":"email","providers":["email"]}"""))
        assertFalse(isGoogle("{}"))
        assertFalse(SupabaseSessionManager.hasGoogleProvider(null))
    }
}
