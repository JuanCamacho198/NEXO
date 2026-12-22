package com.nexo.presentation.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.model.DictionaryWord
import com.nexo.presentation.viewmodel.DictionaryUiState
import com.nexo.presentation.viewmodel.LookupStatus
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.atoms.NexoDialog
import com.nexo.ui.components.atoms.NexoDialogVariant
import com.nexo.ui.components.atoms.NexoTextField
import com.nexo.ui.components.molecules.NexoCardSurface
import com.nexo.ui.components.molecules.NexoChip
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors
import java.util.Locale

private const val QUOTE_COLLAPSE_THRESHOLD_CHARS = 220
private const val QUOTE_COLLAPSED_MAX_LINES = 4
private val ActionButtonShape = RoundedCornerShape(12.dp)
private val ActionButtonHeight = 48.dp
private val LanguagePillShape = RoundedCornerShape(8.dp)
private val EDITOR_LANGUAGE_CODES = listOf("en", "es", "fr", "pt", "de", "it")

/**
 * Full-height Material 3 bottom sheet for editing a saved dictionary entry.
 *
 * Keeps the header and action bar pinned while the form scrolls, respects `imePadding()` so the
 * keyboard never hides the active field, offers quick-select chips for part of speech while
 * preserving free-text input, supports Auto-Define & Auto-Translate lookups, and guards unsaved
 * edits with a discard confirmation dialog.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun EditWordBottomSheet(
    word: DictionaryWord,
    uiState: DictionaryUiState,
    onPartOfSpeechChange: (String) -> Unit,
    onPartOfSpeechPresetToggle: (String) -> Unit,
    onPhoneticChange: (String) -> Unit,
    onDefinitionChange: (String) -> Unit,
    onTranslationChange: (String) -> Unit,
    onExampleChange: (String) -> Unit,
    onAutoDefine: () -> Unit,
    onAutoTranslate: () -> Unit,
    onTranslateLanguagesChange: (source: String, target: String) -> Unit,
    onSearchImage: () -> Unit = {},
    onRemoveImage: () -> Unit = {},
    onSave: () -> Unit,
    onRequestClose: () -> Unit,
    onKeepEditing: () -> Unit,
    onConfirmDiscard: () -> Unit,
) {
    val colors = nexoColors
    val hasChangesState = rememberUpdatedState(uiState.hasEditChanges)
    val isSavingState = rememberUpdatedState(uiState.isSaving)
    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { target ->
                if (target == SheetValue.Hidden && isSavingState.value) {
                    false
                } else if (target == SheetValue.Hidden && hasChangesState.value) {
                    onRequestClose()
                    false
                } else {
                    true
                }
            },
        )

    ModalBottomSheet(
        onDismissRequest = { if (!isSavingState.value) onRequestClose() },
        sheetState = sheetState,
        containerColor = colors.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding(),
        ) {
            SheetHeader(
                title = word.word,
                partOfSpeech = uiState.editPartOfSpeechText,
                phonetic = uiState.editPhoneticText,
                closeEnabled = !uiState.isSaving,
                onClose = onRequestClose,
            )

            HorizontalDivider(color = colors.borderSubtle)

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                PartOfSpeechSection(
                    value = uiState.editPartOfSpeechText,
                    onValueChange = onPartOfSpeechChange,
                    onPresetToggle = onPartOfSpeechPresetToggle,
                )

                NexoTextField(
                    value = uiState.editPhoneticText,
                    onValueChange = onPhoneticChange,
                    label = stringResource(R.string.dictionary_detail_phonetic),
                    placeholder = stringResource(R.string.dictionary_detail_phonetic_hint),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )

                EditorDefinitionSection(
                    value = uiState.editDefinitionText,
                    onValueChange = onDefinitionChange,
                    canAutoDefine = uiState.canAutoDefine,
                    defineState = uiState.editorDefineState,
                    onAutoDefine = onAutoDefine,
                )

                EditorTranslationSection(
                    value = uiState.editTranslationText,
                    onValueChange = onTranslationChange,
                    canAutoTranslate = uiState.canAutoTranslate,
                    translateState = uiState.editorTranslateState,
                    sourceLanguage = uiState.editorTranslateSource,
                    targetLanguage = uiState.editorTranslateTarget,
                    onLanguagesChange = onTranslateLanguagesChange,
                    onAutoTranslate = onAutoTranslate,
                )

                NexoTextField(
                    value = uiState.editExampleText,
                    onValueChange = onExampleChange,
                    label = stringResource(R.string.dictionary_detail_example),
                    placeholder = stringResource(R.string.dictionary_detail_example_hint),
                    singleLine = false,
                    minLines = 2,
                    maxLines = 5,
                )

                EditorImageSection(
                    word = word,
                    onSearchImage = onSearchImage,
                    onRemoveImage = onRemoveImage,
                )

                if (word.hasEvidence()) {
                    BookReferenceCard(word = word)
                }
            }

            SheetActionBar(
                confirmLabel = stringResource(R.string.dictionary_edit_confirm),
                confirmEnabled = uiState.hasEditChanges && !uiState.isSaving,
                isSaving = uiState.isSaving,
                onCancel = onRequestClose,
                onConfirm = onSave,
            )
        }
    }

    if (uiState.showDiscardConfirm) {
        DiscardChangesDialog(
            onConfirmDiscard = onConfirmDiscard,
            onKeepEditing = onKeepEditing,
        )
    }
}

@Composable
private fun EditorImageSection(
    word: DictionaryWord,
    onSearchImage: () -> Unit,
    onRemoveImage: () -> Unit,
) {
    val colors = nexoColors
    val imageUrl = word.imageUrl?.trim().orEmpty()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.dictionary_image_section_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textSecondary,
            )
            CompactLookupAction(
                label = stringResource(R.string.dictionary_action_search_image),
                icon = Icons.Rounded.Image,
                isLoading = false,
                onClick = onSearchImage,
            )
        }
        if (imageUrl.isNotEmpty()) {
            WordMnemonicImage(
                wordText = word.word,
                imageUrl = imageUrl,
                imageAttribution = word.imageAttribution,
                imageHeight = 148.dp,
            )
            TextButton(
                onClick = onRemoveImage,
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
            ) {
                Icon(
                    imageVector = NexoIcons.Trash,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.dictionary_image_remove),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun EditorDefinitionSection(
    value: String,
    onValueChange: (String) -> Unit,
    canAutoDefine: Boolean,
    defineState: LookupStatus<com.nexo.presentation.viewmodel.DefinitionLookupPreview>,
    onAutoDefine: () -> Unit,
) {
    val colors = nexoColors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.dictionary_detail_description),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textSecondary,
            )
            if (canAutoDefine) {
                CompactLookupAction(
                    label = stringResource(R.string.dictionary_action_autocomplete),
                    icon = NexoIcons.BookSearch,
                    isLoading = defineState is LookupStatus.Loading,
                    onClick = onAutoDefine,
                )
            }
        }

        NexoTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = stringResource(R.string.dictionary_add_definition_hint),
            singleLine = false,
            minLines = 3,
            maxLines = 6,
        )

        when (defineState) {
            is LookupStatus.Error -> {
                Text(
                    text = defineState.message,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            is LookupStatus.Success -> {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    defineState.data.matchedWord?.let { baseForm ->
                        Text(
                            text = stringResource(R.string.dictionary_definition_base_form, baseForm),
                            style = MaterialTheme.typography.labelSmall,
                            fontStyle = FontStyle.Italic,
                            color = colors.primary,
                        )
                    }
                    if (defineState.data.isTranslatedGloss) {
                        Text(
                            text = stringResource(R.string.definition_translated_mark),
                            style = MaterialTheme.typography.labelSmall,
                            fontStyle = FontStyle.Italic,
                            color = colors.textSecondary,
                        )
                    }
                    Text(
                        text = defineState.data.attribution,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                    )
                }
            }
            else -> Unit
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorTranslationSection(
    value: String,
    onValueChange: (String) -> Unit,
    canAutoTranslate: Boolean,
    translateState: LookupStatus<com.nexo.presentation.viewmodel.TranslationLookupPreview>,
    sourceLanguage: String,
    targetLanguage: String,
    onLanguagesChange: (source: String, target: String) -> Unit,
    onAutoTranslate: () -> Unit,
) {
    val colors = nexoColors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.dictionary_detail_translation),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textSecondary,
            )
            if (canAutoTranslate) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CompactLanguageDropdown(
                        selectedCode = sourceLanguage,
                        onSelect = { onLanguagesChange(it, targetLanguage) },
                    )
                    Text(
                        text = "→",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                    )
                    CompactLanguageDropdown(
                        selectedCode = targetLanguage,
                        onSelect = { onLanguagesChange(sourceLanguage, it) },
                    )
                    CompactLookupAction(
                        label = stringResource(R.string.dictionary_action_translate),
                        icon = NexoIcons.Translate,
                        isLoading = translateState is LookupStatus.Loading,
                        onClick = onAutoTranslate,
                    )
                }
            }
        }

        NexoTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = stringResource(R.string.dictionary_detail_translation_hint),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )

        if (translateState is LookupStatus.Error) {
            Text(
                text = translateState.message,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun CompactLanguageDropdown(
    selectedCode: String,
    onSelect: (String) -> Unit,
) {
    val locales = LocalConfiguration.current.locales
    val currentLocale = locales[0]
    val colors = nexoColors
    var expanded by remember { mutableStateOf(false) }

    Box {
        Surface(
            shape = LanguagePillShape,
            color = colors.surfaceVariant,
            modifier = Modifier.clip(LanguagePillShape).clickable { expanded = true },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = selectedCode.uppercase(Locale.ROOT),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Icon(
                    imageVector = NexoIcons.ChevronDown,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            EDITOR_LANGUAGE_CODES.forEach { code ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text =
                                stringResource(
                                    R.string.dictionary_editor_language_option,
                                    code.uppercase(Locale.ROOT),
                                    Locale(code)
                                        .getDisplayLanguage(currentLocale)
                                        .replaceFirstChar { it.titlecase(currentLocale) },
                                ),
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(code)
                    },
                )
            }
        }
    }
}

/**
 * Material 3 bottom sheet for manually adding a new word and optional definition.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddWordBottomSheet(
    wordText: String,
    definitionText: String,
    isSaving: Boolean,
    onWordChange: (String) -> Unit,
    onDefinitionChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    var showDiscardConfirm by remember { mutableStateOf(false) }
    val hasDraftState = rememberUpdatedState(wordText.isNotBlank() || definitionText.isNotBlank())
    val isSavingState = rememberUpdatedState(isSaving)
    val requestClose = {
        if (!isSavingState.value) {
            if (hasDraftState.value) {
                showDiscardConfirm = true
            } else {
                onDismiss()
            }
        }
    }

    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { target ->
                if (target == SheetValue.Hidden && isSavingState.value) {
                    false
                } else if (target == SheetValue.Hidden && hasDraftState.value) {
                    showDiscardConfirm = true
                    false
                } else {
                    true
                }
            },
        )

    ModalBottomSheet(
        onDismissRequest = requestClose,
        sheetState = sheetState,
        containerColor = colors.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding(),
        ) {
            SheetHeader(
                title = stringResource(R.string.dictionary_add_word),
                partOfSpeech = "",
                phonetic = "",
                closeEnabled = !isSaving,
                onClose = requestClose,
            )

            HorizontalDivider(color = colors.borderSubtle)

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                NexoTextField(
                    value = wordText,
                    onValueChange = onWordChange,
                    label = stringResource(R.string.dictionary_add_word_label),
                    placeholder = stringResource(R.string.dictionary_add_word_hint),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )

                NexoTextField(
                    value = definitionText,
                    onValueChange = onDefinitionChange,
                    label = stringResource(R.string.dictionary_detail_description),
                    placeholder = stringResource(R.string.dictionary_add_definition_hint),
                    singleLine = false,
                    minLines = 3,
                    maxLines = 6,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions =
                        KeyboardActions(
                            onDone = {
                                if (wordText.isNotBlank() && !isSaving) onConfirm()
                            },
                        ),
                )
            }

            SheetActionBar(
                confirmLabel = stringResource(R.string.dictionary_add_confirm),
                confirmEnabled = wordText.isNotBlank() && !isSaving,
                isSaving = isSaving,
                onCancel = requestClose,
                onConfirm = onConfirm,
            )
        }
    }

    if (showDiscardConfirm) {
        DiscardChangesDialog(
            onConfirmDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirm = false },
        )
    }
}

@Composable
private fun SheetHeader(
    title: String,
    partOfSpeech: String,
    phonetic: String,
    closeEnabled: Boolean,
    onClose: () -> Unit,
) {
    val colors = nexoColors
    val badge = partOfSpeech.trim()
    val pronunciation = phonetic.trim()

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (badge.isNotEmpty() || pronunciation.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (badge.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (pronunciation.isNotEmpty()) {
                        Text(
                            text = formatPhonetic(pronunciation),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        }
        IconButton(
            onClick = onClose,
            enabled = closeEnabled,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = NexoIcons.Close,
                contentDescription = stringResource(R.string.dictionary_close_editor),
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartOfSpeechSection(
    value: String,
    onValueChange: (String) -> Unit,
    onPresetToggle: (String) -> Unit,
) {
    val colors = nexoColors
    val presets =
        listOf(
            stringResource(R.string.dictionary_pos_noun),
            stringResource(R.string.dictionary_pos_verb),
            stringResource(R.string.dictionary_pos_adjective),
            stringResource(R.string.dictionary_pos_adverb),
            stringResource(R.string.dictionary_pos_expression),
        )

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.dictionary_detail_part_of_speech),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = colors.textSecondary,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            presets.forEach { preset ->
                val isSelected = value.trim().equals(preset, ignoreCase = true)
                NexoChip(
                    label = preset,
                    selected = isSelected,
                    onClick = { onPresetToggle(preset) },
                    modifier = Modifier.semantics { selected = isSelected },
                    containerColor = if (isSelected) colors.primary else colors.surfaceVariant,
                    labelColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else colors.textPrimary,
                )
            }
        }
        NexoTextField(
            value = value,
            onValueChange = onValueChange,
            label = stringResource(R.string.dictionary_detail_part_of_speech),
            placeholder = stringResource(R.string.dictionary_detail_part_of_speech_hint),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
    }
}

@Composable
private fun SheetActionBar(
    confirmLabel: String,
    confirmEnabled: Boolean,
    isSaving: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = nexoColors
    HorizontalDivider(color = colors.borderSubtle)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NexoButton(
            onClick = onCancel,
            variant = NexoButtonVariant.TEXT,
            enabled = !isSaving,
            modifier = Modifier.height(ActionButtonHeight),
        ) {
            Text(text = stringResource(R.string.reader_cancel))
        }
        Spacer(modifier = Modifier.weight(1f))
        NexoButton(
            onClick = onConfirm,
            variant = NexoButtonVariant.FILLED,
            enabled = confirmEnabled,
            shape = ActionButtonShape,
            modifier = Modifier.height(ActionButtonHeight),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
        ) {
            if (isSaving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = confirmLabel,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * Read-only book reference and quote captured from the reader; exposes no control that edits or
 * clears the evidence. Long quotes expand cleanly rather than clipping mid-line.
 */
@Composable
private fun BookReferenceCard(word: DictionaryWord) {
    val colors = nexoColors
    val quote = word.quote?.trim().orEmpty()
    val isLongQuote = quote.length > QUOTE_COLLAPSE_THRESHOLD_CHARS
    var quoteExpanded by remember(word.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.dictionary_detail_book_reference),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = colors.textSecondary,
        )
        NexoCardSurface(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(14.dp),
        ) {
            word.sourceBookTitle?.takeIf { it.isNotBlank() }?.let { title ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = NexoIcons.Book,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = title.trim(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                    )
                }
            }
            bookAttribution(word)?.let { attribution ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = attribution,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary,
                )
            }
            if (quote.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.dictionary_detail_quote_format, quote),
                    style = MaterialTheme.typography.bodyMedium,
                    fontStyle = FontStyle.Italic,
                    color = colors.textPrimary,
                    maxLines = if (isLongQuote && !quoteExpanded) QUOTE_COLLAPSED_MAX_LINES else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isLongQuote) {
                    TextButton(
                        onClick = { quoteExpanded = !quoteExpanded },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text =
                                stringResource(
                                    if (quoteExpanded) {
                                        R.string.dictionary_detail_quote_show_less
                                    } else {
                                        R.string.dictionary_detail_quote_show_more
                                    },
                                ),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscardChangesDialog(
    onConfirmDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
) {
    NexoDialog(
        title = stringResource(R.string.dictionary_discard_title),
        body = stringResource(R.string.dictionary_discard_body),
        confirmText = stringResource(R.string.dictionary_discard_confirm),
        dismissText = stringResource(R.string.dictionary_keep_editing),
        onConfirm = onConfirmDiscard,
        onDismiss = onKeepEditing,
        icon = NexoIcons.Pencil,
        variant = NexoDialogVariant.DESTRUCTIVE,
    )
}

@Composable
private fun bookAttribution(word: DictionaryWord): String? {
    val author = word.sourceBookAuthor?.trim()?.takeUnless { isUnknownAuthor(it) }
    val chapter = word.sourceChapter?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        author != null && chapter != null ->
            "$author · ${stringResource(R.string.dictionary_detail_chapter, chapter)}"
        author != null -> author
        chapter != null -> stringResource(R.string.dictionary_detail_chapter, chapter)
        else -> null
    }
}

internal fun isUnknownAuthor(raw: String): Boolean {
    val normalized = raw.trim().lowercase()
    return normalized.isEmpty() || normalized in UNKNOWN_AUTHOR_SENTINELS
}

private val UNKNOWN_AUTHOR_SENTINELS =
    setOf("unknown", "unknown author", "desconocido", "autor desconocido", "n/a")

internal fun DictionaryWord.hasEvidence(): Boolean =
    !quote.isNullOrBlank() ||
        !sourceBookTitle.isNullOrBlank() ||
        (!sourceBookAuthor.isNullOrBlank() && !isUnknownAuthor(sourceBookAuthor.orEmpty())) ||
        !sourceChapter.isNullOrBlank()
