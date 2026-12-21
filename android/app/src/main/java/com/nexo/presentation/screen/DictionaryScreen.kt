package com.nexo.presentation.screen

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.R
import com.nexo.domain.dictionary.VocabularyMastery
import com.nexo.domain.event.UiEvent
import com.nexo.presentation.viewmodel.DictionarySectionKey
import com.nexo.presentation.viewmodel.DictionarySort
import com.nexo.presentation.viewmodel.DictionaryUiState
import com.nexo.presentation.viewmodel.DictionaryViewModel
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.atoms.NexoEmptyState
import com.nexo.ui.components.atoms.NexoSnackbar
import com.nexo.ui.components.atoms.NexoTextField
import com.nexo.ui.components.molecules.NexoCardSurface
import com.nexo.ui.components.molecules.NexoChip
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val SearchFieldShape = RoundedCornerShape(24.dp)
private val FabBottomClearance = 96.dp
private const val FAB_COLLAPSE_OFFSET_PX = 24

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DictionaryScreen(
    viewModel: DictionaryViewModel,
    onNavigateBack: () -> Unit,
    onStartReview: (includeAll: Boolean) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = nexoColors
    val snackbarHostState = remember { SnackbarHostState() }
    val speaker = rememberDictionarySpeechSpeaker()
    val listState = rememberLazyListState()
    val fabExpanded by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 &&
                listState.firstVisibleItemScrollOffset < FAB_COLLAPSE_OFFSET_PX
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.uiEvent.collect { event ->
            if (event is UiEvent.ShowSnackbar) {
                snackbarHostState.showSnackbar(event.message)
            }
        }
    }

    val pendingDeletion = uiState.pendingDeletion
    val deletedMessage =
        pendingDeletion?.let { stringResource(R.string.dictionary_snackbar_deleted, it.word) }
    val undoLabel = stringResource(R.string.dictionary_snackbar_undo)
    LaunchedEffect(pendingDeletion?.id) {
        if (pendingDeletion != null && deletedMessage != null) {
            val wordId = pendingDeletion.id
            val result =
                snackbarHostState.showSnackbar(
                    message = deletedMessage,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Long,
                )
            if (result == SnackbarResult.ActionPerformed) {
                viewModel.onUndoDelete()
            } else {
                viewModel.onCommitPendingDeletion(wordId)
            }
        }
    }

    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    DisposableEffect(Unit) {
        onDispose {
            // Preserve the Undo window across rotation / theme configuration changes.
            if (activity?.isChangingConfigurations != true) {
                viewModel.onCommitPendingDeletion()
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            DictionaryTopBar(onNavigateBack = onNavigateBack)
        },
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                NexoSnackbar(
                    snackbarData = data,
                    dismissContentDescription = stringResource(R.string.action_dismiss_snackbar),
                )
            }
        },
        floatingActionButton = {
            if (uiState.totalWordCount > 0) {
                ExtendedFloatingActionButton(
                    onClick = { viewModel.onShowAddDialog() },
                    expanded = fabExpanded,
                    containerColor = colors.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    icon = {
                        Icon(
                            imageVector = NexoIcons.Add,
                            contentDescription =
                                if (fabExpanded) null else stringResource(R.string.dictionary_add_word),
                        )
                    },
                    text = {
                        Text(
                            text = stringResource(R.string.dictionary_add_word),
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                )
            }
        },
    ) { innerPadding ->
        DictionaryBody(
            uiState = uiState,
            listState = listState,
            viewModel = viewModel,
            onSpeakWord = { text -> speaker.speak(text) },
            onStartReview = onStartReview,
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 20.dp),
        )
    }

    if (uiState.showAddDialog) {
        AddWordBottomSheet(
            wordText = uiState.addWordText,
            definitionText = uiState.addDefinitionText,
            isSaving = uiState.isSaving,
            onWordChange = viewModel::onAddWordTextChanged,
            onDefinitionChange = viewModel::onAddDefinitionTextChanged,
            onConfirm = viewModel::onAddWordConfirm,
            onDismiss = viewModel::onDismissAddDialog,
        )
    }

    uiState.selectedWord?.let { word ->
        EditWordBottomSheet(
            word = word,
            uiState = uiState,
            onPartOfSpeechChange = viewModel::onEditPartOfSpeechTextChanged,
            onPartOfSpeechPresetToggle = viewModel::onPartOfSpeechPresetToggled,
            onPhoneticChange = viewModel::onEditPhoneticTextChanged,
            onDefinitionChange = viewModel::onEditDefinitionTextChanged,
            onTranslationChange = viewModel::onEditTranslationTextChanged,
            onExampleChange = viewModel::onEditExampleTextChanged,
            onAutoDefine = viewModel::onAutoDefineInEditor,
            onAutoTranslate = viewModel::onAutoTranslateInEditor,
            onTranslateLanguagesChange = viewModel::onEditorTranslateLanguagesChanged,
            onSearchImage = { viewModel.onOpenImagePicker(word) },
            onRemoveImage = { viewModel.onRemoveImage(word) },
            onSave = viewModel::onEditDefinitionConfirm,
            onRequestClose = viewModel::onRequestCloseEditor,
            onKeepEditing = viewModel::onKeepEditing,
            onConfirmDiscard = viewModel::onDismissEditDialog,
        )
    }

    uiState.imagePicker?.let { picker ->
        DictionaryImagePickerSheet(
            pickerState = picker,
            onSelectCandidate = viewModel::onSelectImageCandidate,
            onCustomUrlChange = viewModel::onCustomImageUrlChanged,
            onApplyCustomUrl = viewModel::onApplyCustomImageUrl,
            onRemoveImage = { viewModel.onRemoveImage(picker.word) },
            onDismiss = viewModel::onDismissImagePicker,
        )
    }

    uiState.incompleteWizard?.let { wizard ->
        DictionaryIncompleteSheet(
            wizard = wizard,
            onDefinitionChange = viewModel::onIncompleteDefinitionChanged,
            onTranslationChange = viewModel::onIncompleteTranslationChanged,
            onIncludeTranslationToggle = viewModel::onIncompleteIncludeTranslationToggled,
            onSelectImage = viewModel::onIncompleteSelectImage,
            onSaveAndNext = viewModel::onIncompleteSaveAndNext,
            onSkip = viewModel::onIncompleteSkip,
            onFinish = viewModel::onDismissIncompleteWizard,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DictionaryTopBar(onNavigateBack: () -> Unit) {
    val colors = nexoColors
    val backLabel = stringResource(R.string.nav_back)

    TopAppBar(
        title = {
            Text(
                text = stringResource(R.string.dictionary_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .clickable(onClickLabel = backLabel, onClick = onNavigateBack),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(colors.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = NexoIcons.ArrowBack,
                        contentDescription = backLabel,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
        colors =
            TopAppBarDefaults.topAppBarColors(
                containerColor = colors.background,
                titleContentColor = colors.textPrimary,
            ),
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
}

@Composable
private fun DictionaryBody(
    uiState: DictionaryUiState,
    listState: androidx.compose.foundation.lazy.LazyListState,
    viewModel: DictionaryViewModel,
    onSpeakWord: (String) -> Unit,
    onStartReview: (includeAll: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val focusManager = LocalFocusManager.current
    val showControls = uiState.totalWordCount > 0 || uiState.isFiltering

    Column(modifier = modifier) {
        Text(
            text = stringResource(R.string.dictionary_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
        )

        if (uiState.totalWordCount > 0) {
            Spacer(modifier = Modifier.height(12.dp))
            DictionaryMasteryCard(
                mastery = uiState.mastery,
                streakDays = uiState.reviewStreakDays,
            )

            Spacer(modifier = Modifier.height(10.dp))
            DictionaryReviewBannerButton(
                dueCount = uiState.dueWordCount,
                onStartReview = onStartReview,
            )

            if (uiState.mastery.incompleteCount > 0) {
                Spacer(modifier = Modifier.height(8.dp))
                NexoButton(
                    onClick = viewModel::onStartIncompleteWizard,
                    variant = NexoButtonVariant.TONAL,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = NexoIcons.BookSearch,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text =
                            stringResource(
                                R.string.dictionary_complete_incomplete_button,
                                uiState.mastery.incompleteCount,
                            ),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        if (showControls) {
            Spacer(modifier = Modifier.height(14.dp))

            NexoTextField(
                value = uiState.searchQuery,
                onValueChange = viewModel::onSearchQueryChanged,
                placeholder = stringResource(R.string.dictionary_search_placeholder),
                leadingIcon = NexoIcons.Search,
                trailingIcon = if (uiState.searchQuery.isNotEmpty()) NexoIcons.Close else null,
                trailingIconContentDescription = stringResource(R.string.search_clear),
                trailingIconOnClick =
                    if (uiState.searchQuery.isNotEmpty()) {
                        { viewModel.onSearchQueryChanged("") }
                    } else {
                        null
                    },
                singleLine = true,
                shape = SearchFieldShape,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(12.dp))

            DictionaryControlsRow(
                sort = uiState.sort,
                missingDefinitionOnly = uiState.missingDefinitionOnly,
                onSortSelected = viewModel::onSortChanged,
                onMissingDefinitionToggled = viewModel::onMissingDefinitionFilterToggled,
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = wordCountLabel(uiState),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary,
            )

            Spacer(modifier = Modifier.height(8.dp))
        }

        when {
            !uiState.isLoading && uiState.totalWordCount == 0 && !uiState.isFiltering -> {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    NexoEmptyState(
                        icon = NexoIcons.BookOpen,
                        title = stringResource(R.string.dictionary_empty),
                        subtitle = stringResource(R.string.dictionary_empty_subtitle),
                        action = {
                            NexoButton(
                                onClick = viewModel::onShowAddDialog,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                            ) {
                                Icon(
                                    imageVector = NexoIcons.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.dictionary_add_word),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        },
                    )
                }
            }

            !uiState.isLoading && uiState.filteredWords.isEmpty() -> {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    val emptyTitle =
                        if (uiState.searchQuery.isNotBlank()) {
                            stringResource(R.string.dictionary_search_no_results, uiState.searchQuery.trim())
                        } else {
                            stringResource(R.string.dictionary_filter_no_results)
                        }
                    NexoEmptyState(
                        icon = NexoIcons.Search,
                        title = emptyTitle,
                        subtitle = stringResource(R.string.dictionary_search_no_results_subtitle),
                        action = {
                            NexoButton(
                                text = stringResource(R.string.dictionary_clear_filters),
                                onClick = viewModel::onClearFilters,
                                variant = NexoButtonVariant.TONAL,
                            )
                        },
                    )
                }
            }

            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(top = 4.dp, bottom = FabBottomClearance),
                ) {
                    uiState.sections.forEachIndexed { index, section ->
                        item(key = "section_${section.key}") {
                            Text(
                                text = sectionLabel(section.key),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textSecondary,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            top = if (index == 0) 0.dp else NexoDimens.spacingSm,
                                            bottom = 2.dp,
                                        ).semantics { heading() },
                            )
                        }
                        items(section.words, key = { it.id }) { word ->
                            DictionaryWordCard(
                                word = word,
                                onClick = { viewModel.onRequestEditWord(word) },
                                onDelete = { viewModel.onDeleteWord(word) },
                                quickLookup = uiState.quickLookups[word.id],
                                canAutoDefine = uiState.canAutoDefine,
                                canAutoTranslate = uiState.canAutoTranslate,
                                canSearchImages = uiState.canSearchImages,
                                onSpeak = { onSpeakWord(word.word) },
                                onQuickDefine = { viewModel.onQuickDefineWord(word) },
                                onQuickDefineWithLanguage = { lang -> viewModel.onQuickDefineWord(word, lang) },
                                onQuickTranslate = { viewModel.onQuickTranslateWord(word) },
                                onSearchImage = { viewModel.onOpenImagePicker(word) },
                                onSaveQuickDefinition = { viewModel.onSaveQuickDefinition(word) },
                                onSaveQuickTranslation = { viewModel.onSaveQuickTranslation(word) },
                                onDismissQuickLookup = { viewModel.onDismissQuickLookup(word.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DictionaryMasteryCard(
    mastery: VocabularyMastery,
    streakDays: Int,
) {
    val colors = nexoColors
    val total = mastery.total.coerceAtLeast(1).toFloat()
    val masteredFraction = (mastery.masteredCount / total).coerceIn(0f, 1f)
    val learningFraction = (mastery.learningCount / total).coerceIn(0f, 1f)
    val newFraction = (mastery.newCount / total).coerceIn(0f, 1f)

    NexoCardSurface(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.dictionary_mastery_new, mastery.newCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = stringResource(R.string.dictionary_mastery_learning, mastery.learningCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = stringResource(R.string.dictionary_mastery_mastered, mastery.masteredCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (streakDays > 0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.primary.copy(alpha = 0.14f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = NexoIcons.Flame,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text =
                                    if (streakDays == 1) {
                                        stringResource(R.string.dictionary_streak_days_singular)
                                    } else {
                                        stringResource(R.string.dictionary_streak_days_plural, streakDays)
                                    },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                            )
                        }
                    }
                }
            }

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.surfaceVariant),
            ) {
                if (masteredFraction > 0f) {
                    Box(
                        modifier =
                            Modifier
                                .weight(masteredFraction)
                                .height(7.dp)
                                .background(MaterialTheme.colorScheme.tertiary),
                    )
                }
                if (learningFraction > 0f) {
                    Box(
                        modifier =
                            Modifier
                                .weight(learningFraction)
                                .height(7.dp)
                                .background(colors.primary),
                    )
                }
                if (newFraction > 0f) {
                    Box(
                        modifier =
                            Modifier
                                .weight(newFraction)
                                .height(7.dp)
                                .background(colors.borderSubtle),
                    )
                }
            }
        }
    }
}

@Composable
private fun DictionaryReviewBannerButton(
    dueCount: Int,
    onStartReview: (includeAll: Boolean) -> Unit,
) {
    val hasDue = dueCount > 0
    NexoButton(
        onClick = { onStartReview(!hasDue) },
        variant = if (hasDue) NexoButtonVariant.FILLED else NexoButtonVariant.TONAL,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
    ) {
        Icon(
            imageVector = NexoIcons.Sparkle,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text =
                if (hasDue) {
                    stringResource(R.string.dictionary_review_button, dueCount)
                } else {
                    stringResource(R.string.dictionary_review_free_practice)
                },
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun DictionaryControlsRow(
    sort: DictionarySort,
    missingDefinitionOnly: Boolean,
    onSortSelected: (DictionarySort) -> Unit,
    onMissingDefinitionToggled: () -> Unit,
) {
    val colors = nexoColors
    val recentSelected = sort == DictionarySort.RECENT
    val alphaSelected = sort == DictionarySort.ALPHABETICAL

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NexoChip(
            label = stringResource(R.string.dictionary_sort_recent),
            selected = recentSelected,
            onClick = { onSortSelected(DictionarySort.RECENT) },
            modifier = Modifier.semantics { selected = recentSelected },
            labelColor = if (recentSelected) MaterialTheme.colorScheme.onPrimary else colors.textPrimary,
        )
        NexoChip(
            label = stringResource(R.string.dictionary_sort_az),
            selected = alphaSelected,
            onClick = { onSortSelected(DictionarySort.ALPHABETICAL) },
            modifier = Modifier.semantics { selected = alphaSelected },
            labelColor = if (alphaSelected) MaterialTheme.colorScheme.onPrimary else colors.textPrimary,
        )
        NexoChip(
            label = stringResource(R.string.dictionary_filter_missing_definition),
            selected = missingDefinitionOnly,
            onClick = onMissingDefinitionToggled,
            modifier = Modifier.semantics { selected = missingDefinitionOnly },
            labelColor = if (missingDefinitionOnly) MaterialTheme.colorScheme.onPrimary else colors.textPrimary,
        )
    }
}

@Composable
private fun wordCountLabel(uiState: DictionaryUiState): String {
    val visible = uiState.filteredWords.size
    val total = uiState.totalWordCount
    return when {
        uiState.isFiltering -> stringResource(R.string.dictionary_word_count_filtered, visible, total)
        total == 1 -> stringResource(R.string.dictionary_word_count_singular)
        else -> stringResource(R.string.dictionary_word_count, total)
    }
}

@Composable
private fun sectionLabel(key: DictionarySectionKey): String =
    when (key) {
        DictionarySectionKey.Today -> stringResource(R.string.dictionary_section_today)
        DictionarySectionKey.Yesterday -> stringResource(R.string.dictionary_section_yesterday)
        DictionarySectionKey.LastSevenDays -> stringResource(R.string.dictionary_section_last_7_days)
        is DictionarySectionKey.Month -> formatMonthHeader(key.year, key.month)
        is DictionarySectionKey.Letter -> key.letter
    }

private fun formatMonthHeader(
    year: Int,
    month: Int,
): String {
    val locale = Locale.getDefault()
    val formatted = YearMonth.of(year, month).format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
    return formatted.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
