package com.nexo.presentation.feature.discover

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.data.remote.catalog.CatalogSources
import com.nexo.domain.discover.DiscoverMediaTypeFilter
import com.nexo.domain.discover.DiscoverRailState
import com.nexo.domain.discover.DiscoverSourceFilter
import com.nexo.domain.discover.DiscoverStatus
import com.nexo.presentation.viewmodel.DiscoverGenreChip
import com.nexo.presentation.viewmodel.DiscoverUiState
import com.nexo.presentation.viewmodel.DiscoverViewModel
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.molecules.TopBarIdentity
import com.nexo.ui.layout.withoutBottom
import com.nexo.ui.motion.rememberEntranceProgress
import com.nexo.ui.motion.staggeredEnter
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors
import com.nexo.feature.discover.R as FeatureR

/**
 * Discover shell: header, search field, trending chips, then exactly one body
 * state. The body is owned per state — rails own their Loading/Loaded/Hidden
 * lifecycle, so the shell never shows a screen-level spinner for them.
 *
 * The one-time legal disclaimer is NOT composed here: its copy and its
 * `LegalDisclaimerPrefs` gate are `:app`-only (the preferences class lives in
 * `:core:data`, the dialog in `presentation/feature/legal`), so the nav call
 * site owns and overlays it. This screen only needs to know whether it may
 * render results yet.
 *
 * @param userInitial Initial of the signed-in user, resolved by the nav call site
 *   (the screen no longer reaches into a service locator). Null renders a
 *   neutral avatar placeholder.
 * @param onOpenSection Opens the "Ver todo" list for a rail, forwarding the
 *   already-localized section title.
 * @param formatBytes Human-readable byte count for the detail sheet's download
 *   progress; supplied by the host because the byte formatter is `:app`-only.
 * @param contentHidden Suppresses the screen body, e.g. while the host is
 *   gating the session behind the legal disclaimer.
 */
@Composable
fun DiscoverScreen(
    contentPadding: PaddingValues,
    viewModel: DiscoverViewModel,
    topBarIdentity: TopBarIdentity = TopBarIdentity(),
    onOpenSection: (DiscoverRailState.Loaded, String) -> Unit = { _, _ -> },
    formatBytes: (Long) -> String = { "$it B" },
    contentHidden: Boolean = false,
    onGoToLibrary: () -> Unit = {},
    onOpenAudiobook: (String) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    if (contentHidden) return

    val searchActive = uiState.query.isNotBlank() || uiState.status != DiscoverStatus.IDLE
    val shouldAutoExpandFilters = searchActive || uiState.panelFilterCount > 0
    var filtersExpanded by rememberSaveable { mutableStateOf(shouldAutoExpandFilters) }
    var prevAutoExpandFilters by rememberSaveable { mutableStateOf(shouldAutoExpandFilters) }
    LaunchedEffect(shouldAutoExpandFilters) {
        if (shouldAutoExpandFilters && !prevAutoExpandFilters) {
            filtersExpanded = true
        } else if (!shouldAutoExpandFilters && prevAutoExpandFilters) {
            filtersExpanded = false
        }
        prevAutoExpandFilters = shouldAutoExpandFilters
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(contentPadding.withoutBottom()),
    ) {
        DiscoverHeader(
            title = stringResource(FeatureR.string.discover_title),
            identity = topBarIdentity,
            subtitle = headerSubtitle(uiState),
        )

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(start = NexoDimens.spacingMd, top = NexoDimens.spacingSm, end = NexoDimens.spacingMd),
            verticalArrangement = Arrangement.spacedBy(NexoDimens.spacingSm),
        ) {
            DiscoverMediaTypePills(
                selected = uiState.filters.mediaType,
                onSelect = viewModel::setMediaTypeFilter,
            )

            // Search + collapsible Filters bar grouped without outer spacedBy so
            // collapsed filters take literally 0dp of vertical space.
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DiscoverSearchField(
                        query = uiState.query,
                        isSearching = uiState.isSearching,
                        onQueryChange = viewModel::onQueryChange,
                        onClear = { viewModel.onQueryChange("") },
                        onSearch = viewModel::searchFirstPage,
                        modifier = Modifier.weight(1f),
                    )
                    DiscoverFiltersToggleButton(
                        expanded = filtersExpanded,
                        activeFilterCount = uiState.panelFilterCount,
                        onClick = { filtersExpanded = !filtersExpanded },
                    )
                }

                AnimatedVisibility(
                    visible = filtersExpanded,
                    enter = expandVertically(tween(FilterPanelAnimMs)) + fadeIn(tween(FilterPanelAnimMs)),
                    exit = shrinkVertically(tween(FilterPanelAnimMs)) + fadeOut(tween(FilterPanelAnimMs)),
                ) {
                    DiscoverFilterBar(
                        filters = uiState.filters,
                        onLanguageChange = viewModel::setLanguageFilter,
                        onToggleDownloadableOnly = viewModel::toggleDownloadableOnly,
                        onFormatChange = viewModel::setFormatFilter,
                        onClearFilters = viewModel::clearFilters,
                        sources = uiState.sources,
                        sourceFilter = uiState.sourceFilter,
                        onSourceChange = viewModel::setSourceFilter,
                        showSort = uiState.status != DiscoverStatus.IDLE,
                        onSortChange = viewModel::setSortOrder,
                        activeFilterCount = uiState.panelFilterCount,
                        onMediaTypeChange = null,
                        showFormat = uiState.filters.mediaType != DiscoverMediaTypeFilter.AUDIOBOOKS,
                        modifier =
                            Modifier
                                .padding(top = NexoDimens.spacingSm)
                                .testTag("discover_filters_panel"),
                    )
                }
            }

            if (uiState.status == DiscoverStatus.IDLE &&
                !uiState.allRailsFailed &&
                uiState.filters.mediaType != DiscoverMediaTypeFilter.AUDIOBOOKS &&
                uiState.quickGenres.isNotEmpty()
            ) {
                DiscoverGenreRow(
                    genres = uiState.quickGenres,
                    activeTopicTerms = uiState.activeTopicTerms,
                    onGenreClick = { genre, title ->
                        viewModel.openTopicGenre(genre.term, genre.titleRes)?.let { rail ->
                            onOpenSection(rail, title)
                        }
                    },
                    onShuffleClick = viewModel::rotateTopics,
                )
            }

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
            ) {
                // LOADED and LOADING_MORE share one bucket so paging never crossfades
                // (and never resets the scroll of) the results grid.
                val bodyBottomInset = contentPadding.calculateBottomPadding() + NexoDimens.spacingMd
                val bodyState = if (uiState.status == DiscoverStatus.LOADING_MORE) DiscoverStatus.LOADED else uiState.status
                Crossfade(targetState = bodyState, animationSpec = tween(BodyCrossfadeMs), label = "discoverBody") { status ->
                    when (status) {
                        DiscoverStatus.IDLE ->
                            when {
                                uiState.isInitialRailsLoading ->
                                    DiscoverSkeletonState(bottomInset = bodyBottomInset)
                                uiState.allRailsFailed ->
                                    DiscoverAllRailsFailedState(
                                        onRetry = viewModel::retryRails,
                                        modifier = Modifier.padding(bottom = bodyBottomInset),
                                    )
                                else ->
                                    DiscoverIdleRails(
                                        rails = uiState.visibleRails,
                                        attributionNames = uiState.attributionNames,
                                        onOpenBook = viewModel::openDetail,
                                        onSeeAll = onOpenSection,
                                        sourceName = idleSourceName(uiState),
                                        hasActiveFilters = uiState.hasActiveFilters,
                                        onClearFilters = viewModel::clearFilters,
                                        bottomInset = bodyBottomInset,
                                    )
                            }
                        DiscoverStatus.LOADING -> DiscoverSkeletonState(bottomInset = bodyBottomInset)
                        DiscoverStatus.EMPTY ->
                            DiscoverEmptyState(
                                query = uiState.query,
                                onSuggestionClick = { term ->
                                    viewModel.onQueryChange(term)
                                    viewModel.searchFirstPage()
                                },
                                legalEmpty = isLegalEmpty(uiState),
                                sourceName = legalEmptySourceName(uiState),
                                hasActiveFilters = uiState.hasActiveFilters,
                                onClearFilters = viewModel::clearFilters,
                                modifier = Modifier.padding(bottom = bodyBottomInset),
                            )
                        DiscoverStatus.ERROR -> DiscoverErrorState(onRetry = viewModel::retry, modifier = Modifier.padding(bottom = bodyBottomInset))
                        DiscoverStatus.OFFLINE -> DiscoverOfflineState(onRetry = viewModel::retry, onGoToLibrary = onGoToLibrary, modifier = Modifier.padding(bottom = bodyBottomInset))
                        DiscoverStatus.LOADED, DiscoverStatus.LOADING_MORE ->
                            if (uiState.visibleBooks.isEmpty() && uiState.hasActiveFilters) {
                                DiscoverFilteredEmptyState(
                                    onClearFilters = viewModel::clearFilters,
                                    modifier = Modifier.padding(bottom = bodyBottomInset),
                                )
                            } else {
                                DiscoverResultsGrid(
                                    books = uiState.visibleBooks,
                                    nextPage = uiState.nextPage,
                                    isLoadingMore = uiState.status == DiscoverStatus.LOADING_MORE,
                                    onOpen = viewModel::openDetail,
                                    onLoadNext = viewModel::loadNextPage,
                                    attributionNames = uiState.attributionNames,
                                    bottomInset = bodyBottomInset,
                                )
                            }
                    }
                }
            }
        }
    }

    DiscoverDetailSheet(
        detail = uiState.detail,
        detailStatus = uiState.detailStatus,
        download = uiState.download,
        onDownload = viewModel::startDownload,
        onCancelDownload = viewModel::cancelDownload,
        onDismiss = viewModel::dismissDetail,
        accessState = uiState.accessState,
        addonRead = uiState.addonRead,
        addonReadName = uiState.addonReadName,
        addonName = detailAddonName(uiState),
        onOpenAddonRead = { addonId ->
            viewModel.openAddonRead(
                addonId,
                uiState.attributionNames[addonId] ?: addonId,
            )
        },
        onAllowAccessConsent = {
            (uiState.accessState as? AccessResolverState.ConsentRequired)
                ?.addonId
                ?.let(viewModel::grantAccessConsent)
        },
        onDenyAccessConsent = viewModel::denyAccessConsent,
        onAllowAddonConsent = viewModel::grantAddonReadConsent,
        onDenyAddonConsent = viewModel::denyAccessConsent,
        onDismissAddonRead = viewModel::dismissAddonRead,
        onRetryAddonRead = viewModel::retryAddonRead,
        onDownloadAddonStream = viewModel::downloadAddonStream,
        onRetryAccess = {
            uiState.detail?.id?.let(viewModel::openDetail)
        },
        formatBytes = formatBytes,
        audiobookDownload = uiState.audiobookDownload,
        ownedAudiobook = uiState.ownedAudiobook,
        onStartAudiobookDownload = viewModel::startAudiobookDownload,
        onCancelAudiobookDownload = viewModel::cancelAudiobookDownload,
        onOpenAudiobook = onOpenAudiobook,
        onListenAudiobookNow = { viewModel.listenNow(onOpenAudiobook) },
        onGoToLibrary = onGoToLibrary,
    )
}

private const val BodyCrossfadeMs = 220
private const val FilterPanelAnimMs = 180

/**
 * IDLE body: vertically scrollable stack of featured rails. Only Loaded rails
 * are composed — Loading, Hidden, and Error rails render nothing so slow or
 * failing shelves never flash a skeleton or heading and disappear.
 *
 * @param sourceName Non-null when a source filter hid every rail: the column
 *   then says so instead of rendering only the addons entry.
 */
@Composable
private fun DiscoverIdleRails(
    rails: List<DiscoverRailState>,
    onOpenBook: (String) -> Unit,
    onSeeAll: (DiscoverRailState.Loaded, String) -> Unit,
    attributionNames: Map<String, String> = emptyMap(),
    sourceName: String? = null,
    hasActiveFilters: Boolean = false,
    onClearFilters: () -> Unit = {},
    bottomInset: Dp = 0.dp,
) {
    val colors = nexoColors
    val entrance = rememberEntranceProgress(start = rails.any { it is DiscoverRailState.Loaded })
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = bottomInset),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        rails.forEachIndexed { index, rail ->
            if (rail is DiscoverRailState.Loaded) {
                DiscoverRailSection(
                    modifier = Modifier.staggeredEnter(entrance, index),
                    state = rail,
                    onBookClick = onOpenBook,
                    onSeeAll = onSeeAll,
                    attributionNames = attributionNames,
                )
            }
        }
        if (hasActiveFilters && rails.isNotEmpty() && rails.all { it is DiscoverRailState.Hidden }) {
            DiscoverFilteredEmptyState(
                onClearFilters = onClearFilters,
            )
        } else if (sourceName != null && rails.all { it is DiscoverRailState.Hidden }) {
            Text(
                text = stringResource(FeatureR.string.discover_idle_source_empty, sourceName),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
            )
        }
    }
}

/**
 * Single discrete fallback shown ONLY when every IDLE rail failed at once
 * (and the device is not offline).
 */
@Composable
private fun DiscoverAllRailsFailedState(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(FeatureR.string.discover_error_upstream),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            TextButton(onClick = onRetry) {
                Text(
                    text = stringResource(FeatureR.string.discover_retry),
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 14.sp),
                    color = colors.accentOrange,
                )
            }
        }
    }
}

@Composable
private fun headerSubtitle(uiState: DiscoverUiState): String? =
    if ((uiState.status == DiscoverStatus.LOADED || uiState.status == DiscoverStatus.LOADING_MORE) && uiState.totalCount > 0) {
        stringResource(FeatureR.string.discover_results_count, uiState.totalCount)
    } else {
        null
    }

/**
 * Single unified horizontal genre row for IDLE Discover (replaces the old
 * duplicate trending + quick-genre rows). Uses subtle neutral surface/border
 * pills so genres never visually compete with the solid accent orange of
 * [DiscoverMediaTypePills], alongside a discreet shuffle action.
 */
@Composable
private fun DiscoverGenreRow(
    genres: List<DiscoverGenreChip>,
    activeTopicTerms: Set<String>,
    onGenreClick: (DiscoverGenreChip, String) -> Unit,
    onShuffleClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val shuffleLabel = stringResource(FeatureR.string.discover_shuffle_genres)

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("discover_genre_bar"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LazyRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(genres.distinctBy { it.term }, key = { it.term }) { genre ->
                val label = stringResource(genre.titleRes)
                val featured = genre.term in activeTopicTerms
                val containerColor = if (featured) colors.surfaceVariant else Color.Transparent
                val borderColor = if (featured) colors.textSecondary.copy(alpha = 0.35f) else colors.borderSubtle
                val labelColor = if (featured) colors.textPrimary else colors.textSecondary
                Box(
                    modifier =
                        Modifier
                            .clip(CircleShape)
                            .background(containerColor)
                            .border(1.dp, borderColor, CircleShape)
                            .clickable(onClickLabel = label) {
                                uiSoundPlayer.play(UiSound.PILL)
                                onGenreClick(genre, label)
                            }.testTag("discover_genre_chip_${genre.term}")
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (featured) FontWeight.SemiBold else FontWeight.Medium,
                        color = labelColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        Row(
            modifier =
                Modifier
                    .clip(CircleShape)
                    .clickable(onClickLabel = shuffleLabel) {
                        uiSoundPlayer.play(UiSound.PILL)
                        onShuffleClick()
                    }.testTag("discover_genre_shuffle")
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Shuffle,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = colors.textSecondary,
            )
            Text(
                text = shuffleLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = colors.textSecondary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * U5: true when a universal-source chip narrowed a non-empty result list to
 * zero visible books — "sin coincidencias legales" in the filtered source,
 * not a globally empty catalog.
 */
private fun isLegalEmpty(uiState: DiscoverUiState): Boolean =
    uiState.books.isNotEmpty() &&
        uiState.visibleBooks.isEmpty() &&
        uiState.sourceFilter is DiscoverSourceFilter.Source

/** Display name of the source filter causing [isLegalEmpty], if known. */
@Composable
private fun legalEmptySourceName(uiState: DiscoverUiState): String? {
    val filter = uiState.sourceFilter as? DiscoverSourceFilter.Source ?: return null
    return uiState.sources.find { it.sourceId == filter.sourceId }?.name
}

/**
 * Display name of the active source filter in IDLE, so the rail column can say
 * why it is empty when a source narrows every rail to zero. Null under "All".
 */
@Composable
private fun idleSourceName(uiState: DiscoverUiState): String? = legalEmptySourceName(uiState)

/** Display name of the addon that sourced the open detail book, if any. */
private fun detailAddonName(uiState: DiscoverUiState): String? {
    val addonId = uiState.detail?.provider?.let(CatalogSources::addonIdOf) ?: return null
    return uiState.attributionNames[addonId]
}
