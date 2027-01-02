package com.nexo.presentation.feature.discover

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.data.audiobook.AudiobookDownloadState
import com.nexo.data.remote.catalog.BUILTIN_GUTENDEX
import com.nexo.data.remote.catalog.BUILTIN_OPENLIBRARY
import com.nexo.data.remote.catalog.CatalogSources
import com.nexo.domain.access.resolveAccess
import com.nexo.domain.discover.DiscoverDetailStatus
import com.nexo.domain.model.Book
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogDownloadOption
import com.nexo.domain.model.CatalogMediaType
import com.nexo.domain.model.estimatedDownloadBytes
import com.nexo.domain.usecase.DownloadImportState
import com.nexo.feature.discover.R
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.BookSynopsis
import com.nexo.ui.components.atoms.NexoBookCover
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.atoms.NexoDivider
import com.nexo.ui.components.atoms.NexoProgressBar
import com.nexo.ui.components.atoms.NexoSkeletonBox
import com.nexo.ui.theme.nexoColors

/**
 * A derivable off-app link for a catalog book, with the label that names the
 * actual destination (the CTA must not claim Open Library when it points at
 * Project Gutenberg).
 */
internal data class DiscoverExternalLink(
    val url: String,
    @param:StringRes val labelRes: Int,
)

/**
 * Detail bottom sheet (base, existing fields only).
 *
 * Deliberately NOT [com.nexo.ui.components.atoms.NexoBottomSheet]: that
 * atom forces a centered `titleLarge` header plus uniform 24dp padding, which
 * fights the designed head-row layout. Uses M3 [ModalBottomSheet] directly with
 * `skipPartiallyExpanded = true` and composes its own content from the shared
 * atoms ([NexoBookCover], [NexoDivider], [NexoButton],
 * [DiscoverChipRow]).
 *
 * Every optional element is hidden when its field is absent — no placeholder
 * text, no empty chips row, no empty label. The download CTA is state-driven:
 * it downloads and imports in-app (progress, cancel, retry) and falls back to
 * opening `downloadUrl` externally only when no handler is supplied.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun DiscoverDetailSheet(
    detail: CatalogBook?,
    detailStatus: DiscoverDetailStatus,
    download: DownloadImportState = DownloadImportState.Idle,
    onDownload: ((CatalogDownloadOption?) -> Unit)? = null,
    onCancelDownload: () -> Unit = {},
    onDismiss: () -> Unit,
    /**
     * U5 access state for the "Dónde leerlo" section. Null (the "Ver todo"
     * section screen, whose ViewModel owns no access state) derives the
     * generic U3 links locally — zero I/O, no consent needed.
     */
    accessState: AccessResolverState? = null,
    /** U5 addon items sheet state ([AddonReadState.Hidden] hides it). */
    addonRead: AddonReadState = AddonReadState.Hidden,
    /** Display name of the addon owning [addonRead]. */
    addonReadName: String = "",
    /** Display name of the addon that sourced [detail], if any. */
    addonName: String? = null,
    onOpenAddonRead: (addonId: String) -> Unit = {},
    onAllowAccessConsent: () -> Unit = {},
    onDenyAccessConsent: () -> Unit = {},
    onAllowAddonConsent: () -> Unit = {},
    onDenyAddonConsent: () -> Unit = {},
    onDismissAddonRead: () -> Unit = {},
    onRetryAddonRead: () -> Unit = {},
    onDownloadAddonStream: (String) -> Unit = {},
    onRetryAccess: () -> Unit = {},
    /**
     * Human-readable byte count for the download progress line. The feature owns
     * no byte formatter :app can share, so the host passes the already-resolved
     * text instead of the feature importing an `:app`-only helper.
     */
    formatBytes: (Long) -> String = { "$it B" },
    audiobookDownload: AudiobookDownloadState = AudiobookDownloadState.Idle,
    ownedAudiobook: Book? = null,
    onStartAudiobookDownload: (() -> Unit)? = null,
    onCancelAudiobookDownload: () -> Unit = {},
    onOpenAudiobook: (String) -> Unit = {},
    onListenAudiobookNow: (() -> Unit)? = null,
    onGoToLibrary: (() -> Unit)? = null,
) {
    val colors = nexoColors
    if (detailStatus == DiscoverDetailStatus.CLOSED) return
    val uiSoundPlayer = LocalUiSoundPlayer.current
    LaunchedEffect(Unit) {
        uiSoundPlayer.play(UiSound.SHEET)
    }
    var previousDownload by remember { mutableStateOf(download) }
    LaunchedEffect(download) {
        val wasInFlight =
            previousDownload is DownloadImportState.Downloading ||
                previousDownload is DownloadImportState.Importing
        if (wasInFlight && download is DownloadImportState.Success) {
            uiSoundPlayer.play(UiSound.MILESTONE)
        }
        previousDownload = download
    }
    var previousAudiobookDownload by remember { mutableStateOf(audiobookDownload) }
    LaunchedEffect(audiobookDownload) {
        if (previousAudiobookDownload is AudiobookDownloadState.Downloading &&
            audiobookDownload is AudiobookDownloadState.Success
        ) {
            uiSoundPlayer.play(UiSound.MILESTONE)
        }
        previousAudiobookDownload = audiobookDownload
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showReadAccess by remember(detailStatus) { mutableStateOf(false) }
    var selectedOptionIndex by remember(detail?.id, detail?.downloadOptions) { mutableIntStateOf(0) }
    val selectedOption = detail?.downloadOptions?.getOrNull(selectedOptionIndex) ?: detail?.downloadOptions?.firstOrNull()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        scrimColor = Color(0x66000000),
        containerColor = colors.surface,
    ) {
        when {
            detailStatus == DiscoverDetailStatus.LOADING ->
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
            detailStatus == DiscoverDetailStatus.NOT_FOUND || detail == null ->
                Text(
                    text =
                        stringResource(
                            if (detailStatus == DiscoverDetailStatus.NOT_FOUND) {
                                R.string.discover_detail_not_found
                            } else {
                                R.string.discover_error_upstream
                            },
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(24.dp),
                )
            else ->
                DiscoverDetailContent(
                    detail = detail,
                    download = download,
                    selectedOptionIndex = selectedOptionIndex,
                    onSelectOption = { index -> selectedOptionIndex = index },
                    onDownload = onDownload,
                    onCancelDownload = onCancelDownload,
                    accessState = accessState,
                    addonName = addonName,
                    onOpenReadAccess = { showReadAccess = true },
                    onOpenAddonRead = onOpenAddonRead,
                    onAllowAccessConsent = onAllowAccessConsent,
                    onDenyAccessConsent = onDenyAccessConsent,
                    onRetryAccess = onRetryAccess,
                    formatBytes = formatBytes,
                    audiobookDownload = audiobookDownload,
                    ownedAudiobook = ownedAudiobook,
                    onStartAudiobookDownload = onStartAudiobookDownload,
                    onCancelAudiobookDownload = onCancelAudiobookDownload,
                    onOpenAudiobook = onOpenAudiobook,
                    onListenAudiobookNow = onListenAudiobookNow,
                    onGoToLibrary =
                        onGoToLibrary?.let { goToLibrary ->
                            {
                                onDismiss()
                                goToLibrary()
                            }
                        },
                )
        }
    }

    if (showReadAccess &&
        detail != null &&
        detailStatus != DiscoverDetailStatus.LOADING &&
        detailStatus != DiscoverDetailStatus.NOT_FOUND
    ) {
        ReadAccessSheet(
            state = accessState ?: remember(detail) { derivedAccess(detail) },
            download = download,
            onDownloadInApp = { onDownload?.invoke(selectedOption) },
            onCancelDownload = onCancelDownload,
            onRetry = onRetryAccess,
            onAllowConsent = onAllowAccessConsent,
            onDenyConsent = onDenyAccessConsent,
            onDismiss = { showReadAccess = false },
            onGoToLibrary =
                onGoToLibrary?.let { goToLibrary ->
                    {
                        showReadAccess = false
                        onDismiss()
                        goToLibrary()
                    }
                },
        )
    }

    if (addonRead != AddonReadState.Hidden) {
        AddonReadSheet(
            addonName = addonReadName,
            state = addonRead,
            onAllowConsent = onAllowAddonConsent,
            onDenyConsent = onDenyAddonConsent,
            onDownloadOption = onDownloadAddonStream,
            onRetry = onRetryAddonRead,
            onDismiss = onDismissAddonRead,
        )
    }
}

/**
 * Locally derived access for hosts without an access state (the "Ver todo"
 * section screen): generic U3 links, zero I/O, no consent involved.
 */
private fun derivedAccess(detail: CatalogBook): AccessResolverState =
    mapAccessState(
        isOnline = true,
        consentRequiredAddonId = null,
        hasConsent = true,
        access = resolveAccess(detail),
        failed = false,
    )

@Composable
private fun DiscoverDetailContent(
    detail: CatalogBook,
    download: DownloadImportState,
    selectedOptionIndex: Int,
    onSelectOption: (Int) -> Unit,
    onDownload: ((CatalogDownloadOption?) -> Unit)?,
    onCancelDownload: () -> Unit,
    accessState: AccessResolverState?,
    addonName: String?,
    onOpenReadAccess: () -> Unit,
    onOpenAddonRead: (addonId: String) -> Unit,
    onAllowAccessConsent: () -> Unit,
    onDenyAccessConsent: () -> Unit,
    onRetryAccess: () -> Unit,
    formatBytes: (Long) -> String,
    audiobookDownload: AudiobookDownloadState,
    ownedAudiobook: Book?,
    onStartAudiobookDownload: (() -> Unit)?,
    onCancelAudiobookDownload: () -> Unit,
    onOpenAudiobook: (String) -> Unit,
    onListenAudiobookNow: (() -> Unit)? = null,
    onGoToLibrary: (() -> Unit)? = null,
) {
    val colors = nexoColors
    val uriHandler = LocalUriHandler.current
    val externalLink = discoverExternalLink(detail)
    val effectiveAccess = accessState ?: remember(detail) { derivedAccess(detail) }
    val showsInteractiveFormatSelector =
        effectiveAccess is AccessResolverState.Loaded &&
            effectiveAccess.access.canDownloadInApp &&
            detail.downloadOptions.isNotEmpty()
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        DiscoverDetailHead(detail = detail)

        if (detail.subjects.isNotEmpty()) {
            DiscoverDetailSubjectSection(subjects = detail.subjects)
        }

        BookSynopsis(text = detail.description, fadeColor = colors.surface)

        if (detail.mediaType == CatalogMediaType.AUDIOBOOK) {
            DiscoverAudiobookSection(
                detail = detail,
                audiobookDownload = audiobookDownload,
                ownedAudiobook = ownedAudiobook,
                onStartDownload = onStartAudiobookDownload,
                onCancelDownload = onCancelAudiobookDownload,
                onOpenAudiobook = onOpenAudiobook,
                onListenNow = onListenAudiobookNow,
                formatBytes = formatBytes,
            )
        }

        if (!showsInteractiveFormatSelector) {
            val formatLabels = discoverFormatLabels(detail.formats)
            if (formatLabels.isNotEmpty()) {
                DiscoverDetailChipRow(labels = formatLabels.map { stringResource(it) })
            }
        }

        if (detail.mediaType != CatalogMediaType.AUDIOBOOK) {
            NexoDivider()

            DiscoverAccessSection(
                detail = detail,
                download = download,
                selectedOptionIndex = selectedOptionIndex,
                onSelectOption = onSelectOption,
                onDownload = onDownload,
                onCancelDownload = onCancelDownload,
                accessState = effectiveAccess,
                addonName = addonName,
                onOpenReadAccess = onOpenReadAccess,
                onOpenAddonRead = onOpenAddonRead,
                onAllowAccessConsent = onAllowAccessConsent,
                onDenyAccessConsent = onDenyAccessConsent,
                onRetryAccess = onRetryAccess,
                formatBytes = formatBytes,
                onGoToLibrary = onGoToLibrary,
            )
        }

        externalLink?.let { link ->
            NexoButton(
                onClick = { uriHandler.openUri(link.url) },
                variant = NexoButtonVariant.OUTLINED,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(link.labelRes),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/**
 * U5 access section ("Dónde leerlo / disponible en otro lado"): replaces
 * the old single download CTA.
 *
 * The in-app download CTA renders only when the resolved access gates it
 * (`isPublicDomain == true` + `https` download URL) — the existing PD flow
 * is unchanged; every other book offers the grouped web options through
 * the full access sheet. Addon-sourced books additionally offer their
 * provider's resolved items entry.
 */
@Composable
private fun DiscoverAccessSection(
    detail: CatalogBook,
    download: DownloadImportState,
    selectedOptionIndex: Int,
    onSelectOption: (Int) -> Unit,
    onDownload: ((CatalogDownloadOption?) -> Unit)?,
    onCancelDownload: () -> Unit,
    accessState: AccessResolverState,
    addonName: String?,
    onOpenReadAccess: () -> Unit,
    onOpenAddonRead: (addonId: String) -> Unit,
    onAllowAccessConsent: () -> Unit,
    onDenyAccessConsent: () -> Unit,
    onRetryAccess: () -> Unit,
    formatBytes: (Long) -> String,
    onGoToLibrary: (() -> Unit)? = null,
) {
    val colors = nexoColors
    val addonId = remember(detail) { CatalogSources.addonIdOf(detail.provider) }
    val selectedOption = detail.downloadOptions.getOrNull(selectedOptionIndex) ?: detail.downloadOptions.firstOrNull()
    val canSelectFormat =
        detail.downloadOptions.isNotEmpty() &&
            download !is DownloadImportState.Success &&
            download !is DownloadImportState.Duplicate
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.read_access_title),
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
        Text(
            text = stringResource(R.string.read_access_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
        )
        when (accessState) {
            AccessResolverState.Loading -> {
                NexoSkeletonBox(modifier = Modifier.fillMaxWidth())
                NexoSkeletonBox(modifier = Modifier.fillMaxWidth())
            }
            is AccessResolverState.Loaded -> {
                if (accessState.access.canDownloadInApp) {
                    if (canSelectFormat) {
                        DiscoverFormatSelector(
                            options = detail.downloadOptions,
                            selectedIndex = selectedOptionIndex,
                            enabled = download !is DownloadImportState.Downloading && download !is DownloadImportState.Importing,
                            onSelect = onSelectOption,
                        )
                    }
                    if (onDownload != null) {
                        DiscoverDownloadCta(
                            download = download,
                            selectedOption = selectedOption,
                            onDownload = { onDownload(selectedOption) },
                            onCancelDownload = onCancelDownload,
                            formatBytes = formatBytes,
                            onGoToLibrary = onGoToLibrary,
                        )
                    } else {
                        // Host without the download bridge (the "Ver todo"
                        // section screen): preserve the external-open CTA for
                        // the gated PD download rather than a dead one.
                        val gatedUrl = selectedOption?.url ?: accessState.access.downloadUrl
                        if (gatedUrl != null) {
                            val uriHandler = LocalUriHandler.current
                            NexoButton(
                                onClick = { uriHandler.openUri(gatedUrl) },
                                variant = NexoButtonVariant.FILLED,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = downloadCtaLabel(selectedOption),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
                if (addonId != null) {
                    NexoButton(
                        onClick = { onOpenAddonRead(addonId) },
                        variant = NexoButtonVariant.OUTLINED,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    R.string.discover_rail_from,
                                    addonName ?: addonId,
                                ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                NexoButton(
                    onClick = onOpenReadAccess,
                    variant = NexoButtonVariant.OUTLINED,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.read_access_title),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            AccessResolverState.Empty ->
                Text(
                    text = stringResource(R.string.read_access_empty_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            AccessResolverState.Error -> {
                Text(
                    text = stringResource(R.string.discover_error_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
                NexoButton(
                    text = stringResource(R.string.discover_retry),
                    onClick = onRetryAccess,
                    variant = NexoButtonVariant.OUTLINED,
                )
            }
            AccessResolverState.Offline -> {
                Text(
                    text = stringResource(R.string.discover_offline_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
                NexoButton(
                    text = stringResource(R.string.discover_retry),
                    onClick = onRetryAccess,
                    variant = NexoButtonVariant.OUTLINED,
                )
            }
            is AccessResolverState.ConsentRequired -> {
                Text(
                    text =
                        stringResource(
                            R.string.addon_consent_body,
                            addonName ?: accessState.addonId,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
                NexoButton(
                    text = stringResource(R.string.addon_consent_allow),
                    onClick = onAllowAccessConsent,
                    modifier = Modifier.fillMaxWidth(),
                )
                NexoButton(
                    text = stringResource(R.string.addon_consent_deny),
                    onClick = onDenyAccessConsent,
                    variant = NexoButtonVariant.OUTLINED,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Selectable format pills shown when a catalog book exposes downloadable
 * formats (`EPUB · Recommended`, `PDF`, `HTML`, `TXT`, `MD`).
 */
@Composable
private fun DiscoverFormatSelector(
    options: List<CatalogDownloadOption>,
    selectedIndex: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    val chips =
        options.mapIndexed { index, option ->
            val baseLabel = formatOptionBaseLabel(option)
            val label =
                if (option.isRecommended) {
                    stringResource(R.string.discover_format_recommended, baseLabel)
                } else {
                    baseLabel
                }
            DiscoverChip(label = label, selected = index == selectedIndex)
        }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DiscoverDetailLabel(text = stringResource(R.string.discover_format_selector_label))
        DiscoverChipRow(
            chips = chips,
            onChipClick = { index -> if (enabled) onSelect(index) },
        )
    }
}

@Composable
private fun formatOptionBaseLabel(option: CatalogDownloadOption): String =
    when (option.format.lowercase()) {
        "epub" -> stringResource(R.string.discover_format_epub)
        "pdf" -> stringResource(R.string.discover_format_pdf)
        "html" -> stringResource(R.string.discover_format_html)
        "txt" -> stringResource(R.string.discover_format_txt)
        "md" -> stringResource(R.string.discover_format_md)
        else -> option.label
    }

@Composable
private fun downloadCtaLabel(selectedOption: CatalogDownloadOption?): String =
    if (selectedOption != null) {
        stringResource(R.string.discover_download_format, formatOptionBaseLabel(selectedOption))
    } else {
        stringResource(R.string.discover_download)
    }

/**
 * State-driven download CTA: `Idle` enables the download, in-flight states show
 * progress plus an explicit cancel, `Success` is a disabled confirmation,
 * `Duplicate` is a neutral message and `Failure` is an inline error with retry.
 */
@Composable
private fun DiscoverDownloadCta(
    download: DownloadImportState,
    selectedOption: CatalogDownloadOption?,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    formatBytes: (Long) -> String,
    onGoToLibrary: (() -> Unit)? = null,
) {
    val colors = nexoColors
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (download) {
            is DownloadImportState.Idle -> {
                NexoButton(
                    onClick = onDownload,
                    variant = NexoButtonVariant.FILLED,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = downloadCtaLabel(selectedOption),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            is DownloadImportState.Downloading -> {
                val total = download.totalBytes
                if (total != null && total > 0L) {
                    NexoProgressBar(
                        progress = download.bytesSoFar.toFloat() / total.toFloat(),
                        showPercentage = true,
                    )
                    Text(
                        text = "${formatBytes(download.bytesSoFar)} / ${formatBytes(total)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                    )
                } else {
                    NexoProgressBar(
                        modifier = Modifier.fillMaxWidth(),
                        indicatorColor = colors.accentOrange,
                    )
                    Text(
                        text = formatBytes(download.bytesSoFar),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                    )
                }
                NexoButton(
                    onClick = onCancelDownload,
                    variant = NexoButtonVariant.OUTLINED,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.discover_download_cancel),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            is DownloadImportState.Importing -> {
                NexoProgressBar(
                    modifier = Modifier.fillMaxWidth(),
                    indicatorColor = colors.accentOrange,
                )
                NexoButton(
                    onClick = onCancelDownload,
                    variant = NexoButtonVariant.OUTLINED,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.discover_download_cancel),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            is DownloadImportState.Success -> {
                NexoButton(
                    onClick = { onGoToLibrary?.invoke() },
                    enabled = onGoToLibrary != null,
                    variant = NexoButtonVariant.FILLED,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (onGoToLibrary != null) {
                                    R.string.discover_go_to_shelf
                                } else {
                                    R.string.discover_imported
                                },
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            is DownloadImportState.Duplicate -> {
                Text(
                    text = stringResource(R.string.discover_duplicate),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                )
            }
            is DownloadImportState.Failure -> {
                Text(
                    text = stringResource(downloadFailureCopy(download)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.errorSoft,
                )
                NexoButton(
                    onClick = onDownload,
                    variant = NexoButtonVariant.OUTLINED,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.discover_retry),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

/** Audiobook metadata + offline download CTA inside the detail sheet. */
@Composable
private fun DiscoverAudiobookSection(
    detail: CatalogBook,
    audiobookDownload: AudiobookDownloadState,
    ownedAudiobook: Book?,
    onStartDownload: (() -> Unit)?,
    onCancelDownload: () -> Unit,
    onOpenAudiobook: (String) -> Unit,
    onListenNow: (() -> Unit)? = null,
    formatBytes: (Long) -> String,
) {
    val colors = nexoColors
    val estimatedBytes = detail.estimatedDownloadBytes()
    val ownedBookId =
        ownedAudiobook?.id
            ?: (audiobookDownload as? AudiobookDownloadState.Success)?.book?.id
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surface)
                .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Headphones,
                contentDescription = null,
                tint = colors.accentOrange,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.discover_media_audiobooks),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
        }
        AudiobookMetaLine(
            book = detail,
            showNarrators = true,
            color = colors.textSecondary,
        )
        if (estimatedBytes > 0L) {
            Text(
                text =
                    stringResource(
                        R.string.discover_audiobook_estimated_size,
                        formatBytes(estimatedBytes),
                    ),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )
        }
        when (audiobookDownload) {
            is AudiobookDownloadState.Downloading -> {
                val progress = audiobookDownload.progress
                NexoProgressBar(
                    progress = progress.fraction,
                    showPercentage = true,
                )
                Text(
                    text =
                        stringResource(
                            R.string.discover_audiobook_downloading,
                            progress.chaptersCompleted,
                            progress.totalChapters,
                        ),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
                Text(
                    text =
                        if (progress.totalBytes > 0L) {
                            "${formatBytes(progress.bytesDownloaded)} / ${formatBytes(progress.totalBytes)}"
                        } else {
                            formatBytes(progress.bytesDownloaded)
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
                NexoButton(
                    onClick = onCancelDownload,
                    variant = NexoButtonVariant.OUTLINED,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.discover_download_cancel),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            is AudiobookDownloadState.Failure -> {
                Text(
                    text = stringResource(R.string.discover_audiobook_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.errorSoft,
                )
                if (onStartDownload != null) {
                    NexoButton(
                        onClick = onStartDownload,
                        variant = NexoButtonVariant.OUTLINED,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.discover_retry),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            AudiobookDownloadState.Idle,
            is AudiobookDownloadState.Success,
            -> {
                val canStream = detail.tracks.isNotEmpty()
                if (onListenNow != null && canStream) {
                    NexoButton(
                        onClick = onListenNow,
                        variant = NexoButtonVariant.FILLED,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.discover_audiobook_listen_now),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                } else if (ownedBookId != null) {
                    NexoButton(
                        onClick = { onOpenAudiobook(ownedBookId) },
                        variant = NexoButtonVariant.FILLED,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.discover_audiobook_listen),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (onStartDownload != null && (canStream || onListenNow == null)) {
                    NexoButton(
                        onClick = onStartDownload,
                        variant = if (onListenNow != null && canStream) NexoButtonVariant.OUTLINED else NexoButtonVariant.FILLED,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.discover_audiobook_download_offline),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (ownedBookId != null) {
                    NexoButton(
                        onClick = { onOpenAudiobook(ownedBookId) },
                        variant = NexoButtonVariant.OUTLINED,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.discover_audiobook_open_library),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

/** Head row: 72x108 cover, title, author line and the language chips. */
@Composable
private fun DiscoverDetailHead(detail: CatalogBook) {
    val colors = nexoColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (detail.coverUrl.isNullOrBlank()) {
            Box(
                modifier =
                    Modifier
                        .size(width = 72.dp, height = 108.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surface),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = bookInitial(detail.title),
                    style = MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp),
                    fontWeight = FontWeight.Bold,
                    color = colors.accentOrange,
                )
            }
        } else {
            NexoBookCover(
                coverUrl = detail.coverUrl,
                title = detail.title,
                modifier = Modifier.size(width = 72.dp, height = 108.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = detail.title,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
            if (detail.authors.isNotEmpty()) {
                Text(
                    text =
                        stringResource(
                            R.string.discover_by_authors,
                            detail.authors.joinToString(", "),
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                )
            }
            if (detail.languages.isNotEmpty()) {
                Spacer(modifier = Modifier.size(2.dp))
                DiscoverDetailChipRow(
                    labels = detail.languages,
                    contentPadding = PaddingValues(horizontal = 0.dp),
                )
            }
        }
    }
}

/** "TEMAS" label over the subject chips, both on the `bg_card_hover` token. */
@Composable
private fun DiscoverDetailSubjectSection(subjects: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DiscoverDetailLabel(text = stringResource(R.string.discover_detail_subjects_label))
        DiscoverDetailChipRow(labels = subjects)
    }
}

/**
 * Labeled paragraph block. Hides entirely when [body] is null — the hiding rule
 * for a field the model cannot provide yet.
 */
@Composable
private fun DiscoverDetailLabel(text: String) {
    val colors = nexoColors
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
        color = colors.textSecondary,
    )
}

/** Non-interactive chip row rendered on `bg_card_hover`. */
@Composable
private fun DiscoverDetailChipRow(
    labels: List<String>,
    contentPadding: PaddingValues = PaddingValues(horizontal = 0.dp),
) {
    DiscoverChipRow(
        chips = labels.map { DiscoverChip(label = it) },
        onChipClick = { },
        contentPadding = contentPadding,
    )
}

/**
 * Off-app URL derivable from fields that already exist on the model. Returns null
 * for anything that is not a resolvable first-party id, which hides the CTA.
 */
internal fun discoverExternalLink(book: CatalogBook): DiscoverExternalLink? {
    if (book.provider == BUILTIN_GUTENDEX) {
        val numericId = book.id.removePrefix("gutendex:").toIntOrNull()
        if (numericId != null && numericId > 0) {
            return DiscoverExternalLink(
                url = "https://www.gutenberg.org/ebooks/$numericId",
                labelRes = R.string.discover_detail_external_gutenberg,
            )
        }
        return null
    }
    if (book.provider == BUILTIN_OPENLIBRARY) {
        val key = book.id.removePrefix("openlibrary:")
        if (key.startsWith("/")) {
            return DiscoverExternalLink(
                url = "https://openlibrary.org$key",
                labelRes = R.string.discover_detail_external_openlibrary,
            )
        }
        return null
    }
    return null
}

/**
 * Format labels derived from the real `formats` map keys, in a stable display
 * order. Unknown keys are skipped; an empty map yields an empty list so the
 * format row hides.
 */
internal fun discoverFormatLabels(formats: Map<String, String>): List<Int> {
    val byMime =
        listOf(
            "application/epub+zip" to R.string.discover_format_epub,
            "application/x-mobipocket-ebook" to R.string.discover_format_mobi,
            "text/plain; charset=utf-8" to R.string.discover_format_txt,
            "text/html" to R.string.discover_format_html,
        )
    return byMime.filter { formats.containsKey(it.first) }.map { it.second }
}
