package com.nexo.presentation.navigation

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.R
import com.nexo.ui.components.atoms.NexoDialog
import com.nexo.ui.components.atoms.NexoDialogVariant

@Composable
private fun collectionConfirmBody(state: CollectionInstallUiState.Confirming): String {
    val addons =
        state.entries
            .map { entry ->
                stringResource(
                    if (entry.requestsStream) R.string.addon_collection_entry_stream else R.string.addon_collection_entry,
                    entry.manifest.name,
                    entry.manifest.version,
                )
            }.joinToString("\n")
    val skipped =
        if (state.skipped > 0) {
            "\n" + pluralStringResource(R.plurals.addon_collection_skipped_note, state.skipped, state.skipped)
        } else {
            ""
        }
    val streamNote =
        if (state.entries.any { it.requestsStream }) {
            "\n" + stringResource(R.string.addon_collection_stream_note)
        } else {
            ""
        }
    return "$addons$skipped$streamNote"
}

/**
 * Confirmation dialog for `nexo://collection` deep links, hosted at the
 * NexoNavHost root next to [AddonInstallDialogHost]. Renders
 * [CollectionInstallUiState]: Confirming → the whole set, each addon named and
 * the ones requesting `stream` marked; Installing → busy dialog; Error → error
 * dialog. Cancel and outside-tap dismiss abort with nothing installed.
 */
@Composable
fun AddonCollectionInstallDialogHost(controller: CollectionInstallController) {
    val state by controller.state.collectAsStateWithLifecycle()
    when (val current = state) {
        CollectionInstallUiState.Idle -> Unit
        CollectionInstallUiState.Fetching,
        CollectionInstallUiState.Installing,
        -> {
            AlertDialog(
                onDismissRequest = {},
                title = { Text(stringResource(R.string.addon_collection_installing_title)) },
                text = { CircularProgressIndicator() },
                confirmButton = {},
                dismissButton = {},
            )
        }
        is CollectionInstallUiState.Confirming ->
            NexoDialog(
                title = stringResource(R.string.addon_collection_install_title),
                body = collectionConfirmBody(current),
                confirmText = stringResource(R.string.addon_collection_install_action),
                dismissText = stringResource(R.string.action_cancel),
                onConfirm = controller::confirm,
                onDismiss = controller::cancel,
                variant = NexoDialogVariant.INFO,
            )
        is CollectionInstallUiState.Error ->
            NexoDialog(
                title = stringResource(R.string.addon_collection_error_title),
                body = addonInstallErrorMessage(current.code),
                confirmText = stringResource(R.string.action_ok),
                dismissText = stringResource(R.string.action_cancel),
                onConfirm = controller::dismissError,
                onDismiss = controller::dismissError,
                variant = NexoDialogVariant.DESTRUCTIVE,
            )
    }
}
