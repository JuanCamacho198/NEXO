package com.nexo.presentation.screen

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.R
import com.nexo.domain.dictionary.ReviewMode
import com.nexo.domain.dictionary.ReviewRating
import com.nexo.domain.dictionary.canUseCloze
import com.nexo.domain.dictionary.computeNextReview
import com.nexo.domain.dictionary.maskWordInQuote
import com.nexo.domain.event.UiEvent
import com.nexo.domain.model.DictionaryWord
import com.nexo.presentation.viewmodel.DictionaryReviewState
import com.nexo.presentation.viewmodel.DictionaryViewModel
import com.nexo.presentation.viewmodel.LookupStatus
import com.nexo.presentation.viewmodel.ReviewBookOption
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.atoms.NexoSnackbar
import com.nexo.ui.components.molecules.NexoCardSurface
import com.nexo.ui.components.molecules.NexoChip
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

private const val DAY_MS = 86_400_000L
private val FlashcardShape = RoundedCornerShape(20.dp)
private val RatingButtonShape = RoundedCornerShape(14.dp)
private val BadgeShape = RoundedCornerShape(8.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DictionaryReviewScreen(
    viewModel: DictionaryViewModel,
    onNavigateBack: () -> Unit,
    onOpenBook: ((String) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = nexoColors
    val snackbarHostState = remember { SnackbarHostState() }
    val speaker = rememberDictionarySpeechSpeaker()
    val session = uiState.reviewSession

    LaunchedEffect(viewModel) {
        viewModel.uiEvent.collect { event ->
            if (event is UiEvent.ShowSnackbar) {
                snackbarHostState.showSnackbar(event.message)
            }
        }
    }

    LaunchedEffect(
        session?.currentWord?.id,
        session?.currentIndex,
        session?.autoSpeak,
        session?.mode,
        session?.isFlipped,
    ) {
        val active = session ?: return@LaunchedEffect
        val current = active.currentWord ?: return@LaunchedEffect
        if (!active.autoSpeak || active.isFinished) return@LaunchedEffect
        val shouldSpeak =
            when (active.mode) {
                ReviewMode.REVERSE -> active.isFlipped
                ReviewMode.STANDARD, ReviewMode.CLOZE -> !active.isFlipped
            }
        if (shouldSpeak) {
            speaker.speak(current.word)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ReviewTopBar(
                session = session,
                onToggleAutoSpeak = viewModel::onToggleAutoSpeak,
                onNavigateBack = onNavigateBack,
            )
        },
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                NexoSnackbar(
                    snackbarData = data,
                    dismissContentDescription = stringResource(R.string.action_dismiss_snackbar),
                )
            }
        },
    ) { innerPadding ->
        if (session == null || (session.queue.isEmpty() && session.selectedBookId == null)) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                NexoButton(
                    text = stringResource(R.string.dictionary_review_back_to_dictionary),
                    onClick = onNavigateBack,
                    variant = NexoButtonVariant.TONAL,
                )
            }
            return@Scaffold
        }

        if (session.queue.isEmpty() && session.selectedBookId != null) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ReviewControlsRow(
                    mode = session.mode,
                    selectedBookId = session.selectedBookId,
                    availableBooks = session.availableBooks,
                    onModeSelected = viewModel::onReviewModeChanged,
                    onBookSelected = viewModel::onReviewBookFilterChanged,
                )
                Box(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.dictionary_review_filter_book_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                        NexoButton(
                            text = stringResource(R.string.dictionary_review_filter_all_books),
                            onClick = { viewModel.onReviewBookFilterChanged(null) },
                            variant = NexoButtonVariant.TONAL,
                        )
                    }
                }
            }
            return@Scaffold
        }

        if (session.isFinished) {
            ReviewSessionSummary(
                session = session,
                onBackToDictionary = onNavigateBack,
                onContinuePracticing = viewModel::onContinuePracticing,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
            )
        } else {
            val word = session.currentWord ?: return@Scaffold
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ReviewControlsRow(
                    mode = session.mode,
                    selectedBookId = session.selectedBookId,
                    availableBooks = session.availableBooks,
                    onModeSelected = viewModel::onReviewModeChanged,
                    onBookSelected = viewModel::onReviewBookFilterChanged,
                )

                val progress =
                    if (session.queue.isEmpty()) {
                        0f
                    } else {
                        ((session.currentIndex + 1).toFloat() / session.queue.size.toFloat()).coerceIn(0f, 1f)
                    }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    color = colors.primary,
                    trackColor = colors.surfaceVariant,
                )

                AnimatedContent(
                    targetState = Triple(word.id, session.currentIndex, session.isFlipped to session.mode),
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    modifier = Modifier.weight(1f),
                    label = "flashcardFlip",
                ) { (_, _, statePair) ->
                    val (flipped, activeMode) = statePair
                    if (!flipped) {
                        FlashcardFront(
                            word = word,
                            mode = activeMode,
                            isHintVisible = session.isHintVisible,
                            isImageHintVisible = session.isImageHintVisible,
                            onRevealHint = viewModel::onRevealHint,
                            onToggleImageHint = viewModel::onToggleImageHint,
                            onSpeak = { speaker.speak(word.word) },
                            onFlip = viewModel::onFlipCard,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        FlashcardBack(
                            word = word,
                            session = session,
                            canAutoDefine = uiState.canAutoDefine,
                            canAutoTranslate = uiState.canAutoTranslate,
                            onSpeak = { speaker.speak(word.word) },
                            onSearchImage = { viewModel.onOpenImagePicker(word) },
                            onFlip = viewModel::onFlipCard,
                            onDefine = { viewModel.onReviewDefineCurrentWord() },
                            onDefineWithLanguage = viewModel::onReviewDefineCurrentWord,
                            onTranslate = viewModel::onReviewTranslateCurrentWord,
                            onSaveDefinition = viewModel::onReviewSaveDefinition,
                            onSaveTranslation = viewModel::onReviewSaveTranslation,
                            onOpenBook = onOpenBook,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                if (!session.isFlipped) {
                    NexoButton(
                        onClick = viewModel::onRevealAnswer,
                        variant = NexoButtonVariant.FILLED,
                        shape = RatingButtonShape,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.dictionary_review_show_answer),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    ReviewRatingBar(
                        currentStage = word.srsStage,
                        enabled = !session.isSubmittingRating,
                        onRate = viewModel::onRateCurrentCard,
                    )
                }
            }
        }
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReviewTopBar(
    session: DictionaryReviewState?,
    onToggleAutoSpeak: () -> Unit,
    onNavigateBack: () -> Unit,
) {
    val colors = nexoColors
    val backLabel = stringResource(R.string.nav_back)
    val currentWord = session?.currentWord

    TopAppBar(
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text =
                        if (session?.isFreePractice == true) {
                            stringResource(R.string.dictionary_review_free_practice)
                        } else {
                            stringResource(R.string.dictionary_review_title)
                        },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (session != null && !session.isFinished && session.queue.isNotEmpty()) {
                    Text(
                        text =
                            stringResource(
                                R.string.dictionary_review_progress,
                                (session.currentIndex + 1).coerceAtMost(session.queue.size),
                                session.queue.size,
                            ),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                    )
                }
            }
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
                        imageVector = NexoIcons.Close,
                        contentDescription = backLabel,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
        actions = {
            if (session != null && !session.isFinished) {
                val autoSpeak = session.autoSpeak
                IconButton(
                    onClick = onToggleAutoSpeak,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector =
                            if (autoSpeak) {
                                Icons.AutoMirrored.Rounded.VolumeUp
                            } else {
                                Icons.AutoMirrored.Rounded.VolumeOff
                            },
                        contentDescription = stringResource(R.string.dictionary_tts_auto_speak),
                        tint = if (autoSpeak) colors.primary else colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            if (currentWord != null && session?.isFinished == false) {
                Surface(
                    shape = BadgeShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.padding(end = 16.dp),
                ) {
                    Text(
                        text = stringResource(R.string.dictionary_review_stage_badge, currentWord.srsStage),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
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
private fun ReviewControlsRow(
    mode: ReviewMode,
    selectedBookId: String?,
    availableBooks: List<ReviewBookOption>,
    onModeSelected: (ReviewMode) -> Unit,
    onBookSelected: (String?) -> Unit,
) {
    val colors = nexoColors
    var bookMenuExpanded by remember { mutableStateOf(false) }
    val selectedBookLabel =
        availableBooks.firstOrNull { it.bookId == selectedBookId }?.bookTitle
            ?: stringResource(R.string.dictionary_review_filter_all_books)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val standardSelected = mode == ReviewMode.STANDARD
        val clozeSelected = mode == ReviewMode.CLOZE
        val reverseSelected = mode == ReviewMode.REVERSE

        NexoChip(
            label = stringResource(R.string.dictionary_review_mode_standard),
            selected = standardSelected,
            onClick = { onModeSelected(ReviewMode.STANDARD) },
            labelColor = if (standardSelected) MaterialTheme.colorScheme.onPrimary else colors.textPrimary,
        )
        NexoChip(
            label = stringResource(R.string.dictionary_review_mode_cloze),
            selected = clozeSelected,
            onClick = { onModeSelected(ReviewMode.CLOZE) },
            labelColor = if (clozeSelected) MaterialTheme.colorScheme.onPrimary else colors.textPrimary,
        )
        NexoChip(
            label = stringResource(R.string.dictionary_review_mode_reverse),
            selected = reverseSelected,
            onClick = { onModeSelected(ReviewMode.REVERSE) },
            labelColor = if (reverseSelected) MaterialTheme.colorScheme.onPrimary else colors.textPrimary,
        )

        if (availableBooks.isNotEmpty()) {
            Box {
                NexoChip(
                    label = selectedBookLabel,
                    selected = selectedBookId != null,
                    onClick = { bookMenuExpanded = true },
                    labelColor =
                        if (selectedBookId != null) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            colors.textPrimary
                        },
                )
                DropdownMenu(
                    expanded = bookMenuExpanded,
                    onDismissRequest = { bookMenuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.dictionary_review_filter_all_books)) },
                        onClick = {
                            bookMenuExpanded = false
                            onBookSelected(null)
                        },
                    )
                    availableBooks.forEach { option ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = option.bookTitle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            onClick = {
                                bookMenuExpanded = false
                                onBookSelected(option.bookId)
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlashcardFront(
    word: DictionaryWord,
    mode: ReviewMode,
    isHintVisible: Boolean,
    isImageHintVisible: Boolean,
    onRevealHint: () -> Unit,
    onToggleImageHint: () -> Unit,
    onSpeak: () -> Unit,
    onFlip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val partOfSpeech = word.partOfSpeech?.trim().orEmpty()
    val phonetic = word.phonetic?.trim().orEmpty()
    val quote = word.quote?.trim().orEmpty()
    val bookTitle = word.sourceBookTitle?.trim().orEmpty()
    val imageUrl = word.imageUrl?.trim().orEmpty()
    val useClozeFront = mode == ReviewMode.CLOZE && canUseCloze(word)

    NexoCardSurface(
        modifier =
            modifier
                .clip(FlashcardShape)
                .clickable(onClick = onFlip),
        contentPadding = PaddingValues(24.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when {
                mode == ReviewMode.REVERSE -> {
                    val definition = word.definition?.trim().orEmpty()
                    val translation = word.translation?.trim().orEmpty()

                    Surface(
                        shape = BadgeShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = stringResource(R.string.dictionary_review_reverse_prompt),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    if (definition.isNotEmpty()) {
                        Text(
                            text = definition,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                            textAlign = TextAlign.Center,
                        )
                    }

                    if (translation.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = NexoIcons.Translate,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = translation,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    if (imageUrl.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(16.dp))
                        WordMnemonicImage(
                            wordText = word.word,
                            imageUrl = imageUrl,
                            imageAttribution = word.imageAttribution,
                            imageHeight = 150.dp,
                        )
                    }

                    if (definition.isEmpty() && translation.isEmpty() && imageUrl.isEmpty()) {
                        Text(
                            text = stringResource(R.string.dictionary_review_reverse_no_clues),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                useClozeFront -> {
                    Surface(
                        shape = BadgeShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = stringResource(R.string.dictionary_review_cloze_prompt),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    Text(
                        text = stringResource(R.string.dictionary_detail_quote_format, maskWordInQuote(quote, word.word)),
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                        fontStyle = FontStyle.Italic,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                    )

                    if (bookTitle.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = NexoIcons.Book,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = bookTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary,
                            )
                        }
                    }

                    if (imageUrl.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(18.dp))
                        VisualHintToggleBlock(
                            wordText = word.word,
                            imageUrl = imageUrl,
                            imageAttribution = word.imageAttribution,
                            isVisible = isImageHintVisible,
                            onToggle = onToggleImageHint,
                        )
                    }
                }

                else -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = word.word,
                            style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Serif),
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary,
                            textAlign = TextAlign.Center,
                        )
                        IconButton(
                            onClick = onSpeak,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = stringResource(R.string.dictionary_tts_listen),
                                tint = colors.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    if (partOfSpeech.isNotEmpty() || phonetic.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (partOfSpeech.isNotEmpty()) {
                                Surface(
                                    shape = BadgeShape,
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                ) {
                                    Text(
                                        text = partOfSpeech,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            if (phonetic.isNotEmpty()) {
                                Text(
                                    text = formatPhonetic(phonetic),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }

                    if (quote.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(20.dp))
                        if (!isHintVisible) {
                            NexoButton(
                                onClick = onRevealHint,
                                variant = NexoButtonVariant.OUTLINED,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(
                                    imageVector = NexoIcons.Lightbulb,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = stringResource(R.string.dictionary_review_show_hint))
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.surfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.dictionary_detail_quote_format, quote),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontStyle = FontStyle.Italic,
                                        color = colors.textPrimary,
                                    )
                                    if (bookTitle.isNotEmpty()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                imageVector = NexoIcons.Book,
                                                contentDescription = null,
                                                tint = colors.textSecondary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = bookTitle,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = colors.textSecondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (imageUrl.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        VisualHintToggleBlock(
                            wordText = word.word,
                            imageUrl = imageUrl,
                            imageAttribution = word.imageAttribution,
                            isVisible = isImageHintVisible,
                            onToggle = onToggleImageHint,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.dictionary_review_tap_to_flip),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun VisualHintToggleBlock(
    wordText: String,
    imageUrl: String,
    imageAttribution: String?,
    isVisible: Boolean,
    onToggle: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NexoButton(
            onClick = onToggle,
            variant = NexoButtonVariant.OUTLINED,
            shape = RoundedCornerShape(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Image,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text =
                    stringResource(
                        if (isVisible) {
                            R.string.dictionary_review_hide_image_hint
                        } else {
                            R.string.dictionary_review_show_image_hint
                        },
                    ),
            )
        }
        if (isVisible) {
            WordMnemonicImage(
                wordText = wordText,
                imageUrl = imageUrl,
                imageAttribution = imageAttribution,
                imageHeight = 148.dp,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlashcardBack(
    word: DictionaryWord,
    session: DictionaryReviewState,
    canAutoDefine: Boolean,
    canAutoTranslate: Boolean,
    onSpeak: () -> Unit,
    onSearchImage: () -> Unit,
    onFlip: () -> Unit,
    onDefine: () -> Unit,
    onDefineWithLanguage: (String) -> Unit,
    onTranslate: () -> Unit,
    onSaveDefinition: () -> Unit,
    onSaveTranslation: () -> Unit,
    onOpenBook: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val definition = word.definition?.trim().orEmpty()
    val translation = word.translation?.trim().orEmpty()
    val example = word.example?.trim().orEmpty()
    val quote = word.quote?.trim().orEmpty()
    val bookTitle = word.sourceBookTitle?.trim().orEmpty()
    val bookId = word.sourceBookId?.trim().orEmpty()
    val imageUrl = word.imageUrl?.trim().orEmpty()

    NexoCardSurface(
        modifier =
            modifier
                .clip(FlashcardShape)
                .clickable(onClick = onFlip),
        contentPadding = PaddingValues(24.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = word.word,
                    style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Serif),
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onSpeak,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = stringResource(R.string.dictionary_tts_listen),
                        tint = colors.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            HorizontalDivider(color = colors.borderSubtle)

            if (imageUrl.isNotEmpty()) {
                WordMnemonicImage(
                    wordText = word.word,
                    imageUrl = imageUrl,
                    imageAttribution = word.imageAttribution,
                    imageHeight = 148.dp,
                )
            }

            CompactLookupAction(
                label = stringResource(R.string.dictionary_action_search_image),
                icon = Icons.Rounded.Image,
                isLoading = false,
                onClick = onSearchImage,
            )

            if (definition.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.dictionary_detail_description),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = definition,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.textPrimary,
                    )
                }
            } else {
                IncompleteWordReviewPrompt(
                    session = session,
                    canAutoDefine = canAutoDefine,
                    canAutoTranslate = canAutoTranslate,
                    onDefine = onDefine,
                    onDefineWithLanguage = onDefineWithLanguage,
                    onTranslate = onTranslate,
                    onSaveDefinition = onSaveDefinition,
                    onSaveTranslation = onSaveTranslation,
                )
            }

            if (translation.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.dictionary_detail_translation),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textSecondary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = NexoIcons.Translate,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = translation,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = colors.primary,
                        )
                    }
                }
            }

            if (example.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.dictionary_detail_example),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = example,
                        style = MaterialTheme.typography.bodyMedium,
                        fontStyle = FontStyle.Italic,
                        color = colors.textPrimary,
                    )
                }
            }

            if (quote.isNotEmpty() || bookTitle.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (quote.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.dictionary_detail_quote_format, quote),
                                style = MaterialTheme.typography.bodyMedium,
                                fontStyle = FontStyle.Italic,
                                color = colors.textPrimary,
                            )
                        }
                        if (bookTitle.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = NexoIcons.Book,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = bookTitle,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.textSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        if (bookId.isNotEmpty() && onOpenBook != null) {
                            TextButton(
                                onClick = { onOpenBook(bookId) },
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                            ) {
                                Icon(
                                    imageVector = NexoIcons.BookOpen,
                                    contentDescription = null,
                                    tint = colors.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.dictionary_review_view_book),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IncompleteWordReviewPrompt(
    session: DictionaryReviewState,
    canAutoDefine: Boolean,
    canAutoTranslate: Boolean,
    onDefine: () -> Unit,
    onDefineWithLanguage: (String) -> Unit,
    onTranslate: () -> Unit,
    onSaveDefinition: () -> Unit,
    onSaveTranslation: () -> Unit,
) {
    val colors = nexoColors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceVariant.copy(alpha = 0.65f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.dictionary_review_incomplete_prompt),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )

            if (canAutoDefine || canAutoTranslate) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (canAutoDefine) {
                        CompactLookupAction(
                            label = stringResource(R.string.dictionary_action_lookup_definition),
                            icon = NexoIcons.BookSearch,
                            isLoading = session.inlineDefineState is LookupStatus.Loading,
                            onClick = onDefine,
                        )
                    }
                    if (canAutoTranslate) {
                        CompactLookupAction(
                            label = stringResource(R.string.dictionary_action_translate),
                            icon = NexoIcons.Translate,
                            isLoading = session.inlineTranslateState is LookupStatus.Loading,
                            onClick = onTranslate,
                        )
                    }
                }
            }

            when (val defState = session.inlineDefineState) {
                LookupStatus.Idle -> Unit
                LookupStatus.Loading ->
                    LookupLoadingRow(label = stringResource(R.string.dictionary_lookup_loading))
                is LookupStatus.Error ->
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
                        Spacer(modifier = Modifier.width(8.dp))
                        DefinitionLanguageChipSelector(
                            selectedLanguage = session.inlineDefineLanguage,
                            onSelectLanguage = onDefineWithLanguage,
                        )
                    }
                is LookupStatus.Success ->
                    DefinitionPreviewContent(
                        preview = defState.data,
                        isSaving = session.isSavingInlineLookup,
                        onSave = onSaveDefinition,
                        onChangeLanguage = onDefineWithLanguage,
                    )
            }

            when (val trState = session.inlineTranslateState) {
                LookupStatus.Idle -> Unit
                LookupStatus.Loading ->
                    LookupLoadingRow(label = stringResource(R.string.dictionary_translate_loading))
                is LookupStatus.Error ->
                    Text(
                        text = trState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                is LookupStatus.Success ->
                    TranslationPreviewContent(
                        preview = trState.data,
                        isSaving = session.isSavingInlineLookup,
                        onSave = onSaveTranslation,
                    )
            }
        }
    }
}

@Composable
private fun ReviewRatingBar(
    currentStage: Int,
    enabled: Boolean,
    onRate: (ReviewRating) -> Unit,
) {
    val colors = nexoColors
    val againInterval = formatIntervalLabel(currentStage, ReviewRating.AGAIN)
    val goodInterval = formatIntervalLabel(currentStage, ReviewRating.GOOD)
    val easyInterval = formatIntervalLabel(currentStage, ReviewRating.EASY)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NexoButton(
            onClick = { onRate(ReviewRating.AGAIN) },
            variant = NexoButtonVariant.OUTLINED,
            enabled = enabled,
            shape = RatingButtonShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
            colors =
                ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            modifier = Modifier.weight(1f),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.dictionary_review_rate_again),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    text = againInterval,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                )
            }
        }

        NexoButton(
            onClick = { onRate(ReviewRating.GOOD) },
            variant = NexoButtonVariant.TONAL,
            enabled = enabled,
            shape = RatingButtonShape,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            modifier = Modifier.weight(1f),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.dictionary_review_rate_good),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    text = goodInterval,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
        }

        NexoButton(
            onClick = { onRate(ReviewRating.EASY) },
            variant = NexoButtonVariant.FILLED,
            enabled = enabled,
            shape = RatingButtonShape,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            modifier = Modifier.weight(1f),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.dictionary_review_rate_easy),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    text = easyInterval,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ReviewSessionSummary(
    session: DictionaryReviewState,
    onBackToDictionary: () -> Unit,
    onContinuePracticing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier =
                Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(colors.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = NexoIcons.Trophy,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(32.dp),
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.dictionary_review_summary_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = stringResource(R.string.dictionary_review_summary_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SummaryStatCard(
                value = session.totalReviewed.toString(),
                label = stringResource(R.string.dictionary_review_summary_reviewed),
                modifier = Modifier.weight(1f),
            )
            SummaryStatCard(
                value = "${session.rememberedPercent}%",
                label = stringResource(R.string.dictionary_review_summary_remembered),
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(modifier = Modifier.height(28.dp))

        NexoButton(
            onClick = onBackToDictionary,
            variant = NexoButtonVariant.FILLED,
            shape = RatingButtonShape,
            modifier = Modifier.fillMaxWidth().height(50.dp),
        ) {
            Text(
                text = stringResource(R.string.dictionary_review_back_to_dictionary),
                fontWeight = FontWeight.SemiBold,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        NexoButton(
            onClick = onContinuePracticing,
            variant = NexoButtonVariant.TONAL,
            shape = RatingButtonShape,
            modifier = Modifier.fillMaxWidth().height(50.dp),
        ) {
            Text(
                text = stringResource(R.string.dictionary_review_continue_practicing),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun SummaryStatCard(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    NexoCardSurface(
        modifier = modifier,
        contentPadding = PaddingValues(18.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold,
                color = colors.textPrimary,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun formatIntervalLabel(
    currentStage: Int,
    rating: ReviewRating,
): String {
    val days = remember(currentStage, rating) { nextIntervalDays(currentStage, rating) }
    return when (days) {
        0 -> stringResource(R.string.dictionary_review_interval_now)
        1 -> stringResource(R.string.dictionary_review_interval_one_day)
        else -> stringResource(R.string.dictionary_review_interval_days, days)
    }
}

internal fun nextIntervalDays(
    currentStage: Int,
    rating: ReviewRating,
): Int {
    val outcome = computeNextReview(currentStage, rating, nowEpochMillis = 0L)
    return (outcome.nextReviewAtEpochMillis / DAY_MS).toInt()
}
