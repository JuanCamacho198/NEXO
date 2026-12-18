package com.nexo.presentation.feature.discover

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.domain.access.LegalAccess
import com.nexo.domain.usecase.DownloadImportState
import com.nexo.feature.discover.R
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.atoms.NexoDivider
import com.nexo.ui.components.atoms.NexoSkeletonBox
import com.nexo.ui.theme.nexoColors

/**
 * Resolve states for one addon's "where to read" items (U5).
 *
 * [Resolving] covers the `resolveUrl` fetch; [Downloading] the gated
 * in-app download of a free addon item; [ConsentRequired] the pre-resolve
 * disclosure gate (zero I/O ran). UI-only states — the resolve itself
 * stays in [AddonCatalogProvider].
 */
sealed interface AddonReadState {
    /** Sheet hidden — the default; nothing is composed. */
    data object Hidden : AddonReadState

    data object Resolving : AddonReadState

    data object Downloading : AddonReadState

    /** Addon-resolved legal options for the open book. */
    data class Loaded(
        val access: LegalAccess,
    ) : AddonReadState

    data object Empty : AddonReadState

    data object Error : AddonReadState

    /** The chosen file was reached but did not become a book. */
    data class DownloadFailed(
        val failure: DownloadImportState.Failure,
    ) : AddonReadState

    data object ConsentRequired : AddonReadState
}

/**
 * Addon items bottom sheet for the resolved book (U5): the addon's
 * resolved options (each with its own title) plus the legal notice, with
 * loading / empty / downloading / error states.
 *
 * Consent gating is explicit: [AddonReadState.ConsentRequired] renders the
 * disclosure copy with allow/deny actions ([onAllowConsent] records the
 * U4 consent durably through the persistent store); every other state
 * renders only after consent exists. External options open in the browser
 * ([onOpenExternal] only observes the open, e.g. analytics); direct
 * downloadable streams invoke [onDownloadOption] with their URL.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddonReadSheet(
    addonName: String,
    state: AddonReadState,
    onAllowConsent: () -> Unit,
    onDenyConsent: () -> Unit,
    onOpenExternal: (String) -> Unit = {},
    onDownloadOption: (String) -> Unit = {},
    onRetry: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val uriHandler = LocalUriHandler.current
    if (state == AddonReadState.Hidden) return
    val snackbarHostState = remember { SnackbarHostState() }
    val torrentActions = rememberTorrentActionController(snackbarHostState)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.discover_rail_from, addonName),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                NexoDivider()
                when (state) {
                    AddonReadState.Resolving -> {
                        repeat(ADDON_READ_SKELETON_ROWS) {
                            NexoSkeletonBox(modifier = Modifier.fillMaxWidth())
                        }
                        Text(
                            text = stringResource(R.string.addon_read_resolving),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )
                    }
                    AddonReadState.Downloading -> {
                        repeat(ADDON_READ_SKELETON_ROWS) {
                            NexoSkeletonBox(modifier = Modifier.fillMaxWidth())
                        }
                        Text(
                            text = stringResource(R.string.addon_read_downloading),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )
                    }
                    is AddonReadState.Loaded -> {
                        BookAccessList(
                            access = state.access,
                            onOpenExternal = { url ->
                                onOpenExternal(url)
                                uriHandler.openUri(url)
                            },
                            onDownloadOption = onDownloadOption,
                            onOpenMagnet = torrentActions.onOpenMagnet,
                            onCopyMagnet = torrentActions.onCopyMagnet,
                        )
                        AddonLegalNotice()
                    }
                    AddonReadState.Empty -> {
                        Text(
                            text = stringResource(R.string.addon_read_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = stringResource(R.string.addon_read_empty_body, addonName),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )
                        AddonLegalNotice()
                    }
                    AddonReadState.Error, is AddonReadState.DownloadFailed -> {
                        val failure = (state as? AddonReadState.DownloadFailed)?.failure
                        Text(
                            text = stringResource(if (failure == null) R.string.discover_error_title else R.string.addon_read_download_failed_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = stringResource(failure?.let(::downloadFailureCopy) ?: R.string.discover_error_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )
                        NexoButton(
                            text = stringResource(R.string.discover_retry),
                            onClick = onRetry,
                            variant = NexoButtonVariant.OUTLINED,
                        )
                    }
                    AddonReadState.Hidden -> Unit
                    AddonReadState.ConsentRequired -> {
                        Text(
                            text = stringResource(R.string.addon_consent_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = stringResource(R.string.addon_consent_body, addonName),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )
                        NexoButton(
                            text = stringResource(R.string.addon_consent_allow),
                            onClick = onAllowConsent,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        NexoButton(
                            text = stringResource(R.string.addon_consent_deny),
                            onClick = onDenyConsent,
                            variant = NexoButtonVariant.OUTLINED,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        AddonLegalNotice()
                    }
                }
            }
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/** Legal notice pinned under addon content: external source, user verifies rights. */
@Composable
private fun AddonLegalNotice(modifier: Modifier = Modifier) {
    val colors = nexoColors
    Column(modifier = modifier.fillMaxWidth()) {
        NexoDivider()
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.addon_read_legal_notice),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
        )
    }
}

/** Skeleton row count while resolving or downloading. */
private const val ADDON_READ_SKELETON_ROWS = 2
