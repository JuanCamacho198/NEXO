package com.nexo.presentation.screen.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import com.nexo.R
import com.nexo.domain.model.BookLayout
import com.nexo.domain.model.Bookmark
import com.nexo.domain.model.webArticleSourceUrl
import com.nexo.presentation.feature.highlights.HighlightsSheet
import com.nexo.presentation.feature.highlights.utils.ChapterLocation
import com.nexo.presentation.screen.PageBookmarkRibbon
import com.nexo.presentation.screen.cbz.CbzSettingsSheet
import com.nexo.presentation.viewmodel.ReaderViewModel
import com.nexo.presentation.viewmodel.reader.AnnotationUiState
import com.nexo.presentation.viewmodel.reader.ReaderEngine
import com.nexo.presentation.viewmodel.reader.SearchUiState
import com.nexo.presentation.viewmodel.reader.SessionUiState
import com.nexo.presentation.viewmodel.reader.SettingsUiState
import com.nexo.presentation.viewmodel.reader.SleepTimerUiState
import com.nexo.presentation.viewmodel.reader.readerEngine
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.molecules.BookmarksSheet
import com.nexo.ui.components.molecules.ChaptersSheet
import com.nexo.ui.components.molecules.HighlightAnnotationModal
import com.nexo.ui.components.molecules.SearchBottomSheet
import com.nexo.ui.components.molecules.SleepTimerOverlay
import com.nexo.ui.components.molecules.SleepTimerPreset
import com.nexo.ui.components.molecules.SleepTimerSheet
import com.nexo.ui.components.molecules.SplitSettingsSheet

@Composable
fun ReaderScreenOverlaysHost(
    annotationUiState: AnnotationUiState,
    searchUiState: SearchUiState,
    settingsUiState: SettingsUiState,
    sleepTimerUiState: SleepTimerUiState,
    sessionUiState: SessionUiState,
    viewModel: ReaderViewModel,
    showSleepTimerSheet: Boolean,
    onDismissSleepTimerSheet: () -> Unit,
    showGoToPageDialog: Boolean,
    goToPageInput: String,
    goToPageError: String?,
    onGoToPageInputChange: (String) -> Unit,
    onGoToPageConfirm: () -> Unit,
    onDismissGoToPage: () -> Unit,
    pageBookmark: Bookmark?,
    showBookmarksSheet: Boolean,
    onDismissBookmarksSheet: () -> Unit,
    onAddBookmark: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val uiSoundPlayer = LocalUiSoundPlayer.current

    PageBookmarkRibbon(visible = pageBookmark != null)

    if (showBookmarksSheet) {
        BookmarksSheet(
            bookmarks = annotationUiState.bookmarks,
            pageBookmark = pageBookmark,
            onAddBookmark = onAddBookmark,
            onRemoveBookmark = {
                uiSoundPlayer.play(UiSound.TOGGLE_OFF)
                viewModel.deleteBookmark(it.id)
            },
            onBookmarkSelected = { viewModel.onBookmarkSelected(it) },
            onDismiss = onDismissBookmarksSheet,
        )
    }

    if (searchUiState.isSearchActive) {
        SearchBottomSheet(
            query = searchUiState.searchQuery,
            results = searchUiState.searchResults,
            isSearching = searchUiState.isSearching,
            onQueryChange = {
                viewModel.searchStateHolder.onSearchQuery(
                    it,
                    sessionUiState.readiumPublication,
                    sessionUiState.bookFormat,
                    sessionUiState.chapters,
                )
            },
            onClearQuery = { viewModel.onClearSearch() },
            onResultSelected = { viewModel.onSearchResultSelected(it) },
            onDismiss = { viewModel.onDismissSearch() },
            // A fixed-layout book's search hits are grouped by page and a quiet PDF viewer means
            // the format has no search at all, not that the query found nothing.
            isPagedFormat = sessionUiState.bookFormat?.capabilities?.layout == BookLayout.FIXED,
            isSearchUnavailable = searchUiState.isSearchUnavailable,
        )
    }

    if (annotationUiState.showHighlightsSheet) {
        var resolvedTitle by remember(sessionUiState.selectedBookId) { mutableStateOf("") }
        var resolvedAuthor by remember(sessionUiState.selectedBookId) { mutableStateOf<String?>(null) }
        var resolvedSourceUrl by remember(sessionUiState.selectedBookId) { mutableStateOf<String?>(null) }
        LaunchedEffect(sessionUiState.selectedBookId, sessionUiState.readiumPublication) {
            val book = viewModel.loadQuoteBook()
            val pubMeta = sessionUiState.readiumPublication?.metadata
            resolvedTitle =
                book?.title?.takeIf { it.isNotBlank() }
                    ?: pubMeta?.title?.takeIf { it.isNotBlank() }
                    ?: ""
            resolvedAuthor =
                book?.author?.takeIf { it.isNotBlank() }
                    ?: pubMeta
                        ?.authors
                        ?.mapNotNull { it.name.takeIf { name -> name.isNotBlank() } }
                        ?.joinToString(", ")
                        ?.takeIf { it.isNotBlank() }
            resolvedSourceUrl = book?.webArticleSourceUrl()
        }
        HighlightsSheet(
            highlights = annotationUiState.highlights,
            onHighlightSelected = { viewModel.onHighlightSelected(it) },
            onDismiss = { viewModel.interactionHolder.onToggleHighlightsPanel() },
            chapters = sessionUiState.chapters.map { ChapterLocation(it.index, it.title, it.href) },
            bookTitle = resolvedTitle,
            bookAuthor = resolvedAuthor,
            bookSourceUrl = resolvedSourceUrl,
        )
    }

    if (sessionUiState.showTocSheet) {
        ChaptersSheet(
            chapters = sessionUiState.chapters,
            currentChapterIndex = sessionUiState.currentChapterIndex,
            onChapterSelected = { idx -> viewModel.lifecycleHolder.goToChapter(idx) },
            onDismiss = { viewModel.lifecycleHolder.onToggleTocSheet() },
            progressPercent = sessionUiState.progressPercent,
            chapterStartFractions = sessionUiState.chapterStartFractions,
        )
    }

    AnimatedVisibility(
        visible =
            settingsUiState.showSplitSettings &&
                sessionUiState.chapters.isNotEmpty() &&
                sessionUiState.bookFormat?.readerEngine != ReaderEngine.CBZ,
        enter = slideInVertically(tween(280)) { it } + fadeIn(tween(180)),
        exit = slideOutVertically(tween(220)) { it } + fadeOut(tween(180)),
    ) {
        SplitSettingsSheet(
            settings = settingsUiState.readerSettings,
            onSettingsChanged = { viewModel.settingsManager.updateReaderSettings(it) },
            onDismiss = { viewModel.settingsManager.onDismissSplitSettings() },
            supportsTextSettings = sessionUiState.bookFormat?.capabilities?.supportsTextSettings ?: true,
        )
    }

    if (sessionUiState.showCbzSettingsSheet && sessionUiState.bookFormat?.readerEngine == ReaderEngine.CBZ) {
        CbzSettingsSheet(
            prefs = sessionUiState.cbzPrefs,
            onPrefsChanged = { viewModel.lifecycleHolder.onUpdateCbzPrefs(it) },
            onDismiss = { viewModel.lifecycleHolder.onDismissCbzSettingsSheet() },
        )
    }

    if (showSleepTimerSheet) {
        SleepTimerSheet(
            isActive = sleepTimerUiState.isActive,
            remainingFormatted = viewModel.sleepTimerManager.formatRemaining(sleepTimerUiState.remainingSecs),
            presets =
                listOf(
                    SleepTimerPreset("5", 5),
                    SleepTimerPreset("10", 10),
                    SleepTimerPreset("15", 15),
                    SleepTimerPreset("30", 30),
                    SleepTimerPreset(
                        label = stringResource(R.string.reader_sleep_timer_end_of_chapter),
                        minutes = Int.MIN_VALUE,
                        isEndOfChapter = true,
                    ),
                ),
            onPresetSelected = { minutes: Int ->
                viewModel.sleepTimerManager.startTimer(minutes)
                onDismissSleepTimerSheet()
            },
            onCancel = {
                viewModel.sleepTimerManager.cancel()
                onDismissSleepTimerSheet()
            },
            onDismiss = onDismissSleepTimerSheet,
        )
    }

    if (sleepTimerUiState.isFinished) {
        SleepTimerOverlay(
            onDismiss = { viewModel.sleepTimerManager.dismissOverlay() },
        )
    }

    if (annotationUiState.showNoteModal) {
        HighlightAnnotationModal(
            titleRes = R.string.note_modal_title,
            hintRes = R.string.annotation_textarea_note_hint,
            snippetLabelRes = R.string.annotation_snippet_label,
            selectedText = annotationUiState.selectedText,
            initialText = annotationUiState.activeNoteText,
            onSave = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                uiSoundPlayer.play(UiSound.BOOKMARK)
                viewModel.interactionHolder.onSaveNote(it)
            },
            onDismiss = { viewModel.interactionHolder.onDismissNoteModal() },
        )
    }

    if (showGoToPageDialog && sessionUiState.totalPdfPages > 0) {
        AlertDialog(
            onDismissRequest = onDismissGoToPage,
            title = { Text(text = stringResource(R.string.reader_go_to_page)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = goToPageInput,
                        onValueChange = {
                            onGoToPageInputChange(it)
                        },
                        label = { Text(text = stringResource(R.string.reader_go_to_page_input_label)) },
                        singleLine = true,
                        isError = goToPageError != null,
                        supportingText = {
                            val error = goToPageError
                            if (error != null) {
                                Text(text = error)
                            } else {
                                Text(
                                    text = stringResource(R.string.reader_go_to_page_input_hint, sessionUiState.totalPdfPages),
                                )
                            }
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onGoToPageConfirm) {
                    Text(text = stringResource(R.string.reader_go))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissGoToPage) {
                    Text(text = stringResource(R.string.reader_cancel))
                }
            },
        )
    }
}
