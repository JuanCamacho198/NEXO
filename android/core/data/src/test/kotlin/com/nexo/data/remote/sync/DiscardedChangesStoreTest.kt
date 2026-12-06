package com.nexo.data.remote.sync

import com.nexo.testutil.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class DiscardedChangesStoreTest {
    @Test
    fun countSurvivesANewStoreOverTheSamePreferences_andIsPerUser() {
        val prefs = FakeSharedPreferences()
        val first = SharedPreferencesDiscardedChangesStore(prefs)
        first.increment("user-a")
        first.increment("user-a")
        first.increment("user-b")

        val reopened = SharedPreferencesDiscardedChangesStore(prefs)

        assertEquals(2, reopened.get("user-a"))
        assertEquals(1, reopened.get("user-b"))
        assertEquals(0, reopened.get("user-c"))
    }
}
