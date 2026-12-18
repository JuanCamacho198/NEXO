package com.nexo.presentation.feature.discover

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.nexo.data.remote.addons.protocol.MagnetUriBuilder
import com.nexo.data.session.TorrentConsentPrefs
import com.nexo.feature.discover.R
import com.nexo.ui.components.atoms.NexoDialog
import com.nexo.ui.components.atoms.NexoDialogVariant
import com.nexo.ui.icons.NexoIcons
import kotlinx.coroutines.launch

/** Pending magnet action held while the one-time legal consent dialog is shown. */
internal sealed interface PendingTorrentAction {
    val magnetUri: String

    data class Open(
        override val magnetUri: String,
    ) : PendingTorrentAction

    data class Copy(
        override val magnetUri: String,
    ) : PendingTorrentAction
}

/**
 * Controller for torrent magnet actions (open in external torrent app or copy
 * magnet link), gated behind a durable one-time legal consent confirmation.
 */
internal class TorrentActionController(
    val onOpenMagnet: (String) -> Unit,
    val onCopyMagnet: (String) -> Unit,
)

/**
 * Safely launches an external torrent handler for [magnetUri].
 *
 * Returns `false` if [magnetUri] fails validation or no app on the device can
 * handle `magnet:` URIs ([ActivityNotFoundException]).
 */
internal fun launchMagnetIntent(
    context: Context,
    magnetUri: String,
): Boolean {
    if (!MagnetUriBuilder.isValidMagnetUri(magnetUri)) return false
    val intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(magnetUri)).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

/**
 * Copies a validated [magnetUri] to the system clipboard.
 *
 * Returns `false` if [magnetUri] fails validation or the clipboard service is
 * unavailable.
 */
internal fun copyMagnetToClipboard(
    context: Context,
    magnetUri: String,
    label: String,
): Boolean {
    if (!MagnetUriBuilder.isValidMagnetUri(magnetUri)) return false
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
    clipboard.setPrimaryClip(ClipData.newPlainText(label, magnetUri))
    return true
}

/**
 * Remembers a [TorrentActionController] bound to [snackbarHostState] and
 * composes the one-time [NexoDialog] legal consent gate when needed.
 */
@Composable
internal fun rememberTorrentActionController(snackbarHostState: SnackbarHostState): TorrentActionController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { TorrentConsentPrefs(context) }
    var pendingAction by remember { mutableStateOf<PendingTorrentAction?>(null) }

    val clipboardLabel = stringResource(R.string.addon_torrent_clipboard_label)
    val copiedMessage = stringResource(R.string.addon_torrent_magnet_copied)
    val noAppMessage = stringResource(R.string.addon_torrent_no_app)
    val copyActionLabel = stringResource(R.string.addon_torrent_copy_magnet)

    fun performCopy(magnetUri: String) {
        if (copyMagnetToClipboard(context, magnetUri, clipboardLabel)) {
            scope.launch {
                snackbarHostState.showSnackbar(
                    message = copiedMessage,
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }

    fun performOpen(magnetUri: String) {
        val launched = launchMagnetIntent(context, magnetUri)
        if (!launched) {
            scope.launch {
                val result =
                    snackbarHostState.showSnackbar(
                        message = noAppMessage,
                        actionLabel = copyActionLabel,
                        duration = SnackbarDuration.Long,
                    )
                if (result == SnackbarResult.ActionPerformed) {
                    performCopy(magnetUri)
                }
            }
        }
    }

    fun executeAction(action: PendingTorrentAction) {
        when (action) {
            is PendingTorrentAction.Open -> performOpen(action.magnetUri)
            is PendingTorrentAction.Copy -> performCopy(action.magnetUri)
        }
    }

    fun gateAction(action: PendingTorrentAction) {
        if (prefs.hasAccepted()) {
            executeAction(action)
        } else {
            pendingAction = action
        }
    }

    pendingAction?.let { action ->
        NexoDialog(
            title = stringResource(R.string.addon_torrent_consent_title),
            body = stringResource(R.string.addon_torrent_consent_body),
            confirmText = stringResource(R.string.addon_torrent_consent_accept),
            dismissText = stringResource(R.string.addon_torrent_consent_cancel),
            onConfirm = {
                prefs.accept()
                pendingAction = null
                executeAction(action)
            },
            onDismiss = {
                pendingAction = null
            },
            icon = NexoIcons.Info,
            variant = NexoDialogVariant.INFO,
        )
    }

    return remember(context, snackbarHostState, clipboardLabel, copiedMessage, noAppMessage, copyActionLabel) {
        TorrentActionController(
            onOpenMagnet = { uri -> gateAction(PendingTorrentAction.Open(uri)) },
            onCopyMagnet = { uri -> gateAction(PendingTorrentAction.Copy(uri)) },
        )
    }
}
