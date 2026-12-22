package com.nexo.presentation.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.dictionary.DictionaryImageCandidate
import com.nexo.presentation.viewmodel.IncompleteWizardState
import com.nexo.presentation.viewmodel.LookupStatus
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.atoms.NexoTextField
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

/**
 * Batch "Completar incompletas" ModalBottomSheet assistant that steps through words
 * missing a definition, auto-fetches Wiktionary definition, translation, and Wikimedia
 * thumbnail candidates, and lets the user save, skip, or finish.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DictionaryIncompleteSheet(
    wizard: IncompleteWizardState,
    onDefinitionChange: (String) -> Unit,
    onTranslationChange: (String) -> Unit,
    onIncludeTranslationToggle: (Boolean) -> Unit,
    onSelectImage: (DictionaryImageCandidate?) -> Unit,
    onSaveAndNext: () -> Unit,
    onSkip: () -> Unit,
    onFinish: () -> Unit,
) {
    val colors = nexoColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val total = wizard.queue.size

    ModalBottomSheet(
        onDismissRequest = { if (!wizard.isSaving) onFinish() },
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
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.dictionary_incomplete_sheet_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                    )
                    if (!wizard.isFinished && total > 0) {
                        Text(
                            text =
                                stringResource(
                                    R.string.dictionary_incomplete_progress,
                                    (wizard.currentIndex + 1).coerceAtMost(total),
                                    total,
                                ),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textSecondary,
                        )
                    }
                }
                IconButton(
                    onClick = onFinish,
                    enabled = !wizard.isSaving,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = NexoIcons.Close,
                        contentDescription = stringResource(R.string.dictionary_incomplete_finish),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            if (!wizard.isFinished && total > 0) {
                val progress = ((wizard.currentIndex + 1).toFloat() / total.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { progress },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    color = colors.primary,
                    trackColor = colors.surfaceVariant,
                )
                Spacer(modifier = Modifier.height(10.dp))
            }

            HorizontalDivider(color = colors.borderSubtle)

            if (wizard.isFinished) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = NexoIcons.Trophy,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = stringResource(R.string.dictionary_incomplete_done_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.dictionary_incomplete_done_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                    if (wizard.savedCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = stringResource(R.string.dictionary_incomplete_saved_summary, wizard.savedCount),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    NexoButton(
                        onClick = onFinish,
                        variant = NexoButtonVariant.FILLED,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = stringResource(R.string.dictionary_incomplete_finish),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            } else {
                val word = wizard.currentWord ?: return@Column

                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = word.word,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary,
                        )
                        val quote = word.quote?.trim().orEmpty()
                        if (quote.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.dictionary_detail_quote_format, quote),
                                style = MaterialTheme.typography.bodySmall,
                                fontStyle = FontStyle.Italic,
                                color = colors.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // Definition
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (wizard.defineStatus is LookupStatus.Loading) {
                            LookupLoadingRow(label = stringResource(R.string.dictionary_lookup_loading))
                        }
                        NexoTextField(
                            value = wizard.definitionDraft,
                            onValueChange = onDefinitionChange,
                            label = stringResource(R.string.dictionary_detail_description),
                            placeholder = stringResource(R.string.dictionary_add_definition_hint),
                            singleLine = false,
                            minLines = 3,
                            maxLines = 5,
                        )
                        when (val defStatus = wizard.defineStatus) {
                            is LookupStatus.Error -> {
                                Text(
                                    text = defStatus.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                )
                            }
                            is LookupStatus.Success -> {
                                Text(
                                    text = defStatus.data.attribution,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                )
                            }
                            else -> Unit
                        }
                    }

                    // Translation
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Checkbox(
                                checked = wizard.includeTranslation,
                                onCheckedChange = onIncludeTranslationToggle,
                            )
                            Text(
                                text = stringResource(R.string.dictionary_incomplete_include_translation),
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.textPrimary,
                            )
                        }
                        if (wizard.includeTranslation) {
                            if (wizard.translateStatus is LookupStatus.Loading) {
                                LookupLoadingRow(label = stringResource(R.string.dictionary_translate_loading))
                            }
                            NexoTextField(
                                value = wizard.translationDraft,
                                onValueChange = onTranslationChange,
                                placeholder = stringResource(R.string.dictionary_detail_translation_hint),
                                singleLine = true,
                            )
                        }
                    }

                    // Optional Image Picker
                    when (val imgStatus = wizard.imageStatus) {
                        LookupStatus.Idle -> Unit
                        LookupStatus.Loading -> {
                            LookupLoadingRow(label = stringResource(R.string.dictionary_image_search_loading))
                        }
                        is LookupStatus.Error -> Unit
                        is LookupStatus.Success -> {
                            if (imgStatus.data.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = stringResource(R.string.dictionary_incomplete_pick_image),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textSecondary,
                                    )
                                    WikimediaThumbnailGrid(
                                        candidates = imgStatus.data,
                                        selectedUrl = wizard.selectedImageUrl,
                                        enabled = !wizard.isSaving,
                                        onSelect = onSelectImage,
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = colors.borderSubtle)

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NexoButton(
                        onClick = onFinish,
                        variant = NexoButtonVariant.TEXT,
                        enabled = !wizard.isSaving,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Text(text = stringResource(R.string.dictionary_incomplete_finish))
                    }
                    NexoButton(
                        onClick = onSkip,
                        variant = NexoButtonVariant.OUTLINED,
                        enabled = !wizard.isSaving,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(text = stringResource(R.string.dictionary_incomplete_skip))
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    NexoButton(
                        onClick = onSaveAndNext,
                        variant = NexoButtonVariant.FILLED,
                        enabled = !wizard.isSaving,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        if (wizard.isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = stringResource(R.string.dictionary_incomplete_save_next),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}
