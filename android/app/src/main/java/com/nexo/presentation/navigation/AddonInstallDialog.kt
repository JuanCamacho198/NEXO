package com.nexo.presentation.navigation

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.R
import com.nexo.data.remote.addons.AddonFetchErrorCode
import com.nexo.ui.components.atoms.NexoDialog

@Composable
internal fun addonInstallErrorMessage(code: AddonFetchErrorCode): String =
    stringResource(
        when (code) {
            AddonFetchErrorCode.HTTPS_REQUIRED -> R.string.addon_install_error_https_required
            AddonFetchErrorCode.NETWORK -> R.string.addon_install_error_network
            AddonFetchErrorCode.TOO_LARGE -> R.string.addon_install_error_too_large
            AddonFetchErrorCode.BAD_CONTENT_TYPE -> R.string.addon_install_error_bad_content_type
            AddonFetchErrorCode.INVALID_MANIFEST -> R.string.addon_install_error_invalid_manifest
            AddonFetchErrorCode.BLOCKED_ADDRESS -> R.string.addon_install_error_blocked_address
            AddonFetchErrorCode.UNSUPPORTED_TYPE -> R.string.addon_install_error_unsupported_type
            AddonFetchErrorCode.CONFIGURATION_REQUIRED -> R.string.addon_configure_required_body
        },
    )

/**
 * Confirmation dialog for `nextpage://install` deep links, hosted at the
 * NexoNavHost root (DrivePromptHost pattern). Renders [InstallUiState]:
 * Confirming → NexoDialog (name, version, catalog count, source URL);
 * Fetching (post-confirm) → busy dialog; Error → error dialog. Cancel and
 * outside-tap dismiss abort with nothing installed (no silent installs).
 */
@Composable
fun AddonInstallDialogHost(controller: InstallDeepLinkController) {
    val state by controller.state.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    when (val current = state) {
        InstallUiState.Idle -> Unit
        InstallUiState.Fetching -> {
            AlertDialog(
                onDismissRequest = {},
                title = { Text(stringResource(R.string.addon_installing_title)) },
                text = { CircularProgressIndicator() },
                confirmButton = {},
                dismissButton = {},
            )
        }
        is InstallUiState.Confirming ->
            NexoDialog(
                title = stringResource(R.string.addon_install_title),
                body =
                    stringResource(
                        R.string.addon_install_summary,
                        current.manifest.name,
                        current.manifest.version,
                        pluralStringResource(
                            R.plurals.addon_install_catalog_count,
                            current.manifest.catalogs.size,
                            current.manifest.catalogs.size,
                        ),
                    ) + "\n" + stringResource(R.string.addon_install_publisher, current.manifest.id) + "\n${current.url}",
                confirmText = stringResource(R.string.addon_install_action),
                dismissText = stringResource(R.string.action_cancel),
                onConfirm = controller::confirm,
                onDismiss = controller::cancel,
                variant = com.nexo.ui.components.atoms.NexoDialogVariant.INFO,
            )
        is InstallUiState.Error -> {
            val configurationRequired = current.code == AddonFetchErrorCode.CONFIGURATION_REQUIRED
            NexoDialog(
                title =
                    if (configurationRequired) {
                        stringResource(R.string.addon_configure_required_title)
                    } else {
                        stringResource(R.string.addon_install_error_title)
                    },
                body = addonInstallErrorMessage(current.code),
                confirmText =
                    if (configurationRequired) {
                        stringResource(R.string.addon_configure_action)
                    } else {
                        stringResource(R.string.action_ok)
                    },
                dismissText =
                    if (configurationRequired) {
                        stringResource(R.string.action_cancel)
                    } else {
                        stringResource(R.string.action_cancel)
                    },
                onConfirm = {
                    if (configurationRequired) {
                        current.configureUrl?.let { url -> runCatching { uriHandler.openUri(url) } }
                    }
                    controller.dismissError()
                },
                onDismiss = controller::dismissError,
                variant =
                    if (configurationRequired) {
                        com.nexo.ui.components.atoms.NexoDialogVariant.INFO
                    } else {
                        com.nexo.ui.components.atoms.NexoDialogVariant.DESTRUCTIVE
                    },
            )
        }
    }
}
