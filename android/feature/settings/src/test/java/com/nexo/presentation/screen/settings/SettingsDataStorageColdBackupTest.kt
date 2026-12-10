package com.nexo.presentation.screen.settings

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.nexo.data.remote.drive.GoogleDriveAuthHelper
import com.nexo.data.remote.sync.DriveColdBackupService
import com.nexo.ui.theme.NexoTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsDataStorageColdBackupTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun setScreen(
        authorized: Boolean,
        service: DriveColdBackupService?,
        userId: String?,
    ) {
        val helper = mockk<GoogleDriveAuthHelper>(relaxed = true)
        every { helper.isAuthorized() } returns authorized
        every { helper.authResult } returns MutableStateFlow(null)
        composeRule.setContent {
            NexoTheme {
                SettingsDataStorageScreen(
                    driveAuthHelper = helper,
                    onNavigateToStatistics = {},
                    onBack = {},
                    driveColdBackupService = service,
                    userId = userId,
                )
            }
        }
    }

    @Test
    fun exportAndImportAreEnabledWithServiceUserAndDriveAuthorization() {
        setScreen(authorized = true, service = mockk(relaxed = true), userId = "user-1")

        composeRule.onNodeWithText("Export to Drive").assertIsEnabled()
        composeRule.onNodeWithText("Import from Drive").assertIsEnabled()
    }

    @Test
    fun buttonsAreDisabledWithAReasonWhenDriveIsNotAuthorized() {
        setScreen(authorized = false, service = mockk(relaxed = true), userId = "user-1")

        composeRule.onNodeWithText("Export to Drive").assertIsNotEnabled()
        composeRule.onNodeWithText("Import from Drive").assertIsNotEnabled()
        composeRule.onNodeWithText("Authorize Google Drive above to enable backups.").assertExists()
    }

    @Test
    fun buttonsAreDisabledWithoutAUserOrService() {
        setScreen(authorized = true, service = null, userId = null)

        composeRule.onNodeWithText("Export to Drive").assertIsNotEnabled()
        composeRule.onNodeWithText("Sign in to your account to use backups.").assertExists()
    }
}
