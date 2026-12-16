package com.nexo.presentation.screen.settings

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.nexo.ui.theme.NexoTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AboutVersionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aboutShowsTheProvidedAppVersion() {
        compose.setContent {
            NexoTheme(darkTheme = false) {
                AboutScreen(appVersion = "9.8.7", gitSha = "abc123def456", onBack = {})
            }
        }
        compose.onNodeWithText("Version 9.8.7", substring = true).assertExists()
    }
}
