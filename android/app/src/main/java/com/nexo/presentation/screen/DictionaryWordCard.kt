package com.nexo.presentation.screen

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.model.DictionaryWord
import com.nexo.presentation.viewmodel.DefinitionLookupPreview
import com.nexo.presentation.viewmodel.LookupStatus
import com.nexo.presentation.viewmodel.TranslationLookupPreview
import com.nexo.presentation.viewmodel.WordQuickLookupState
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.molecules.NexoCardSurface
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val CardShape = RoundedCornerShape(NexoDimens.cardCornerRadius)
private val BadgeShape = RoundedCornerShape(6.dp)
private val PreviewShape = RoundedCornerShape(10.dp)
private val QuickActionShape = RoundedCornerShape(8.dp)
private val MetaIconSize = 14.dp
private val MenuIconSize = 20.dp

/**
 * Swipeable dictionary word card.
 *
 * Swiping end-to-start removes the word immediately and triggers the Undo snackbar via [onDelete].
 * The overflow menu exposes the same delete action (plus edit, define, and translate) for
 * non-swipe and TalkBack users. Incomplete words (no definition) also surface inline quick actions
 * for lookup & 1-tap save.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DictionaryWordCard(
    word: DictionaryWord,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    quickLookup: WordQuickLookupState? = null,
    canAutoDefine: Boolean = false,
    canAutoTranslate: Boolean = false,
    canSearchImages: Boolean = false,
    onSpeak: () -> Unit = {},
    onQuickDefine: () -> Unit = {},
    onQuickDefineWithLanguage: (String) -> Unit = {},
    onQuickTranslate: () -> Unit = {},
    onSearchImage: () -> Unit = {},
    onSaveQuickDefinition: () -> Unit = {},
    onSaveQuickTranslation: () -> Unit = {},
    onDismissQuickLookup: () -> Unit = {},
) {
    val dismissState =
        rememberSwipeToDismissBoxState(
            confirmValueChange = { value ->
                if (value == SwipeToDismissBoxValue.EndToStart) {
                    onDelete()
                    true
                } else {
                    false
                }
            },
        )

    // `rememberSwipeToDismissBoxState` uses `rememberSaveable` keyed under `word.id` in LazyColumn:
    // when Undo restores the item, snap it back to Settled so it doesn't stay swiped off-screen.
    LaunchedEffect(word.id) {
        if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) {
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            val isSwiping = dismissState.targetValue == SwipeToDismissBoxValue.EndToStart
            val bgColor by animateColorAsState(
                targetValue =
                    if (isSwiping) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        Color.Transparent
                    },
                label = "dictionarySwipeBg",
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .clip(CardShape)
                        .background(bgColor)
                        .padding(horizontal = NexoDimens.spacingMd),
                contentAlignment = Alignment.CenterEnd,
            ) {
                if (isSwiping || dismissState.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                    Icon(
                        imageVector = NexoIcons.Trash,
                        contentDescription = stringResource(R.string.dictionary_delete_confirm),
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(MenuIconSize),
                    )
                }
            }
        },
        content = {
            WordCardBody(
                word = word,
                onClick = onClick,
                onDelete = onDelete,
                quickLookup = quickLookup,
                canAutoDefine = canAutoDefine,
                canAutoTranslate = canAutoTranslate,
                canSearchImages = canSearchImages,
                onSpeak = onSpeak,
                onQuickDefine = onQuickDefine,
                onQuickDefineWithLanguage = onQuickDefineWithLanguage,
                onQuickTranslate = onQuickTranslate,
                onSearchImage = onSearchImage,
                onSaveQuickDefinition = onSaveQuickDefinition,
                onSaveQuickTranslation = onSaveQuickTranslation,
                onDismissQuickLookup = onDismissQuickLookup,
            )
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordCardBody(
    word: DictionaryWord,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    quickLookup: WordQuickLookupState?,
    canAutoDefine: Boolean,
    canAutoTranslate: Boolean,
    canSearchImages: Boolean,
    onSpeak: () -> Unit,
    onQuickDefine: () -> Unit,
    onQuickDefineWithLanguage: (String) -> Unit,
    onQuickTranslate: () -> Unit,
    onSearchImage: () -> Unit,
    onSaveQuickDefinition: () -> Unit,
    onSaveQuickTranslation: () -> Unit,
    onDismissQuickLookup: () -> Unit,
) {
    val colors = nexoColors
    var menuExpanded by remember { mutableStateOf(false) }

    NexoCardSurface(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick),
        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(end = 4.dp),
            ) {
                WordHeadlineRow(word = word)

                val translationText = word.translation?.trim().orEmpty()
                if (translationText.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = NexoIcons.Translate,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(MetaIconSize),
                        )
                        Text(
                            text = translationText,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Local val: `word.definition` lives in :core:model across a module boundary.
                val definitionText = word.definition
                if (!definitionText.isNullOrBlank()) {
                    Text(
                        text = definitionText.trim(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Surface(
                        shape = BadgeShape,
                        color = colors.surfaceVariant,
                    ) {
                        Text(
                            text = stringResource(R.string.dictionary_no_definition_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }

                    if (canAutoDefine || canAutoTranslate || canSearchImages) {
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (canAutoDefine) {
                                CompactLookupAction(
                                    label = stringResource(R.string.dictionary_action_lookup_definition),
                                    icon = NexoIcons.BookSearch,
                                    isLoading = quickLookup?.definitionState is LookupStatus.Loading,
                                    onClick = onQuickDefine,
                                )
                            }
                            if (canAutoTranslate) {
                                CompactLookupAction(
                                    label = stringResource(R.string.dictionary_action_translate),
                                    icon = NexoIcons.Translate,
                                    isLoading = quickLookup?.translationState is LookupStatus.Loading,
                                    onClick = onQuickTranslate,
                                )
                            }
                            if (canSearchImages) {
                                CompactLookupAction(
                                    label = stringResource(R.string.dictionary_action_search_image),
                                    icon = Icons.Rounded.Image,
                                    isLoading = false,
                                    onClick = onSearchImage,
                                )
                            }
                        }
                    }
                }

                val imageUrl = word.imageUrl?.trim().orEmpty()
                if (imageUrl.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    WordMnemonicImage(
                        wordText = word.word,
                        imageUrl = imageUrl,
                        imageAttribution = word.imageAttribution,
                        imageHeight = 132.dp,
                    )
                }

                if (quickLookup != null &&
                    (quickLookup.definitionState !is LookupStatus.Idle || quickLookup.translationState !is LookupStatus.Idle)
                ) {
                    Spacer(modifier = Modifier.height(10.dp))
                    QuickLookupPreviewBlock(
                        quickLookup = quickLookup,
                        onSaveDefinition = onSaveQuickDefinition,
                        onSaveTranslation = onSaveQuickTranslation,
                        onChangeDefinitionLanguage = onQuickDefineWithLanguage,
                        onDismiss = onDismissQuickLookup,
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                WordMetadataRow(word = word)
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onSpeak,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = stringResource(R.string.dictionary_tts_listen),
                        tint = colors.primary,
                        modifier = Modifier.size(MenuIconSize),
                    )
                }
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = NexoIcons.MoreVert,
                            contentDescription = stringResource(R.string.dictionary_word_options),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(MenuIconSize),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.dictionary_menu_edit)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = NexoIcons.Pencil,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onClick()
                            },
                        )
                        if (canAutoDefine) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dictionary_action_lookup_definition)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = NexoIcons.BookSearch,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onQuickDefine()
                                },
                            )
                        }
                        if (canAutoTranslate) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dictionary_action_translate)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = NexoIcons.Translate,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onQuickTranslate()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.dictionary_action_search_image)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Image,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onSearchImage()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(R.string.dictionary_delete_confirm),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = NexoIcons.Trash,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CompactLookupAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isLoading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Surface(
        shape = QuickActionShape,
        color = colors.surfaceVariant,
        modifier = modifier.clip(QuickActionShape).clickable(enabled = !isLoading, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 1.8.dp,
                    color = colors.primary,
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = colors.primary,
            )
        }
    }
}

@Composable
internal fun QuickLookupPreviewBlock(
    quickLookup: WordQuickLookupState,
    onSaveDefinition: () -> Unit,
    onSaveTranslation: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onChangeDefinitionLanguage: ((String) -> Unit)? = null,
) {
    val colors = nexoColors
    Surface(
        shape = PreviewShape,
        color = colors.surfaceVariant.copy(alpha = 0.65f),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (val defState = quickLookup.definitionState) {
                LookupStatus.Idle -> Unit
                LookupStatus.Loading -> {
                    LookupLoadingRow(label = stringResource(R.string.dictionary_lookup_loading))
                }
                is LookupStatus.Error -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = defState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        if (onChangeDefinitionLanguage != null) {
                            Spacer(modifier = Modifier.width(8.dp))
                            DefinitionLanguageChipSelector(
                                selectedLanguage = quickLookup.definitionLanguage,
                                onSelectLanguage = onChangeDefinitionLanguage,
                            )
                        }
                    }
                }
                is LookupStatus.Success -> {
                    DefinitionPreviewContent(
                        preview = defState.data,
                        isSaving = quickLookup.isSaving,
                        onSave = onSaveDefinition,
                        onChangeLanguage = onChangeDefinitionLanguage,
                    )
                }
            }

            if (quickLookup.definitionState !is LookupStatus.Idle && quickLookup.translationState !is LookupStatus.Idle) {
                HorizontalDivider(color = colors.borderSubtle)
            }

            when (val trState = quickLookup.translationState) {
                LookupStatus.Idle -> Unit
                LookupStatus.Loading -> {
                    LookupLoadingRow(label = stringResource(R.string.dictionary_translate_loading))
                }
                is LookupStatus.Error -> {
                    Text(
                        text = trState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                is LookupStatus.Success -> {
                    TranslationPreviewContent(
                        preview = trState.data,
                        isSaving = quickLookup.isSaving,
                        onSave = onSaveTranslation,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !quickLookup.isSaving,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.dictionary_action_dismiss_preview),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LookupLoadingRow(label: String) {
    val colors = nexoColors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = colors.primary,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
        )
    }
}

private val DEFINITION_LANGUAGE_OPTIONS = listOf("es", "en", "fr", "de", "pt", "it")

@Composable
internal fun DefinitionLanguageChipSelector(
    selectedLanguage: String?,
    onSelectLanguage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    var expanded by remember { mutableStateOf(false) }
    val displayCode = (selectedLanguage?.trim()?.takeIf { it.isNotEmpty() } ?: "es").uppercase(Locale.ROOT)

    Box(modifier = modifier) {
        Surface(
            shape = BadgeShape,
            color = colors.surface,
            modifier = Modifier.clip(BadgeShape).clickable { expanded = true },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = displayCode,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                )
                Icon(
                    imageVector = NexoIcons.ChevronDown,
                    contentDescription = stringResource(R.string.dictionary_definition_language_label),
                    tint = colors.primary,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DEFINITION_LANGUAGE_OPTIONS.forEach { code ->
                DropdownMenuItem(
                    text = { Text(code.uppercase(Locale.ROOT)) },
                    onClick = {
                        expanded = false
                        onSelectLanguage(code)
                    },
                )
            }
        }
    }
}

@Composable
internal fun DefinitionPreviewContent(
    preview: DefinitionLookupPreview,
    isSaving: Boolean,
    onSave: () -> Unit,
    onChangeLanguage: ((String) -> Unit)? = null,
) {
    val colors = nexoColors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                preview.partOfSpeech?.let { pos ->
                    Surface(
                        shape = BadgeShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = pos,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            if (onChangeLanguage != null) {
                DefinitionLanguageChipSelector(
                    selectedLanguage = preview.wordLanguage,
                    onSelectLanguage = onChangeLanguage,
                )
            }
        }
        preview.matchedWord?.let { baseForm ->
            Text(
                text = stringResource(R.string.dictionary_definition_base_form, baseForm),
                style = MaterialTheme.typography.labelSmall,
                fontStyle = FontStyle.Italic,
                color = colors.primary,
            )
        }
        Text(
            text = preview.definition,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textPrimary,
        )
        if (preview.isTranslatedGloss) {
            Text(
                text = stringResource(R.string.definition_translated_mark),
                style = MaterialTheme.typography.labelSmall,
                fontStyle = FontStyle.Italic,
                color = colors.textSecondary,
            )
        }
        Text(
            text = preview.attribution,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary,
        )
        NexoButton(
            onClick = onSave,
            variant = NexoButtonVariant.TONAL,
            enabled = !isSaving,
            shape = QuickActionShape,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Icon(
                imageVector = NexoIcons.Check,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.dictionary_action_save_inline),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
internal fun TranslationPreviewContent(
    preview: TranslationLookupPreview,
    isSaving: Boolean,
    onSave: () -> Unit,
) {
    val colors = nexoColors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text =
                stringResource(
                    R.string.dictionary_translate_pair_format,
                    preview.sourceLanguage.uppercase(Locale.ROOT),
                    preview.targetLanguage.uppercase(Locale.ROOT),
                ),
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary,
        )
        Text(
            text = preview.translation,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colors.textPrimary,
        )
        NexoButton(
            onClick = onSave,
            variant = NexoButtonVariant.TONAL,
            enabled = !isSaving,
            shape = QuickActionShape,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Icon(
                imageVector = NexoIcons.Check,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.dictionary_action_save_inline),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordHeadlineRow(word: DictionaryWord) {
    val colors = nexoColors
    val partOfSpeech = word.partOfSpeech?.trim().orEmpty()
    val phonetic = word.phonetic?.trim().orEmpty()

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = word.word,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (partOfSpeech.isNotEmpty()) {
            Surface(
                shape = BadgeShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    text = partOfSpeech,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        if (phonetic.isNotEmpty()) {
            Text(
                text = formatPhonetic(phonetic),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WordMetadataRow(word: DictionaryWord) {
    val colors = nexoColors
    val bookTitle = word.sourceBookTitle?.trim().orEmpty()
    val formattedDate = remember(word.addedAtEpochMillis) { formatWordDate(word.addedAtEpochMillis) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (bookTitle.isNotEmpty()) {
            Icon(
                imageVector = NexoIcons.Book,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(MetaIconSize),
            )
            Text(
                text = bookTitle,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                text = "·",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )
        }
        Text(
            text = formattedDate,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary,
            maxLines = 1,
        )
    }
}

internal fun formatPhonetic(raw: String): String {
    val trimmed = raw.trim()
    return if (trimmed.startsWith("/") && trimmed.endsWith("/") && trimmed.length > 1) {
        trimmed
    } else {
        "/$trimmed/"
    }
}

private fun formatWordDate(epochMillis: Long): String {
    val sdf = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
    return sdf.format(Date(epochMillis))
}
