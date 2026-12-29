package com.nexo.presentation.screen.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.model.Book
import com.nexo.domain.model.ReaderColumns
import com.nexo.domain.model.ScrollMode
import com.nexo.presentation.screen.ReadiumPdfReaderContent
import com.nexo.presentation.screen.ReadiumReaderContent
import com.nexo.presentation.screen.cbz.CbzReaderContent
import com.nexo.presentation.screen.pdfjs.PdfJsReaderContent
import com.nexo.presentation.screen.pdfjs.PdfJsSpike
import com.nexo.presentation.screen.readium.buildNavigatorConfig
import com.nexo.presentation.viewmodel.ReaderViewModel
import com.nexo.presentation.viewmodel.reader.AnnotationUiState
import com.nexo.presentation.viewmodel.reader.ReaderEngine
import com.nexo.presentation.viewmodel.reader.SessionUiState
import com.nexo.presentation.viewmodel.reader.SettingsUiState
import com.nexo.presentation.viewmodel.reader.readerEngine
import com.nexo.ui.components.molecules.SelectionOverlay
import com.nexo.ui.layout.AdaptiveLayout
import com.nexo.ui.layout.rememberReaderMaxWidth
import com.nexo.ui.layout.rememberWindowWidthDp
import kotlinx.coroutines.flow.MutableSharedFlow

@Composable
fun ReaderScreenContentHost(
    annotationUiState: AnnotationUiState,
    settingsUiState: SettingsUiState,
    sessionUiState: SessionUiState,
    loadRequested: Boolean,
    viewModel: ReaderViewModel,
    selectionCallbacks: ReaderSelectionCallbacks,
    onShowChrome: () -> Unit,
    onToggleChrome: () -> Unit,
    inspectHighlightsHtmlTrigger: MutableSharedFlow<Unit>,
    logWebViewTreeTrigger: MutableSharedFlow<Unit>,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    nextComicVolume: Book? = null,
    onOpenNextVolume: (Book) -> Unit = {},
) {
    val currentOnShowChrome by rememberUpdatedState(onShowChrome)
    val currentOnToggleChrome by rememberUpdatedState(onToggleChrome)
    val stableOnShowChrome = remember { { currentOnShowChrome() } }
    val stableOnToggleChrome = remember { { currentOnToggleChrome() } }

    val error = sessionUiState.error
    val readiumPublication = sessionUiState.readiumPublication

    @Composable
    fun SharedSelectionOverlay() {
        SelectionOverlay(
            selectionState = annotationUiState.selectionState,
            showColorPickerPopover = annotationUiState.showColorPickerPopover,
            showTagInput = annotationUiState.showTagInput,
            tagSuggestions = annotationUiState.tagSuggestions,
            activeTagText = annotationUiState.activeTagText,
            showDefinitionInput = annotationUiState.showDefinitionInput,
            activeDefinitionText = annotationUiState.activeDefinitionText,
            showTranslationPanel = annotationUiState.showTranslationPanel,
            translationPanelState = annotationUiState.translationPanelState,
            showDefinitionPanel = annotationUiState.showDefinitionPanel,
            definitionPanelState = annotationUiState.definitionPanelState,
            // Read from the LIVE interaction state, never from the callbacks
            // snapshot: the selector writes this value and must see it come
            // back, or the chip keeps showing the previous language.
            definitionLanguage = annotationUiState.definitionLanguage,
            definitionWord = annotationUiState.definitionWord,
            selectionRect = annotationUiState.selectionRect,
            selectedText = annotationUiState.selectedText,
            highlights = annotationUiState.highlights,
            activeHighlightColor = selectionCallbacks.activeOverlayHighlightColor.value,
            customHighlightColors = settingsUiState.readerSettings.customHighlightColors,
            onColorSelected = selectionCallbacks.onColorSelected,
            onCopy = selectionCallbacks.onCopy,
            onDismissContextMenu = selectionCallbacks.onDismiss,
            onDelete = selectionCallbacks.onDelete,
            onAddTag = selectionCallbacks.onAddTag,
            onAnnotate = selectionCallbacks.onAnnotate,
            onShare = selectionCallbacks.onShare,
            onShareQuote = selectionCallbacks.onShareQuote,
            onDictionary = selectionCallbacks.onDictionary,
            onDefine = selectionCallbacks.onDefine,
            onTranslate = selectionCallbacks.onTranslate,
            onDismissTranslation = selectionCallbacks.onDismissTranslation,
            onTranslationSourceChosen = selectionCallbacks.onTranslationSourceChosen,
            onTranslationTargetChosen = selectionCallbacks.onTranslationTargetChosen,
            onDismissDefinition = selectionCallbacks.onDismissDefinitionPanel,
            onDefinitionLanguageChosen = selectionCallbacks.onDefinitionLanguageChosen,
            onAddDefinitionToDictionary = selectionCallbacks.onAddDefinitionToDictionary,
            onShowColorPickerPopover = selectionCallbacks.onShowColorPicker,
            onDismissColorPickerPopover = selectionCallbacks.onDismissColorPicker,
            onTagTextChanged = selectionCallbacks.onTagTextChanged,
            onSaveTag = selectionCallbacks.onSaveTag,
            onDismissTagInput = selectionCallbacks.onDismissTag,
            onDefinitionTextChanged = selectionCallbacks.onDefinitionTextChanged,
            onSaveDefinition = selectionCallbacks.onSaveDefinition,
            onDismissDefinitionInput = selectionCallbacks.onDismissDefinitionInput,
        )
    }

    when {
        !loadRequested || sessionUiState.isLoading -> {
            LoadingContent(loadTimeMs = sessionUiState.loadTimeMs, modifier = modifier)
        }
        error != null -> {
            ErrorContent(error = error, onRetry = onRetry, modifier = modifier)
        }
        else ->
            when (sessionUiState.bookFormat?.readerEngine) {
                ReaderEngine.PDF_JS ->
                    when {
                        PdfJsSpike.ACTIVE && !sessionUiState.bookFilePath.isNullOrBlank() -> {
                            // The overlay is a sibling of the reader content, not a child: both
                            // fill this one Box, so the PDF.js viewport and the overlay share
                            // their origin and no view translation is needed (see SelectionOverlay).
                            Box(modifier = modifier.fillMaxSize()) {
                                PdfJsReaderContent(
                                    bookPath = sessionUiState.bookFilePath.orEmpty(),
                                    viewModel = viewModel,
                                    onToggleChrome = stableOnToggleChrome,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                SharedSelectionOverlay()
                            }
                        }
                        readiumPublication != null -> {
                            Box(modifier = modifier.fillMaxSize()) {
                                ReadiumPdfReaderContent(
                                    publication = readiumPublication,
                                    highlights = annotationUiState.highlights,
                                    readerSettings = settingsUiState.readerSettings,
                                    viewModel = viewModel,
                                    onShowChrome = stableOnShowChrome,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                SharedSelectionOverlay()
                            }
                        }
                        else -> UnknownErrorContent(error = error, onRetry = onRetry, modifier = modifier)
                    }
                ReaderEngine.CBZ ->
                    if (!sessionUiState.bookFilePath.isNullOrBlank() && sessionUiState.totalCbzPages > 0) {
                        CbzReaderContent(
                            filePath = sessionUiState.bookFilePath.orEmpty(),
                            fileModifiedMs = sessionUiState.cbzFileModifiedMs,
                            totalPages = sessionUiState.totalCbzPages,
                            currentPage = sessionUiState.currentCbzPage,
                            prefs = sessionUiState.cbzPrefs,
                            pageDimensions = sessionUiState.cbzPageDimensions,
                            onPageChanged = { page -> viewModel.lifecycleHolder.onCbzPageChanged(page) },
                            onToggleChrome = stableOnToggleChrome,
                            nextVolumeTitle = nextComicVolume?.title,
                            onOpenNextVolume = nextComicVolume?.let { next -> { onOpenNextVolume(next) } },
                            modifier = modifier.fillMaxSize(),
                        )
                    } else {
                        UnknownErrorContent(error = error, onRetry = onRetry, modifier = modifier)
                    }
                ReaderEngine.READIUM, null ->
                    if (sessionUiState.chapters.isNotEmpty() && readiumPublication != null) {
                        // Past 600dp a single text column is capped so a tablet does not turn a
                        // book into one 1200dp-wide line; two-column paginated spreads relax the
                        // cap so wide screens can actually display two columns. Null at phone widths.
                        val settings = settingsUiState.readerSettings
                        val paginated = !(settings.scrollMode == ScrollMode.VERTICAL || settings.verticalScroll)
                        val windowWidthDp = rememberWindowWidthDp()
                        val allowTwoColumns =
                            paginated &&
                                (
                                    settings.columns == ReaderColumns.TWO ||
                                        (settings.columns == ReaderColumns.AUTO && windowWidthDp >= AdaptiveLayout.TWO_COLUMN_MIN_WIDTH_DP)
                                )
                        val navigatorConfig = remember { buildNavigatorConfig(settings) }
                        val initialLocator = remember(readiumPublication) { sessionUiState.readiumLocator }
                        val readerMaxWidth = rememberReaderMaxWidth(allowTwoColumns = allowTwoColumns)
                        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .then(if (readerMaxWidth != null) Modifier.widthIn(max = readerMaxWidth) else Modifier)
                                        .fillMaxHeight(),
                            ) {
                                ReadiumReaderContent(
                                    publication = readiumPublication,
                                    navigatorConfig = navigatorConfig,
                                    highlights = annotationUiState.highlights,
                                    readerSettings = settings,
                                    viewModel = viewModel,
                                    initialLocator = initialLocator,
                                    inspectHighlightsHtmlTrigger = inspectHighlightsHtmlTrigger,
                                    logWebViewTreeTrigger = logWebViewTreeTrigger,
                                    onShowChrome = stableOnShowChrome,
                                    onToggleChrome = stableOnToggleChrome,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                SharedSelectionOverlay()
                            }
                        }
                    } else {
                        UnknownErrorContent(error = error, onRetry = onRetry, modifier = modifier)
                    }
            }
    }
}

@Composable
private fun UnknownErrorContent(
    error: String?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ErrorContent(
        error = error ?: stringResource(R.string.error_unknown),
        onRetry = onRetry,
        modifier = modifier,
    )
}

@Composable
private fun LoadingContent(
    loadTimeMs: Long?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = Color(0xFFADC6FF))
        if (loadTimeMs != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.reader_loaded_in, loadTimeMs),
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF718096),
            )
        }
    }
}

@Composable
private fun ErrorContent(
    error: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = error,
            style = MaterialTheme.typography.bodyLarge,
            color = Color(0xFFEF4444),
        )
        Spacer(modifier = Modifier.height(16.dp))
        Button(onClick = onRetry) {
            Text(text = stringResource(R.string.reader_retry))
        }
    }
}
