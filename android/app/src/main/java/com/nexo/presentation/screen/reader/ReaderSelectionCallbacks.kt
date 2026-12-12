package com.nexo.presentation.screen.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import com.nexo.presentation.viewmodel.ReaderViewModel
import com.nexo.presentation.viewmodel.reader.AnnotationUiState
import com.nexo.presentation.viewmodel.reader.ReaderSelectionState

data class ReaderSelectionCallbacks(
    val onColorSelected: (String) -> Unit,
    val onCopy: () -> Unit,
    val onDismiss: () -> Unit,
    val onDelete: () -> Unit,
    val onAddTag: () -> Unit,
    val onAnnotate: () -> Unit,
    val onShare: () -> Unit,
    val onShareQuote: () -> Unit = {},
    val onDictionary: () -> Unit,
    val onDefine: () -> Unit,
    val onTranslate: () -> Unit,
    val onDismissTranslation: () -> Unit,
    /** A source picked in the language bar, or `null` for "Automatic (detect)". */
    val onTranslationSourceChosen: (String?) -> Unit,
    /** A destination picked in the language bar, or `null` to follow the device. */
    val onTranslationTargetChosen: (String?) -> Unit,
    /** Closes the definition panel ("Close" on the lookup card). */
    val onDismissDefinitionPanel: () -> Unit,
    /** A definition language picked in the panel's selector. */
    val onDefinitionLanguageChosen: (String?) -> Unit,
    /** The explicit bridge from the lookup result to the personal dictionary. */
    val onAddDefinitionToDictionary: () -> Unit,
    val onShowColorPicker: () -> Unit,
    val onDismissColorPicker: () -> Unit,
    val onTagTextChanged: (String) -> Unit,
    val onSaveTag: () -> Unit,
    val onDismissTag: () -> Unit,
    val onDefinitionTextChanged: (String) -> Unit,
    val onSaveDefinition: () -> Unit,
    /** Cancels the save-to-personal-dictionary input card. */
    val onDismissDefinitionInput: () -> Unit,
    val activeOverlayHighlightColor: State<String?>,
)

/**
 * Selection-menu callbacks + active-highlight tint for [SelectionOverlay].
 *
 * All reads come from the annotation slice ([AnnotationUiState]); this file
 * must not read the deleted Reader uiState aggregate (SDD reader-uiState-cleanup S2).
 *
 * Product note (tint decision, S2): the previous `uiState.activeHighlightId`
 * read was dead — the aggregate field has zero writers and is always null, so
 * the overlay tint always fell back to yellow. The active id is derived live
 * from the coordinator-owned selection (`selectionState as? Existing`), which
 * ACTIVATES the tint: tapping an existing highlight now tints its context menu
 * with that highlight's color instead of the fallback. This matches the clear
 * mirror intent of the original lookup; flag to product if bug-compatible-null
 * (always-yellow) is ever preferred.
 */
@Composable
fun rememberReaderSelectionCallbacks(
    viewModel: ReaderViewModel,
    context: Context,
    annotationUiState: AnnotationUiState,
): ReaderSelectionCallbacks {
    // Expose-coordinator path (probe DECIDED, S1): NO AnnotationUiState
    // extension — the id derives synchronously from the selection the
    // coordinator already owns, which S2 receives via the slice.
    val activeHighlightId = (annotationUiState.selectionState as? ReaderSelectionState.Existing)?.highlight?.id
    val activeOverlayHighlightColor =
        remember(annotationUiState.highlights, activeHighlightId) {
            derivedStateOf {
                activeHighlightId?.let { id ->
                    annotationUiState.highlights.firstOrNull { it.id == id }?.color
                }
            }
        }
    val onColorSelected =
        remember(viewModel) {
            { color: String ->
                // S7: inline of the deleted onReadiumHighlightColorSelected delegate —
                // same session + annotation reads the delegate performed, live at call time.
                val session = viewModel.sessionUiState.value
                viewModel.interactionHolder.onReadiumHighlightColorSelected(
                    color = color,
                    selectedBookId = session.selectedBookId,
                    readiumSelectionLocator = session.readiumSelectionLocator,
                    selectedText = viewModel.annotationUiState.value.selectedText,
                    bookFormat = session.bookFormat,
                    currentPdfPage = session.currentPdfPage,
                    currentChapterIndex = session.currentChapterIndex,
                )
            }
        }
    val onCopy =
        remember(viewModel, context) {
            {
                // S7/reader-bug-3: read the live slice at call time — the
                // `annotationUiState` parameter is frozen to the composition
                // that created this lambda, so a selection arriving later left
                // it null and the clipboard got nothing.
                //
                // Read it BEFORE handing over to the holder: onCopySelectedText
                // dismisses the menu, and dismissing nulls `selectedText`. Read
                // after, the clipboard was always handed a null and stayed
                // empty while the snackbar still promised "Copied to clipboard"
                // (verified on the dev_clean AVD: the field's own Copy made
                // Paste appear, the reader's Copy did not).
                val text = viewModel.annotationUiState.value.selectedText
                viewModel.interactionHolder.onCopySelectedText()
                text?.let {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("highlight", it))
                }
                Unit
            }
        }
    val onDismiss = remember(viewModel) { { viewModel.interactionHolder.onDismissContextMenu() } }
    val onDelete =
        remember(viewModel) {
            {
                // S7/reader-bug-3: read the live slice at call time. Capturing
                // the parameter meant a highlight selected AFTER first render
                // never reached `onReadiumDeleteHighlight` and the delete
                // button silently did nothing.
                val currentHighlight =
                    (viewModel.annotationUiState.value.selectionState as? ReaderSelectionState.Existing)?.highlight
                currentHighlight?.let { viewModel.interactionHolder.onReadiumDeleteHighlight(it.id) }
                Unit
            }
        }
    val onAddTag = remember(viewModel) { { viewModel.interactionHolder.onShowTagInput() } }
    val onAnnotate =
        remember(viewModel) {
            {
                // S7: inline of the deleted onAnnotate delegate — same session reads,
                // live at call time.
                val session = viewModel.sessionUiState.value
                viewModel.interactionHolder.onAnnotate(
                    selectedBookId = session.selectedBookId,
                    bookFormat = session.bookFormat,
                    currentChapterIndex = session.currentChapterIndex,
                    currentPdfPage = session.currentPdfPage,
                    chapters = session.chapters,
                )
            }
        }
    val onShare =
        remember(viewModel) {
            {
                // S7/reader-bug-3: live read at call time (same stale-capture
                // defect as onCopy/onDelete).
                when (val sel = viewModel.annotationUiState.value.selectionState) {
                    is ReaderSelectionState.Existing -> viewModel.interactionHolder.onShareSelectedText(sel.highlight.textContent)
                    is ReaderSelectionState.New -> viewModel.interactionHolder.onShareSelectedText(sel.text)
                    ReaderSelectionState.None -> Unit
                }
            }
        }
    val onDictionary = remember(viewModel) { { viewModel.interactionHolder.onAddToDictionary() } }
    val onDefine = remember(viewModel) { { viewModel.onDefineSelection() } }
    val onTranslate = remember(viewModel) { { viewModel.onTranslateSelection() } }
    val onDismissTranslation = remember(viewModel) { { viewModel.interactionHolder.onDismissTranslationPanel() } }
    val onTranslationSourceChosen = remember(viewModel) { { language: String? -> viewModel.onTranslationSourceChosen(language) } }
    val onTranslationTargetChosen = remember(viewModel) { { language: String? -> viewModel.onTranslationTargetChosen(language) } }
    val onDismissDefinitionPanel = remember(viewModel) { ReaderDismissalWiring.dismissDefinitionPanel(viewModel) }
    val onDefinitionLanguageChosen = remember(viewModel) { { language: String? -> viewModel.onDefinitionLanguageChosen(language) } }
    // The ONLY path from a lookup result to `dictionary_words`: an explicit tap,
    // never the lookup itself (ODD invariant 3 — a lookup is read-only).
    val onAddDefinitionToDictionary = remember(viewModel) { { viewModel.interactionHolder.onAddToDictionary() } }
    val onShowColorPicker = remember(viewModel) { { viewModel.interactionHolder.onShowColorPickerPopover() } }
    val onDismissColorPicker = remember(viewModel) { { viewModel.interactionHolder.onDismissColorPickerPopover() } }
    val onTagTextChanged = remember(viewModel) { { text: String -> viewModel.interactionHolder.onTagTextChanged(text) } }
    val onSaveTag = remember(viewModel) { { viewModel.interactionHolder.onSaveTag(viewModel.annotationUiState.value.activeTagText) } }
    val onDismissTag = remember(viewModel) { { viewModel.interactionHolder.onDismissTagInput() } }
    val onDefTextChanged = remember(viewModel) { { text: String -> viewModel.interactionHolder.onDefinitionTextChanged(text) } }
    val onSaveDef = remember(viewModel) { { viewModel.interactionHolder.onSaveDefinition(viewModel.annotationUiState.value.activeDefinitionText) } }
    val onDismissDef = remember(viewModel) { ReaderDismissalWiring.dismissDefinitionInput(viewModel) }

    return ReaderSelectionCallbacks(
        onColorSelected = onColorSelected,
        onCopy = onCopy,
        onDismiss = onDismiss,
        onDelete = onDelete,
        onAddTag = onAddTag,
        onAnnotate = onAnnotate,
        onShare = onShare,
        onDictionary = onDictionary,
        onDefine = onDefine,
        onTranslate = onTranslate,
        onDismissTranslation = onDismissTranslation,
        onTranslationSourceChosen = onTranslationSourceChosen,
        onTranslationTargetChosen = onTranslationTargetChosen,
        onDismissDefinitionPanel = onDismissDefinitionPanel,
        onDefinitionLanguageChosen = onDefinitionLanguageChosen,
        onAddDefinitionToDictionary = onAddDefinitionToDictionary,
        onShowColorPicker = onShowColorPicker,
        onDismissColorPicker = onDismissColorPicker,
        onTagTextChanged = onTagTextChanged,
        onSaveTag = onSaveTag,
        onDismissTag = onDismissTag,
        onDefinitionTextChanged = onDefTextChanged,
        onSaveDefinition = onSaveDef,
        onDismissDefinitionInput = onDismissDef,
        activeOverlayHighlightColor = activeOverlayHighlightColor,
    )
}
