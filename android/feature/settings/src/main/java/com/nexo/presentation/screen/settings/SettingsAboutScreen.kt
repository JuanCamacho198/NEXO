package com.nexo.presentation.screen.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nexo.ui.theme.NexoTheme

@Composable
fun SettingsAboutScreen(
    appVersion: String,
    gitSha: String,
    onBack: () -> Unit,
) {
    AboutScreen(appVersion = appVersion, gitSha = gitSha, onBack = onBack)
}

// ─── Previews ─────────────────────────────────────────────────────────

@Preview(showBackground = true)
@Composable
private fun SettingsAboutScreenDarkPreview() {
    NexoTheme(darkTheme = true) {
        SettingsAboutScreen(appVersion = "1.2.3", gitSha = "abc123def456", onBack = {})
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsAboutScreenLightPreview() {
    NexoTheme(darkTheme = false) {
        SettingsAboutScreen(appVersion = "1.2.3", gitSha = "abc123def456", onBack = {})
    }
}
