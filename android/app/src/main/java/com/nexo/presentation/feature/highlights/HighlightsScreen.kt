package com.nexo.presentation.feature.highlights

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.R
import com.nexo.domain.model.Book
import com.nexo.domain.model.Highlight
import com.nexo.presentation.viewmodel.HighlightsViewModel
import com.nexo.ui.components.molecules.ExportHighlightsBottomSheet
import com.nexo.ui.components.molecules.HighlightExportHelper
import com.nexo.ui.components.molecules.NexoSelector
import com.nexo.ui.components.molecules.SelectorOption
import com.nexo.ui.components.molecules.TopBarIdentity
import com.nexo.ui.components.molecules.rememberExportColorLabels
import com.nexo.ui.layout.withoutBottom
import com.nexo.ui.theme.NexoDimens

@Composable
fun HighlightsScreen(
    contentPadding: PaddingValues,
    viewModel: HighlightsViewModel,
    identity: TopBarIdentity = TopBarIdentity(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        viewModel.syncHighlights()
    }
    HighlightsScreenContent(
        uiState = uiState,
        contentPadding = contentPadding,
        identity = identity,
        syncState = syncState,
        isManualTriggered = true,
        onSyncRefresh = viewModel::onManualSync,
        onBookFilterChanged = viewModel::onBookFilterChanged,
        onTagFilterChanged = viewModel::onTagFilterChanged,
        onSearchQueryChange = viewModel::onSearchQueryChanged,
        onTypeFilterChanged = viewModel::onTypeFilterChanged,
        onColorFilterChanged = viewModel::onColorFilterChanged,
        onColorFilterReset = viewModel::onColorFilterReset,
        onCopyHighlight = viewModel::onCopyHighlight,
        onEditHighlightNote = viewModel::onEditHighlightNote,
        onChangeHighlightColor = viewModel::onChangeHighlightColor,
        onViewInBook = viewModel::onViewInBook,
        onAddHighlightTag = viewModel::onAddHighlightTag,
        onDeleteHighlight = viewModel::onDeleteHighlight,
        onSaveHighlightNote = viewModel::onSaveHighlightNote,
        onDismissEditHighlight = viewModel::dismissEditHighlight,
        onDismissDeleteHighlightDialog = viewModel::dismissDeleteHighlightDialog,
        onConfirmDeleteHighlight = viewModel::confirmDeleteHighlight,
        onDismissColorPicker = viewModel::dismissColorPicker,
        onConfirmColorChange = viewModel::onConfirmColorChange,
        onDismissTagEdit = viewModel::dismissTagEdit,
        onTagEditTextChanged = viewModel::onTagEditTextChanged,
        onSaveHighlightTag = viewModel::onSaveHighlightTag,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HighlightsScreenContent(
    uiState: HighlightsUiState,
    contentPadding: PaddingValues,
    identity: TopBarIdentity = TopBarIdentity(),
    syncState: com.nexo.presentation.viewmodel.highlights.HighlightsSyncState = com.nexo.presentation.viewmodel.highlights.HighlightsSyncState.Idle,
    isManualTriggered: Boolean = false,
    onSyncRefresh: () -> Unit = {},
    onBookFilterChanged: (String?) -> Unit,
    onTagFilterChanged: (String?) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onTypeFilterChanged: (String) -> Unit,
    onColorFilterChanged: (String) -> Unit,
    onColorFilterReset: () -> Unit,
    onCopyHighlight: (Highlight) -> Unit,
    onEditHighlightNote: (Highlight) -> Unit,
    onChangeHighlightColor: (Highlight) -> Unit,
    onViewInBook: (Highlight) -> Unit,
    onAddHighlightTag: (Highlight) -> Unit,
    onDeleteHighlight: (Highlight) -> Unit,
    onSaveHighlightNote: (String) -> Unit,
    onDismissEditHighlight: () -> Unit,
    onDismissDeleteHighlightDialog: () -> Unit,
    onConfirmDeleteHighlight: () -> Unit,
    onDismissColorPicker: () -> Unit,
    onConfirmColorChange: (String) -> Unit,
    onDismissTagEdit: () -> Unit,
    onTagEditTextChanged: (String) -> Unit,
    onSaveHighlightTag: (String) -> Unit,
) {
    var showSearch by remember { mutableStateOf(false) }
    var showBookSelector by remember { mutableStateOf(false) }
    var showTagSelector by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }

    val bookOptions =
        remember(uiState.books) {
            listOf(
                SelectorOption("all", R.string.highlights_filter_all_books, icon = com.nexo.ui.icons.NexoIcons.Book),
            ) + uiState.books.map { SelectorOption(it.id, labelRes = null, label = it.title) }
        }

    if (showBookSelector) {
        NexoSelector(
            title = stringResource(R.string.highlights_filter_book),
            options = bookOptions,
            selectedOptionId = uiState.bookFilter ?: "all",
            onOptionSelected = { option ->
                onBookFilterChanged(if (option.id == "all") null else option.id)
                showBookSelector = false
            },
            onDismiss = { showBookSelector = false },
        )
    }

    val tagOptions =
        remember(uiState.availableTags) {
            listOf(
                SelectorOption("all", R.string.highlights_filter_all_tags),
            ) + uiState.availableTags.map { SelectorOption(it, labelRes = null, label = it) }
        }

    if (showTagSelector) {
        NexoSelector(
            title = stringResource(R.string.highlights_filter_tag),
            options = tagOptions,
            selectedOptionId = uiState.tagFilter ?: "all",
            onOptionSelected = { option ->
                onTagFilterChanged(if (option.id == "all") null else option.id)
                showTagSelector = false
            },
            onDismiss = { showTagSelector = false },
        )
    }

    val isSyncing = syncState is com.nexo.presentation.viewmodel.highlights.HighlightsSyncState.Syncing
    // The pull-to-refresh indicator belongs to the user's own gesture only: an
    // automatic pull must never spin it, or screen entry looks like a refresh.
    val isManualSyncing = isSyncing && isManualTriggered
    val pullState = rememberPullToRefreshState()

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(contentPadding.withoutBottom()),
    ) {
        PullToRefreshBox(
            isRefreshing = isManualSyncing,
            onRefresh = onSyncRefresh,
            state = pullState,
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                // No horizontal padding here: the top bar is full-bleed and every
                // section below applies HighlightsHorizontalInset itself.
                contentPadding = PaddingValues(bottom = NexoDimens.spacingMd + contentPadding.calculateBottomPadding()),
                verticalArrangement = Arrangement.spacedBy(NexoDimens.spacingMd),
            ) {
                item {
                    HighlightsHeaderSection(
                        identity = identity,
                        onSearchClick = { showSearch = !showSearch },
                        syncState = syncState,
                        isManualTriggered = isManualTriggered,
                        showExportAction = uiState.filteredHighlights.isNotEmpty(),
                        onExportClick = { showExportSheet = true },
                    )
                }
                item {
                    HighlightsSearchSection(
                        showSearch = showSearch,
                        searchQuery = uiState.searchQuery,
                        onSearchQueryChange = onSearchQueryChange,
                    )
                }
                item {
                    HighlightsFilterSection(
                        uiState = uiState,
                        onTypeFilterChanged = onTypeFilterChanged,
                        onBookFilterClick = { showBookSelector = true },
                        onTagFilterClick = { showTagSelector = true },
                        onColorFilterChanged = onColorFilterChanged,
                        onColorFilterReset = onColorFilterReset,
                    )
                }
                item {
                    HighlightsListSection(
                        uiState = uiState,
                        onCopyHighlight = onCopyHighlight,
                        onEditHighlightNote = onEditHighlightNote,
                        onChangeHighlightColor = onChangeHighlightColor,
                        onViewInBook = onViewInBook,
                        onAddHighlightTag = onAddHighlightTag,
                        onDeleteHighlight = onDeleteHighlight,
                        onTagFilterChanged = onTagFilterChanged,
                    )
                }
            }
        }
    }

    HighlightsDialogs(
        uiState = uiState,
        onSaveHighlightNote = onSaveHighlightNote,
        onDismissEditHighlight = onDismissEditHighlight,
        onDismissDeleteHighlightDialog = onDismissDeleteHighlightDialog,
        onConfirmDeleteHighlight = onConfirmDeleteHighlight,
        onDismissColorPicker = onDismissColorPicker,
        onConfirmColorChange = onConfirmColorChange,
        onDismissTagEdit = onDismissTagEdit,
        onTagEditTextChanged = onTagEditTextChanged,
        onSaveHighlightTag = onSaveHighlightTag,
    )

    if (showExportSheet && uiState.filteredHighlights.isNotEmpty()) {
        val exportColorLabels = rememberExportColorLabels()
        val exportPageTemplate = stringResource(com.nexo.ui.R.string.export_highlights_page_label)
        val fallbackTitle = stringResource(com.nexo.ui.R.string.export_highlights_default_title)
        val exportableBooks =
            remember(uiState.filteredHighlights, uiState.books, exportColorLabels, exportPageTemplate, fallbackTitle) {
                HighlightExportHelper.toExportableBooks(
                    highlights = uiState.filteredHighlights,
                    booksById = uiState.books.associateBy { it.id },
                    colorLabelProvider = { exportColorLabels[it].orEmpty() },
                    pageLabelProvider = { page ->
                        String.format(java.util.Locale.getDefault(), exportPageTemplate, page)
                    },
                    defaultBookTitle = fallbackTitle,
                )
            }
        ExportHighlightsBottomSheet(
            books = exportableBooks,
            onDismiss = { showExportSheet = false },
        )
    }
}
