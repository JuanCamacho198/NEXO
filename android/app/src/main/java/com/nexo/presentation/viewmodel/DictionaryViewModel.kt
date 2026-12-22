package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.R
import com.nexo.domain.definition.DefinitionErrorCode
import com.nexo.domain.definition.DefinitionRequest
import com.nexo.domain.definition.DefinitionResult
import com.nexo.domain.definition.DefinitionSource
import com.nexo.domain.definition.WordLanguage
import com.nexo.domain.dictionary.DictionaryImageCandidate
import com.nexo.domain.dictionary.DictionaryImageSearchRepository
import com.nexo.domain.dictionary.ReviewMode
import com.nexo.domain.dictionary.ReviewRating
import com.nexo.domain.dictionary.VocabularyMastery
import com.nexo.domain.dictionary.buildReviewQueue
import com.nexo.domain.dictionary.computeReviewStreakDays
import com.nexo.domain.dictionary.computeVocabularyMastery
import com.nexo.domain.dictionary.lemmaCandidates
import com.nexo.domain.dictionary.resolveSmartTranslationPair
import com.nexo.domain.dictionary.resolveWordLanguage
import com.nexo.domain.event.NoticeTone
import com.nexo.domain.event.UiEvent
import com.nexo.domain.model.DictionaryWord
import com.nexo.domain.repository.DefinitionRepository
import com.nexo.domain.repository.DictionaryRepository
import com.nexo.domain.repository.TranslationRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.translation.TranslationOutcome
import com.nexo.presentation.util.StringResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

sealed interface LookupStatus<out T> {
    data object Idle : LookupStatus<Nothing>

    data object Loading : LookupStatus<Nothing>

    data class Success<T>(
        val data: T,
    ) : LookupStatus<T>

    data class Error(
        val message: String,
    ) : LookupStatus<Nothing>
}

data class DefinitionLookupPreview(
    val definition: String,
    val partOfSpeech: String?,
    val source: DefinitionSource?,
    val attribution: String,
    val isTranslatedGloss: Boolean,
    val matchedWord: String? = null,
    val wordLanguage: String? = null,
)

data class TranslationLookupPreview(
    val translation: String,
    val sourceLanguage: String,
    val targetLanguage: String,
)

data class WordQuickLookupState(
    val wordId: String,
    val definitionState: LookupStatus<DefinitionLookupPreview> = LookupStatus.Idle,
    val definitionLanguage: String? = null,
    val translationState: LookupStatus<TranslationLookupPreview> = LookupStatus.Idle,
    val isSaving: Boolean = false,
)

data class ReviewBookOption(
    val bookId: String,
    val bookTitle: String,
)

data class ImagePickerState(
    val word: DictionaryWord,
    val searchStatus: LookupStatus<List<DictionaryImageCandidate>> = LookupStatus.Idle,
    val customUrlInput: String = "",
    val customUrlError: String? = null,
    val isSaving: Boolean = false,
)

data class IncompleteWizardState(
    val queue: List<DictionaryWord> = emptyList(),
    val currentIndex: Int = 0,
    val definitionDraft: String = "",
    val translationDraft: String = "",
    val includeTranslation: Boolean = true,
    val selectedImageUrl: String? = null,
    val selectedImageAttribution: String? = null,
    val defineStatus: LookupStatus<DefinitionLookupPreview> = LookupStatus.Idle,
    val translateStatus: LookupStatus<TranslationLookupPreview> = LookupStatus.Idle,
    val imageStatus: LookupStatus<List<DictionaryImageCandidate>> = LookupStatus.Idle,
    val isSaving: Boolean = false,
    val savedCount: Int = 0,
) {
    val currentWord: DictionaryWord?
        get() = queue.getOrNull(currentIndex)

    val isFinished: Boolean
        get() = queue.isEmpty() || currentIndex >= queue.size
}

data class DictionaryReviewState(
    val queue: List<DictionaryWord> = emptyList(),
    val currentIndex: Int = 0,
    val isFlipped: Boolean = false,
    val isHintVisible: Boolean = false,
    val isImageHintVisible: Boolean = false,
    val mode: ReviewMode = ReviewMode.STANDARD,
    val selectedBookId: String? = null,
    val availableBooks: List<ReviewBookOption> = emptyList(),
    val autoSpeak: Boolean = false,
    val totalReviewed: Int = 0,
    val rememberedCount: Int = 0,
    val isFreePractice: Boolean = false,
    val isSubmittingRating: Boolean = false,
    val inlineDefineState: LookupStatus<DefinitionLookupPreview> = LookupStatus.Idle,
    val inlineDefineLanguage: String? = null,
    val inlineTranslateState: LookupStatus<TranslationLookupPreview> = LookupStatus.Idle,
    val isSavingInlineLookup: Boolean = false,
) {
    val currentWord: DictionaryWord?
        get() = queue.getOrNull(currentIndex)

    val isFinished: Boolean
        get() = queue.isNotEmpty() && currentIndex >= queue.size

    val rememberedPercent: Int
        get() = if (totalReviewed == 0) 0 else ((rememberedCount * 100f) / totalReviewed).toInt()
}

data class DictionaryUiState(
    val words: List<DictionaryWord> = emptyList(),
    val searchQuery: String = "",
    val filteredWords: List<DictionaryWord> = emptyList(),
    val sections: List<DictionarySection> = emptyList(),
    val sort: DictionarySort = DictionarySort.RECENT,
    val missingDefinitionOnly: Boolean = false,
    val isLoading: Boolean = true,
    /** Number of visible words currently due for spaced-repetition review. */
    val dueWordCount: Int = 0,
    /** Aggregate mastery breakdown across visible vocabulary words. */
    val mastery: VocabularyMastery = VocabularyMastery(0, 0, 0, 0, 0, 0),
    /** Consecutive days with at least one vocabulary review. */
    val reviewStreakDays: Int = 0,
    /** Word removed from the list but not yet deleted: the Undo snackbar is still showing. */
    val pendingDeletion: DictionaryWord? = null,
    /** Pending (undoable) and in-flight deletions excluded from [totalWordCount] and the list. */
    val hiddenIds: Set<String> = emptySet(),
    val showAddDialog: Boolean = false,
    val addWordText: String = "",
    val addDefinitionText: String = "",
    val selectedWord: DictionaryWord? = null,
    val editDefinitionText: String = "",
    val editTranslationText: String = "",
    val editPartOfSpeechText: String = "",
    val editPhoneticText: String = "",
    val editExampleText: String = "",
    val editorDefineState: LookupStatus<DefinitionLookupPreview> = LookupStatus.Idle,
    val editorTranslateState: LookupStatus<TranslationLookupPreview> = LookupStatus.Idle,
    val editorTranslateSource: String = "en",
    val editorTranslateTarget: String = "es",
    val showDiscardConfirm: Boolean = false,
    val isSaving: Boolean = false,
    /** Per-word inline lookup previews shown on dictionary word cards. */
    val quickLookups: Map<String, WordQuickLookupState> = emptyMap(),
    /** Active image search picker modal state, or null when closed. */
    val imagePicker: ImagePickerState? = null,
    /** Active batch incomplete-words completion wizard, or null when closed. */
    val incompleteWizard: IncompleteWizardState? = null,
    /** Active flashcard review session, or null when not reviewing. */
    val reviewSession: DictionaryReviewState? = null,
    /** Whether auto-define service is wired. */
    val canAutoDefine: Boolean = false,
    /** Whether auto-translate service is wired. */
    val canAutoTranslate: Boolean = false,
    /** Whether Wikimedia image search service is wired. */
    val canSearchImages: Boolean = false,
) {
    /** Saved words the user still sees, excluding both pending and in-flight deletions. */
    val totalWordCount: Int
        get() = words.count { it.id !in hiddenIds }

    /** Whether the visible list is narrowed by the search query or the "no definition" filter. */
    val isFiltering: Boolean
        get() = searchQuery.isNotBlank() || missingDefinitionOnly

    /** Whether the editor drafts differ from the stored entry (blank and missing count as equal). */
    val hasEditChanges: Boolean
        get() {
            val word = selectedWord ?: return false
            return editDefinitionText.normalized() != word.definition.normalized() ||
                editTranslationText.normalized() != word.translation.normalized() ||
                editPartOfSpeechText.normalized() != word.partOfSpeech.normalized() ||
                editPhoneticText.normalized() != word.phonetic.normalized() ||
                editExampleText.normalized() != word.example.normalized()
        }

    private fun String?.normalized(): String = this?.trim().orEmpty()
}

private data class ListControls(
    val query: String = "",
    val sort: DictionarySort = DictionarySort.RECENT,
    val missingDefinitionOnly: Boolean = false,
    /** Pending (undoable) and in-flight deletions, kept out of the list. */
    val hiddenIds: Set<String> = emptySet(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class DictionaryViewModel(
    private val dictionaryRepository: DictionaryRepository,
    private val activeUser: ActiveUserProvider,
    private val stringResolver: StringResolver,
    private val nowMillis: () -> Long,
    private val zone: () -> ZoneId,
    private val definitionRepository: DefinitionRepository? = null,
    private val translationRepository: TranslationRepository? = null,
    private val imageSearchRepository: DictionaryImageSearchRepository? = null,
    private val onDailyReviewNudge: (suspend (dueCount: Int, todayIso: String) -> Unit)? = null,
    private val resolveBookSourceLanguage: ((bookId: String) -> String?)? = null,
    private val resolveBookMetadataLanguage: (suspend (bookId: String) -> String?)? = null,
    private val defaultDefinitionLanguage: () -> String = { DEFAULT_LANGUAGE },
    private val defaultTranslationSourceLanguage: () -> String? = { null },
    private val defaultTranslationTargetLanguage: () -> String = {
        Locale.getDefault().language.ifBlank { DEFAULT_TARGET_LANGUAGE }
    },
) : ViewModel() {
    private val _uiState =
        MutableStateFlow(
            DictionaryUiState(
                canAutoDefine = definitionRepository != null,
                canAutoTranslate = translationRepository != null,
                canSearchImages = imageSearchRepository != null,
            ),
        )
    val uiState: StateFlow<DictionaryUiState> = _uiState.asStateFlow()

    private val _uiEvent = MutableSharedFlow<UiEvent>()
    val uiEvent: SharedFlow<UiEvent> = _uiEvent.asSharedFlow()

    private val controls = MutableStateFlow(ListControls())
    private var lastNudgeDateIso: String? = null

    init {
        viewModelScope.launch {
            combine(
                activeUser.userId.flatMapLatest { userId ->
                    dictionaryRepository.observeAll(userId.orEmpty())
                },
                controls,
            ) { words, controls ->
                val now = nowMillis()
                val zoneId = zone()
                val visible =
                    DictionaryListBuilder.build(
                        words = words,
                        query = controls.query,
                        missingDefinitionOnly = controls.missingDefinitionOnly,
                        hiddenIds = controls.hiddenIds,
                        sort = controls.sort,
                    )
                val sections = DictionaryListBuilder.sections(visible, controls.sort, now, zoneId)
                val nonHiddenWords = words.filter { it.id !in controls.hiddenIds }
                val mastery = computeVocabularyMastery(nonHiddenWords, now)
                val streakDays = computeReviewStreakDays(nonHiddenWords, now, zoneId)
                _uiState.update { state ->
                    val refreshedSelected =
                        state.selectedWord?.let { sel ->
                            words.firstOrNull { it.id == sel.id } ?: sel
                        }
                    state.copy(
                        words = words,
                        searchQuery = controls.query,
                        sort = controls.sort,
                        missingDefinitionOnly = controls.missingDefinitionOnly,
                        hiddenIds = controls.hiddenIds,
                        filteredWords = visible,
                        sections = sections,
                        dueWordCount = mastery.dueCount,
                        mastery = mastery,
                        reviewStreakDays = streakDays,
                        selectedWord = refreshedSelected,
                        isLoading = false,
                    )
                }
                if (mastery.dueCount > 0 && onDailyReviewNudge != null) {
                    val todayIso =
                        Instant
                            .ofEpochMilli(now)
                            .atZone(zoneId)
                            .toLocalDate()
                            .toString()
                    if (lastNudgeDateIso != todayIso) {
                        lastNudgeDateIso = todayIso
                        launch {
                            runCatching { onDailyReviewNudge.invoke(mastery.dueCount, todayIso) }
                        }
                    }
                }
            }.collect { }
        }
    }

    // ── List controls ────────────────────────────────────────────

    fun onSearchQueryChanged(query: String) {
        controls.update { it.copy(query = query) }
    }

    fun onSortChanged(sort: DictionarySort) {
        controls.update { it.copy(sort = sort) }
    }

    fun onMissingDefinitionFilterToggled() {
        controls.update { it.copy(missingDefinitionOnly = !it.missingDefinitionOnly) }
    }

    /** Clears the search query and the "no definition" filter (sort is a preference, it stays). */
    fun onClearFilters() {
        controls.update { it.copy(query = "", missingDefinitionOnly = false) }
    }

    // ── Add ──────────────────────────────────────────────────────

    fun onShowAddDialog() {
        _uiState.update { it.copy(showAddDialog = true, addWordText = "", addDefinitionText = "") }
    }

    fun onDismissAddDialog() {
        if (_uiState.value.isSaving) return
        _uiState.update { it.copy(showAddDialog = false, addWordText = "", addDefinitionText = "") }
    }

    fun onAddWordTextChanged(text: String) {
        _uiState.update { it.copy(addWordText = text) }
    }

    fun onAddDefinitionTextChanged(text: String) {
        _uiState.update { it.copy(addDefinitionText = text) }
    }

    fun onAddWordConfirm() {
        val state = _uiState.value
        if (state.isSaving) return
        val trimmed = state.addWordText.trim()
        if (trimmed.isBlank()) return
        val definition =
            state.addDefinitionText
                .trim()
                .takeIf { it.isNotBlank() }

        _uiState.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            try {
                val userId = activeUser.requireUserId()
                // If the user is re-adding a word that is still parked in the Undo window,
                // commit its deletion first so `exists()` does not reject it as a duplicate.
                val matchingPending =
                    _uiState.value.pendingDeletion?.takeIf {
                        it.word.trim().equals(trimmed, ignoreCase = true)
                    }
                if (matchingPending != null) {
                    commitDeletionSuspending(matchingPending, userId)
                }
                if (dictionaryRepository.exists(trimmed, userId)) {
                    _uiEvent.emit(
                        UiEvent.ShowSnackbar(
                            stringResolver.get(R.string.dictionary_duplicate, trimmed),
                        ),
                    )
                } else {
                    dictionaryRepository.save(trimmed, userId, definition).fold(
                        onSuccess = {
                            _uiEvent.emit(
                                UiEvent.ShowSnackbar(
                                    stringResolver.get(R.string.dictionary_added, trimmed),
                                    NoticeTone.SUCCESS,
                                ),
                            )
                        },
                        onFailure = { e ->
                            _uiEvent.emit(
                                UiEvent.ShowSnackbar(
                                    e.message ?: stringResolver.get(R.string.dictionary_snackbar_save_failed),
                                    NoticeTone.ERROR,
                                ),
                            )
                        },
                    )
                }
                _uiState.update {
                    it.copy(showAddDialog = false, addWordText = "", addDefinitionText = "", isSaving = false)
                }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    // ── Delete with Undo ─────────────────────────────────────────

    /**
     * Hides [word] immediately and parks it as [DictionaryUiState.pendingDeletion]; nothing is
     * written until [onCommitPendingDeletion] (snackbar timed out or the screen left). A second
     * deletion while one is pending commits the first so only one Undo is ever offered.
     */
    fun onDeleteWord(word: DictionaryWord) {
        val previous = _uiState.value.pendingDeletion
        if (previous != null && previous.id != word.id) commitDeletion(previous)
        if (_uiState.value.selectedWord?.id == word.id) clearEditor()
        controls.update { it.copy(hiddenIds = it.hiddenIds + word.id) }
        _uiState.update {
            it.copy(
                pendingDeletion = word,
                quickLookups = it.quickLookups - word.id,
            )
        }
    }

    /** Restores the pending word; no repository call was made, so nothing is lost. */
    fun onUndoDelete() {
        val word = _uiState.value.pendingDeletion ?: return
        _uiState.update { it.copy(pendingDeletion = null) }
        controls.update { it.copy(hiddenIds = it.hiddenIds - word.id) }
    }

    /**
     * Commits the pending deletion. When [wordId] is supplied (from a snackbar dismissal), only
     * commits if that exact word is still pending — guarding against stale snackbar callbacks.
     */
    fun onCommitPendingDeletion(wordId: String? = null) {
        val word = _uiState.value.pendingDeletion ?: return
        if (wordId != null && word.id != wordId) return
        commitDeletion(word)
    }

    private fun commitDeletion(word: DictionaryWord) {
        _uiState.update { if (it.pendingDeletion?.id == word.id) it.copy(pendingDeletion = null) else it }
        viewModelScope.launch {
            commitDeletionSuspending(word, activeUser.requireUserId())
        }
    }

    private suspend fun commitDeletionSuspending(
        word: DictionaryWord,
        userId: String,
    ) {
        _uiState.update { if (it.pendingDeletion?.id == word.id) it.copy(pendingDeletion = null) else it }
        val result = runCatching { dictionaryRepository.delete(word.id, userId) }
        // On success the id stays hidden: the repository flow may re-emit a beat later and the
        // row must not flash back. Ids are never reused, so keeping it costs nothing.
        val error = result.exceptionOrNull() ?: return
        if (error is CancellationException) throw error
        controls.update { it.copy(hiddenIds = it.hiddenIds - word.id) }
        _uiEvent.emit(
            UiEvent.ShowSnackbar(
                error.message ?: stringResolver.get(R.string.dictionary_snackbar_delete_failed),
                NoticeTone.ERROR,
            ),
        )
    }

    // ── Detail / edit ────────────────────────────────────────────

    /**
     * Opens the editor for [word], pre-filling the five user-authored drafts. The six evidence
     * fields are read from [word] for display only; they are never drafted or saved here.
     */
    fun onRequestEditWord(word: DictionaryWord) {
        val initialSource =
            resolveWordLanguage(
                word = word,
                manualBookSourceLanguage = word.sourceBookId?.let { resolveBookSourceLanguage?.invoke(it) },
                bookMetadataLanguage = null,
                accountSourceLanguage = defaultTranslationSourceLanguage(),
            )
        val (sourceLang, targetLang) =
            resolveSmartTranslationPair(
                detectedSource = initialSource,
                targetLanguage = defaultTranslationTargetLanguage(),
                defaultLanguage = DEFAULT_LANGUAGE,
                defaultTargetLanguage = DEFAULT_TARGET_LANGUAGE,
            )
        _uiState.update {
            it.copy(
                selectedWord = word,
                editDefinitionText = word.definition.orEmpty(),
                editTranslationText = word.translation.orEmpty(),
                editPartOfSpeechText = word.partOfSpeech.orEmpty(),
                editPhoneticText = word.phonetic.orEmpty(),
                editExampleText = word.example.orEmpty(),
                editorDefineState = LookupStatus.Idle,
                editorTranslateState = LookupStatus.Idle,
                editorTranslateSource = sourceLang,
                editorTranslateTarget = targetLang,
                showDiscardConfirm = false,
            )
        }
        val bookId = word.sourceBookId?.takeIf { it.isNotBlank() }
        if (bookId != null && resolveBookMetadataLanguage != null) {
            viewModelScope.launch {
                val (resolvedSource, resolvedTarget) = resolveTranslationPairForWord(word)
                _uiState.update { current ->
                    if (current.selectedWord?.id != word.id) return@update current
                    if (current.editorTranslateSource != sourceLang || current.editorTranslateTarget != targetLang) {
                        return@update current
                    }
                    current.copy(
                        editorTranslateSource = resolvedSource,
                        editorTranslateTarget = resolvedTarget,
                    )
                }
            }
        }
    }

    /** Close request from the editor (close icon, Cancel, back): asks first if drafts are dirty. */
    fun onRequestCloseEditor() {
        val state = _uiState.value
        if (state.isSaving) return
        if (state.hasEditChanges) {
            _uiState.update { it.copy(showDiscardConfirm = true) }
        } else {
            clearEditor()
        }
    }

    fun onKeepEditing() {
        _uiState.update { it.copy(showDiscardConfirm = false) }
    }

    /** Closes the editor and drops the drafts unconditionally. */
    fun onDismissEditDialog() {
        clearEditor()
    }

    fun onEditDefinitionTextChanged(text: String) {
        _uiState.update { it.copy(editDefinitionText = text) }
    }

    fun onEditTranslationTextChanged(text: String) {
        _uiState.update { it.copy(editTranslationText = text) }
    }

    fun onEditPartOfSpeechTextChanged(text: String) {
        _uiState.update { it.copy(editPartOfSpeechText = text) }
    }

    /** Chip shortcut: selects [preset], or clears the category when [preset] is already chosen. */
    fun onPartOfSpeechPresetToggled(preset: String) {
        _uiState.update {
            val selected = it.editPartOfSpeechText.trim().equals(preset, ignoreCase = true)
            it.copy(editPartOfSpeechText = if (selected) "" else preset)
        }
    }

    fun onEditPhoneticTextChanged(text: String) {
        _uiState.update { it.copy(editPhoneticText = text) }
    }

    fun onEditExampleTextChanged(text: String) {
        _uiState.update { it.copy(editExampleText = text) }
    }

    fun onEditorTranslateLanguagesChanged(
        sourceLanguage: String,
        targetLanguage: String,
    ) {
        _uiState.update {
            it.copy(
                editorTranslateSource = sourceLanguage,
                editorTranslateTarget = targetLanguage,
                editorTranslateState = LookupStatus.Idle,
            )
        }
    }

    /** Looks up a definition for the currently edited word and populates the editor draft. */
    fun onAutoDefineInEditor(languageOverride: String? = null) {
        val word = _uiState.value.selectedWord ?: return
        if (_uiState.value.editorDefineState is LookupStatus.Loading) return
        _uiState.update { it.copy(editorDefineState = LookupStatus.Loading) }
        viewModelScope.launch {
            val (status, _) = performDefinitionLookup(word, languageOverride)
            _uiState.update { state ->
                if (state.selectedWord?.id != word.id) return@update state
                when (status) {
                    is LookupStatus.Success -> {
                        val pos =
                            if (state.editPartOfSpeechText.isBlank() && !status.data.partOfSpeech.isNullOrBlank()) {
                                status.data.partOfSpeech
                            } else {
                                state.editPartOfSpeechText
                            }
                        state.copy(
                            editDefinitionText = status.data.definition,
                            editPartOfSpeechText = pos,
                            editorDefineState = status,
                        )
                    }
                    else -> state.copy(editorDefineState = status)
                }
            }
        }
    }

    /** Translates the currently edited word using the editor's source→target language pair. */
    fun onAutoTranslateInEditor() {
        val state = _uiState.value
        val word = state.selectedWord ?: return
        if (state.editorTranslateState is LookupStatus.Loading) return
        val source = state.editorTranslateSource
        val target = state.editorTranslateTarget
        _uiState.update { it.copy(editorTranslateState = LookupStatus.Loading) }
        viewModelScope.launch {
            val status = performTranslationLookup(word.word, source, target)
            _uiState.update { current ->
                if (current.selectedWord?.id != word.id) return@update current
                when (status) {
                    is LookupStatus.Success ->
                        current.copy(
                            editTranslationText = status.data.translation,
                            editorTranslateState = status,
                        )
                    else -> current.copy(editorTranslateState = status)
                }
            }
        }
    }

    /**
     * Saves the five user-authored fields through [DictionaryRepository.updateUserFields], which
     * cannot address an evidence column. The selected entry's quote and book reference are left
     * untouched by construction (REQ-DRE-007). An unchanged draft closes without a write.
     */
    fun onEditDefinitionConfirm() {
        val state = _uiState.value
        val word = state.selectedWord ?: return
        if (state.isSaving) return
        if (!state.hasEditChanges) {
            clearEditor()
            return
        }
        _uiState.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            dictionaryRepository
                .updateUserFields(
                    wordId = word.id,
                    userId = activeUser.requireUserId(),
                    definition = state.editDefinitionText.trimmedOrNull(),
                    partOfSpeech = state.editPartOfSpeechText.trimmedOrNull(),
                    phonetic = state.editPhoneticText.trimmedOrNull(),
                    example = state.editExampleText.trimmedOrNull(),
                    translation = state.editTranslationText.trimmedOrNull(),
                ).fold(
                    onSuccess = {
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                stringResolver.get(R.string.dictionary_snackbar_definition_saved),
                                NoticeTone.SUCCESS,
                            ),
                        )
                        clearEditor()
                    },
                    onFailure = { e ->
                        _uiState.update { it.copy(isSaving = false) }
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                e.message ?: stringResolver.get(R.string.dictionary_snackbar_save_failed),
                                NoticeTone.ERROR,
                            ),
                        )
                    },
                )
        }
    }

    private fun clearEditor() {
        _uiState.update {
            it.copy(
                selectedWord = null,
                editDefinitionText = "",
                editTranslationText = "",
                editPartOfSpeechText = "",
                editPhoneticText = "",
                editExampleText = "",
                editorDefineState = LookupStatus.Idle,
                editorTranslateState = LookupStatus.Idle,
                showDiscardConfirm = false,
                isSaving = false,
            )
        }
    }

    // ── Card quick actions (inline preview + 1-tap save) ─────────

    fun onQuickDefineWord(
        word: DictionaryWord,
        languageOverride: String? = null,
    ) {
        val existing = _uiState.value.quickLookups[word.id]
        if (existing?.definitionState is LookupStatus.Loading) return
        updateQuickLookup(word.id) {
            it.copy(
                definitionState = LookupStatus.Loading,
                definitionLanguage = languageOverride ?: it.definitionLanguage,
            )
        }
        viewModelScope.launch {
            val (status, effectiveLang) = performDefinitionLookup(word, languageOverride)
            updateQuickLookup(word.id) {
                it.copy(
                    definitionState = status,
                    definitionLanguage = effectiveLang,
                )
            }
        }
    }

    fun onQuickTranslateWord(word: DictionaryWord) {
        val existing = _uiState.value.quickLookups[word.id]
        if (existing?.translationState is LookupStatus.Loading) return
        updateQuickLookup(word.id) { it.copy(translationState = LookupStatus.Loading) }
        viewModelScope.launch {
            val (source, target) = resolveTranslationPairForWord(word)
            val status = performTranslationLookup(word.word, source, target)
            updateQuickLookup(word.id) { it.copy(translationState = status) }
        }
    }

    fun onSaveQuickDefinition(word: DictionaryWord) {
        val quick = _uiState.value.quickLookups[word.id] ?: return
        val preview = (quick.definitionState as? LookupStatus.Success)?.data ?: return
        if (quick.isSaving) return
        updateQuickLookup(word.id) { it.copy(isSaving = true) }
        viewModelScope.launch {
            val partOfSpeech = word.partOfSpeech?.takeIf { it.isNotBlank() } ?: preview.partOfSpeech
            dictionaryRepository
                .updateUserFields(
                    wordId = word.id,
                    userId = activeUser.requireUserId(),
                    definition = preview.definition,
                    partOfSpeech = partOfSpeech,
                    phonetic = word.phonetic,
                    example = word.example,
                    translation = word.translation,
                ).fold(
                    onSuccess = {
                        updateQuickLookup(word.id) {
                            it.copy(definitionState = LookupStatus.Idle, isSaving = false)
                        }
                        pruneIdleQuickLookup(word.id)
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                stringResolver.get(R.string.dictionary_snackbar_definition_saved),
                                NoticeTone.SUCCESS,
                            ),
                        )
                    },
                    onFailure = { e ->
                        updateQuickLookup(word.id) { it.copy(isSaving = false) }
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                e.message ?: stringResolver.get(R.string.dictionary_snackbar_save_failed),
                                NoticeTone.ERROR,
                            ),
                        )
                    },
                )
        }
    }

    fun onSaveQuickTranslation(word: DictionaryWord) {
        val quick = _uiState.value.quickLookups[word.id] ?: return
        val preview = (quick.translationState as? LookupStatus.Success)?.data ?: return
        if (quick.isSaving) return
        updateQuickLookup(word.id) { it.copy(isSaving = true) }
        viewModelScope.launch {
            dictionaryRepository
                .updateUserFields(
                    wordId = word.id,
                    userId = activeUser.requireUserId(),
                    definition = word.definition,
                    partOfSpeech = word.partOfSpeech,
                    phonetic = word.phonetic,
                    example = word.example,
                    translation = preview.translation,
                ).fold(
                    onSuccess = {
                        updateQuickLookup(word.id) {
                            it.copy(translationState = LookupStatus.Idle, isSaving = false)
                        }
                        pruneIdleQuickLookup(word.id)
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                stringResolver.get(R.string.dictionary_snackbar_translation_saved),
                                NoticeTone.SUCCESS,
                            ),
                        )
                    },
                    onFailure = { e ->
                        updateQuickLookup(word.id) { it.copy(isSaving = false) }
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                e.message ?: stringResolver.get(R.string.dictionary_snackbar_save_failed),
                                NoticeTone.ERROR,
                            ),
                        )
                    },
                )
        }
    }

    fun onDismissQuickLookup(wordId: String) {
        _uiState.update { it.copy(quickLookups = it.quickLookups - wordId) }
    }

    private fun updateQuickLookup(
        wordId: String,
        transform: (WordQuickLookupState) -> WordQuickLookupState,
    ) {
        _uiState.update { state ->
            val current = state.quickLookups[wordId] ?: WordQuickLookupState(wordId = wordId)
            state.copy(quickLookups = state.quickLookups + (wordId to transform(current)))
        }
    }

    private fun pruneIdleQuickLookup(wordId: String) {
        _uiState.update { state ->
            val current = state.quickLookups[wordId] ?: return@update state
            if (current.definitionState is LookupStatus.Idle && current.translationState is LookupStatus.Idle) {
                state.copy(quickLookups = state.quickLookups - wordId)
            } else {
                state
            }
        }
    }

    // ── Image Search & Visual Mnemonics ──────────────────────────

    fun onOpenImagePicker(word: DictionaryWord) {
        val repo = imageSearchRepository
        _uiState.update {
            it.copy(
                imagePicker =
                    ImagePickerState(
                        word = word,
                        searchStatus = if (repo != null) LookupStatus.Loading else LookupStatus.Idle,
                        customUrlInput = word.imageUrl.orEmpty(),
                    ),
            )
        }
        if (repo == null) return
        viewModelScope.launch {
            val lang = defaultDefinitionLanguage().ifBlank { DEFAULT_TARGET_LANGUAGE }
            val status =
                repo.search(word.word, lang).fold(
                    onSuccess = { list -> LookupStatus.Success(list.take(MAX_IMAGE_CANDIDATES)) },
                    onFailure = { e ->
                        LookupStatus.Error(
                            e.message?.takeIf { it.isNotBlank() }
                                ?: stringResolver.get(R.string.dictionary_image_search_error),
                        )
                    },
                )
            _uiState.update { state ->
                val current = state.imagePicker ?: return@update state
                if (current.word.id != word.id) return@update state
                state.copy(imagePicker = current.copy(searchStatus = status))
            }
        }
    }

    fun onDismissImagePicker() {
        if (_uiState.value.imagePicker?.isSaving == true) return
        _uiState.update { it.copy(imagePicker = null) }
    }

    fun onCustomImageUrlChanged(url: String) {
        _uiState.update { state ->
            val current = state.imagePicker ?: return@update state
            state.copy(imagePicker = current.copy(customUrlInput = url, customUrlError = null))
        }
    }

    fun onSelectImageCandidate(candidate: DictionaryImageCandidate) {
        val picker = _uiState.value.imagePicker ?: return
        if (picker.isSaving) return
        persistWordImage(
            word = picker.word,
            imageUrl = candidate.url,
            imageAttribution = candidate.attribution.ifBlank { null },
            isRemoval = false,
        )
    }

    fun onApplyCustomImageUrl() {
        val picker = _uiState.value.imagePicker ?: return
        if (picker.isSaving) return
        val trimmed = picker.customUrlInput.trim()
        if (!isValidHttpsImageUrl(trimmed)) {
            _uiState.update { state ->
                val current = state.imagePicker ?: return@update state
                state.copy(
                    imagePicker =
                        current.copy(
                            customUrlError = stringResolver.get(R.string.dictionary_image_invalid_url),
                        ),
                )
            }
            return
        }
        persistWordImage(
            word = picker.word,
            imageUrl = trimmed,
            imageAttribution = null,
            isRemoval = false,
        )
    }

    fun onRemoveImage(word: DictionaryWord) {
        if (_uiState.value.imagePicker?.isSaving == true) return
        persistWordImage(
            word = word,
            imageUrl = null,
            imageAttribution = null,
            isRemoval = true,
        )
    }

    private fun persistWordImage(
        word: DictionaryWord,
        imageUrl: String?,
        imageAttribution: String?,
        isRemoval: Boolean,
    ) {
        _uiState.update { state ->
            val current = state.imagePicker
            if (current != null && current.word.id == word.id) {
                state.copy(imagePicker = current.copy(isSaving = true))
            } else {
                state
            }
        }
        viewModelScope.launch {
            dictionaryRepository
                .updateImage(
                    wordId = word.id,
                    userId = activeUser.requireUserId(),
                    imageUrl = imageUrl,
                    imageAttribution = imageAttribution,
                ).fold(
                    onSuccess = { updatedWord ->
                        _uiState.update { state ->
                            val updatedSession =
                                state.reviewSession?.let { session ->
                                    session.copy(
                                        queue = session.queue.map { if (it.id == updatedWord.id) updatedWord else it },
                                        isImageHintVisible = if (updatedWord.imageUrl == null) false else session.isImageHintVisible,
                                    )
                                }
                            val updatedSelected =
                                if (state.selectedWord?.id == updatedWord.id) updatedWord else state.selectedWord
                            state.copy(
                                imagePicker = if (state.imagePicker?.word?.id == updatedWord.id) null else state.imagePicker,
                                selectedWord = updatedSelected,
                                reviewSession = updatedSession,
                            )
                        }
                        val msgRes =
                            if (isRemoval) {
                                R.string.dictionary_snackbar_image_removed
                            } else {
                                R.string.dictionary_snackbar_image_saved
                            }
                        _uiEvent.emit(UiEvent.ShowSnackbar(stringResolver.get(msgRes), NoticeTone.SUCCESS))
                    },
                    onFailure = { e ->
                        _uiState.update { state ->
                            val current = state.imagePicker
                            if (current != null && current.word.id == word.id) {
                                state.copy(imagePicker = current.copy(isSaving = false))
                            } else {
                                state
                            }
                        }
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                e.message ?: stringResolver.get(R.string.dictionary_snackbar_save_failed),
                                NoticeTone.ERROR,
                            ),
                        )
                    },
                )
        }
    }

    // ── Batch "Completar incompletas" Assistant ──────────────────

    fun onStartIncompleteWizard() {
        val state = _uiState.value
        val incomplete =
            state.words
                .filter { it.id !in state.hiddenIds && it.definition.isNullOrBlank() }
                .sortedByDescending { it.addedAtEpochMillis }
        if (incomplete.isEmpty()) return
        val first = incomplete.first()
        _uiState.update {
            it.copy(
                incompleteWizard =
                    IncompleteWizardState(
                        queue = incomplete,
                        currentIndex = 0,
                        definitionDraft = "",
                        translationDraft = first.translation.orEmpty(),
                        includeTranslation = true,
                        selectedImageUrl = first.imageUrl,
                        selectedImageAttribution = first.imageAttribution,
                    ),
            )
        }
        loadIncompleteWizardSuggestionsForCurrent()
    }

    fun onDismissIncompleteWizard() {
        if (_uiState.value.incompleteWizard?.isSaving == true) return
        _uiState.update { it.copy(incompleteWizard = null) }
    }

    fun onIncompleteDefinitionChanged(text: String) {
        _uiState.update { state ->
            val wizard = state.incompleteWizard ?: return@update state
            state.copy(incompleteWizard = wizard.copy(definitionDraft = text))
        }
    }

    fun onIncompleteTranslationChanged(text: String) {
        _uiState.update { state ->
            val wizard = state.incompleteWizard ?: return@update state
            state.copy(incompleteWizard = wizard.copy(translationDraft = text))
        }
    }

    fun onIncompleteIncludeTranslationToggled(include: Boolean) {
        _uiState.update { state ->
            val wizard = state.incompleteWizard ?: return@update state
            state.copy(incompleteWizard = wizard.copy(includeTranslation = include))
        }
    }

    fun onIncompleteSelectImage(candidate: DictionaryImageCandidate?) {
        _uiState.update { state ->
            val wizard = state.incompleteWizard ?: return@update state
            val deselect = candidate != null && wizard.selectedImageUrl == candidate.url
            state.copy(
                incompleteWizard =
                    wizard.copy(
                        selectedImageUrl = if (deselect) null else candidate?.url,
                        selectedImageAttribution = if (deselect) null else candidate?.attribution?.ifBlank { null },
                    ),
            )
        }
    }

    fun onIncompleteSkip() {
        val wizard = _uiState.value.incompleteWizard ?: return
        if (wizard.isSaving || wizard.isFinished) return
        advanceIncompleteWizard(savedDelta = 0)
    }

    fun onIncompleteSaveAndNext() {
        val wizard = _uiState.value.incompleteWizard ?: return
        val word = wizard.currentWord ?: return
        if (wizard.isSaving) return
        val definition = wizard.definitionDraft.trimmedOrNull()
        val translation =
            if (wizard.includeTranslation) {
                wizard.translationDraft.trimmedOrNull() ?: word.translation
            } else {
                word.translation
            }
        val imageUrl = wizard.selectedImageUrl
        val imageAttribution = wizard.selectedImageAttribution
        val suggestedPos =
            (wizard.defineStatus as? LookupStatus.Success)?.data?.partOfSpeech
        val partOfSpeech = word.partOfSpeech?.takeIf { it.isNotBlank() } ?: suggestedPos

        if (definition == null && translation == word.translation && imageUrl == word.imageUrl) {
            advanceIncompleteWizard(savedDelta = 0)
            return
        }

        _uiState.update { state ->
            val current = state.incompleteWizard ?: return@update state
            state.copy(incompleteWizard = current.copy(isSaving = true))
        }

        viewModelScope.launch {
            val userId = activeUser.requireUserId()
            val fieldsResult =
                dictionaryRepository.updateUserFields(
                    wordId = word.id,
                    userId = userId,
                    definition = definition ?: word.definition,
                    partOfSpeech = partOfSpeech,
                    phonetic = word.phonetic,
                    example = word.example,
                    translation = translation,
                )
            if (fieldsResult.isFailure) {
                _uiState.update { state ->
                    val current = state.incompleteWizard ?: return@update state
                    state.copy(incompleteWizard = current.copy(isSaving = false))
                }
                _uiEvent.emit(
                    UiEvent.ShowSnackbar(
                        fieldsResult.exceptionOrNull()?.message
                            ?: stringResolver.get(R.string.dictionary_snackbar_save_failed),
                        NoticeTone.ERROR,
                    ),
                )
                return@launch
            }
            if (imageUrl != word.imageUrl || imageAttribution != word.imageAttribution) {
                dictionaryRepository.updateImage(
                    wordId = word.id,
                    userId = userId,
                    imageUrl = imageUrl,
                    imageAttribution = imageAttribution,
                )
            }
            advanceIncompleteWizard(savedDelta = 1)
        }
    }

    private fun advanceIncompleteWizard(savedDelta: Int) {
        _uiState.update { state ->
            val wizard = state.incompleteWizard ?: return@update state
            val nextIndex = wizard.currentIndex + 1
            val nextWord = wizard.queue.getOrNull(nextIndex)
            state.copy(
                incompleteWizard =
                    wizard.copy(
                        currentIndex = nextIndex,
                        definitionDraft = "",
                        translationDraft = nextWord?.translation.orEmpty(),
                        includeTranslation = true,
                        selectedImageUrl = nextWord?.imageUrl,
                        selectedImageAttribution = nextWord?.imageAttribution,
                        defineStatus = LookupStatus.Idle,
                        translateStatus = LookupStatus.Idle,
                        imageStatus = LookupStatus.Idle,
                        isSaving = false,
                        savedCount = wizard.savedCount + savedDelta,
                    ),
            )
        }
        loadIncompleteWizardSuggestionsForCurrent()
    }

    private fun loadIncompleteWizardSuggestionsForCurrent() {
        val wizard = _uiState.value.incompleteWizard ?: return
        val word = wizard.currentWord ?: return
        val wordId = word.id

        if (definitionRepository != null) {
            _uiState.update { state ->
                val current = state.incompleteWizard ?: return@update state
                if (current.currentWord?.id != wordId) return@update state
                state.copy(incompleteWizard = current.copy(defineStatus = LookupStatus.Loading))
            }
            viewModelScope.launch {
                val (status, _) = performDefinitionLookup(word)
                _uiState.update { state ->
                    val current = state.incompleteWizard ?: return@update state
                    if (current.currentWord?.id != wordId) return@update state
                    val nextDraft =
                        if (current.definitionDraft.isBlank() && status is LookupStatus.Success) {
                            status.data.definition
                        } else {
                            current.definitionDraft
                        }
                    state.copy(
                        incompleteWizard =
                            current.copy(
                                definitionDraft = nextDraft,
                                defineStatus = status,
                            ),
                    )
                }
            }
        }

        if (translationRepository != null) {
            _uiState.update { state ->
                val current = state.incompleteWizard ?: return@update state
                if (current.currentWord?.id != wordId) return@update state
                state.copy(incompleteWizard = current.copy(translateStatus = LookupStatus.Loading))
            }
            viewModelScope.launch {
                val (source, target) = resolveTranslationPairForWord(word)
                val status = performTranslationLookup(word.word, source, target)
                _uiState.update { state ->
                    val current = state.incompleteWizard ?: return@update state
                    if (current.currentWord?.id != wordId) return@update state
                    val nextDraft =
                        if (current.translationDraft.isBlank() && status is LookupStatus.Success) {
                            status.data.translation
                        } else {
                            current.translationDraft
                        }
                    state.copy(
                        incompleteWizard =
                            current.copy(
                                translationDraft = nextDraft,
                                translateStatus = status,
                            ),
                    )
                }
            }
        }

        val imgRepo = imageSearchRepository
        if (imgRepo != null) {
            _uiState.update { state ->
                val current = state.incompleteWizard ?: return@update state
                if (current.currentWord?.id != wordId) return@update state
                state.copy(incompleteWizard = current.copy(imageStatus = LookupStatus.Loading))
            }
            viewModelScope.launch {
                val lang = defaultDefinitionLanguage().ifBlank { DEFAULT_TARGET_LANGUAGE }
                val status =
                    imgRepo.search(word.word, lang).fold(
                        onSuccess = { list -> LookupStatus.Success(list.take(MAX_IMAGE_CANDIDATES)) },
                        onFailure = { e ->
                            LookupStatus.Error(
                                e.message?.takeIf { it.isNotBlank() }
                                    ?: stringResolver.get(R.string.dictionary_image_search_error),
                            )
                        },
                    )
                _uiState.update { state ->
                    val current = state.incompleteWizard ?: return@update state
                    if (current.currentWord?.id != wordId) return@update state
                    state.copy(incompleteWizard = current.copy(imageStatus = status))
                }
            }
        }
    }

    // ── Flashcard Spaced-Repetition Review ───────────────────────

    fun onStartReview(
        includeAll: Boolean = false,
        mode: ReviewMode = ReviewMode.STANDARD,
        bookIdFilter: String? = null,
    ) {
        val state = _uiState.value
        val eligible = state.words.filter { it.id !in state.hiddenIds }
        val availableBooks = extractBookOptions(eligible)
        val queue =
            buildReviewQueue(
                words = eligible,
                nowEpochMillis = nowMillis(),
                includeAll = includeAll,
                bookIdFilter = bookIdFilter,
            )
        if (queue.isEmpty() && bookIdFilter == null) return
        _uiState.update {
            it.copy(
                reviewSession =
                    DictionaryReviewState(
                        queue = queue,
                        mode = mode,
                        selectedBookId = bookIdFilter,
                        availableBooks = availableBooks,
                        isFreePractice = includeAll,
                    ),
            )
        }
    }

    fun onReviewModeChanged(mode: ReviewMode) {
        _uiState.update { state ->
            val session = state.reviewSession ?: return@update state
            if (session.mode == mode) return@update state
            state.copy(
                reviewSession =
                    session.copy(
                        mode = mode,
                        isFlipped = false,
                        isHintVisible = false,
                        isImageHintVisible = false,
                    ),
            )
        }
    }

    fun onReviewBookFilterChanged(bookId: String?) {
        val state = _uiState.value
        val session = state.reviewSession ?: return
        if (session.selectedBookId == bookId) return
        val eligible = state.words.filter { it.id !in state.hiddenIds }
        val queue =
            buildReviewQueue(
                words = eligible,
                nowEpochMillis = nowMillis(),
                includeAll = session.isFreePractice,
                bookIdFilter = bookId,
            )
        _uiState.update {
            it.copy(
                reviewSession =
                    session.copy(
                        queue = queue,
                        currentIndex = 0,
                        selectedBookId = bookId,
                        availableBooks = extractBookOptions(eligible),
                        isFlipped = false,
                        isHintVisible = false,
                        isImageHintVisible = false,
                        inlineDefineState = LookupStatus.Idle,
                        inlineTranslateState = LookupStatus.Idle,
                        isSavingInlineLookup = false,
                    ),
            )
        }
    }

    fun onToggleImageHint() {
        _uiState.update { state ->
            val session = state.reviewSession ?: return@update state
            state.copy(reviewSession = session.copy(isImageHintVisible = !session.isImageHintVisible))
        }
    }

    fun onToggleAutoSpeak() {
        _uiState.update { state ->
            val session = state.reviewSession ?: return@update state
            state.copy(reviewSession = session.copy(autoSpeak = !session.autoSpeak))
        }
    }

    fun onExitReview() {
        _uiState.update { it.copy(reviewSession = null) }
    }

    fun onRevealHint() {
        _uiState.update { state ->
            val session = state.reviewSession ?: return@update state
            state.copy(reviewSession = session.copy(isHintVisible = true))
        }
    }

    fun onFlipCard() {
        _uiState.update { state ->
            val session = state.reviewSession ?: return@update state
            if (session.isFinished || session.isSubmittingRating) return@update state
            state.copy(reviewSession = session.copy(isFlipped = !session.isFlipped))
        }
    }

    fun onRevealAnswer() {
        _uiState.update { state ->
            val session = state.reviewSession ?: return@update state
            if (session.isFinished || session.isSubmittingRating) return@update state
            state.copy(reviewSession = session.copy(isFlipped = true))
        }
    }

    fun onRateCurrentCard(rating: ReviewRating) {
        val session = _uiState.value.reviewSession ?: return
        val word = session.currentWord ?: return
        if (session.isSubmittingRating) return

        _uiState.update { state ->
            val current = state.reviewSession ?: return@update state
            state.copy(reviewSession = current.copy(isSubmittingRating = true))
        }

        viewModelScope.launch {
            dictionaryRepository
                .recordReview(word.id, activeUser.requireUserId(), rating)
                .fold(
                    onSuccess = { updatedWord ->
                        _uiState.update { state ->
                            val current = state.reviewSession ?: return@update state
                            val nextQueue =
                                if (rating == ReviewRating.AGAIN) {
                                    current.queue + updatedWord
                                } else {
                                    current.queue
                                }
                            val rememberedDelta = if (rating != ReviewRating.AGAIN) 1 else 0
                            state.copy(
                                reviewSession =
                                    current.copy(
                                        queue = nextQueue,
                                        currentIndex = current.currentIndex + 1,
                                        isFlipped = false,
                                        isHintVisible = false,
                                        isImageHintVisible = false,
                                        totalReviewed = current.totalReviewed + 1,
                                        rememberedCount = current.rememberedCount + rememberedDelta,
                                        isSubmittingRating = false,
                                        inlineDefineState = LookupStatus.Idle,
                                        inlineDefineLanguage = null,
                                        inlineTranslateState = LookupStatus.Idle,
                                        isSavingInlineLookup = false,
                                    ),
                            )
                        }
                    },
                    onFailure = { e ->
                        _uiState.update { state ->
                            val current = state.reviewSession ?: return@update state
                            state.copy(reviewSession = current.copy(isSubmittingRating = false))
                        }
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                e.message ?: stringResolver.get(R.string.dictionary_review_error_save),
                                NoticeTone.ERROR,
                            ),
                        )
                    },
                )
        }
    }

    fun onReviewDefineCurrentWord(languageOverride: String? = null) {
        val session = _uiState.value.reviewSession ?: return
        val word = session.currentWord ?: return
        if (session.inlineDefineState is LookupStatus.Loading) return
        _uiState.update { state ->
            val current = state.reviewSession ?: return@update state
            state.copy(
                reviewSession =
                    current.copy(
                        inlineDefineState = LookupStatus.Loading,
                        inlineDefineLanguage = languageOverride ?: current.inlineDefineLanguage,
                    ),
            )
        }
        viewModelScope.launch {
            val (status, effectiveLang) = performDefinitionLookup(word, languageOverride)
            _uiState.update { state ->
                val current = state.reviewSession ?: return@update state
                if (current.currentWord?.id != word.id) return@update state
                state.copy(
                    reviewSession =
                        current.copy(
                            inlineDefineState = status,
                            inlineDefineLanguage = effectiveLang,
                        ),
                )
            }
        }
    }

    fun onReviewTranslateCurrentWord() {
        val session = _uiState.value.reviewSession ?: return
        val word = session.currentWord ?: return
        if (session.inlineTranslateState is LookupStatus.Loading) return
        _uiState.update { state ->
            val current = state.reviewSession ?: return@update state
            state.copy(reviewSession = current.copy(inlineTranslateState = LookupStatus.Loading))
        }
        viewModelScope.launch {
            val (source, target) = resolveTranslationPairForWord(word)
            val status = performTranslationLookup(word.word, source, target)
            _uiState.update { state ->
                val current = state.reviewSession ?: return@update state
                if (current.currentWord?.id != word.id) return@update state
                state.copy(reviewSession = current.copy(inlineTranslateState = status))
            }
        }
    }

    fun onReviewSaveDefinition() {
        val session = _uiState.value.reviewSession ?: return
        val word = session.currentWord ?: return
        val preview = (session.inlineDefineState as? LookupStatus.Success)?.data ?: return
        if (session.isSavingInlineLookup) return
        _uiState.update { state ->
            val current = state.reviewSession ?: return@update state
            state.copy(reviewSession = current.copy(isSavingInlineLookup = true))
        }
        viewModelScope.launch {
            val partOfSpeech = word.partOfSpeech?.takeIf { it.isNotBlank() } ?: preview.partOfSpeech
            dictionaryRepository
                .updateUserFields(
                    wordId = word.id,
                    userId = activeUser.requireUserId(),
                    definition = preview.definition,
                    partOfSpeech = partOfSpeech,
                    phonetic = word.phonetic,
                    example = word.example,
                    translation = word.translation,
                ).fold(
                    onSuccess = { updatedWord ->
                        _uiState.update { state ->
                            val current = state.reviewSession ?: return@update state
                            val updatedQueue =
                                current.queue.map { if (it.id == updatedWord.id) updatedWord else it }
                            state.copy(
                                reviewSession =
                                    current.copy(
                                        queue = updatedQueue,
                                        inlineDefineState = LookupStatus.Idle,
                                        isSavingInlineLookup = false,
                                    ),
                            )
                        }
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                stringResolver.get(R.string.dictionary_snackbar_definition_saved),
                                NoticeTone.SUCCESS,
                            ),
                        )
                    },
                    onFailure = { e ->
                        _uiState.update { state ->
                            val current = state.reviewSession ?: return@update state
                            state.copy(reviewSession = current.copy(isSavingInlineLookup = false))
                        }
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                e.message ?: stringResolver.get(R.string.dictionary_snackbar_save_failed),
                                NoticeTone.ERROR,
                            ),
                        )
                    },
                )
        }
    }

    fun onReviewSaveTranslation() {
        val session = _uiState.value.reviewSession ?: return
        val word = session.currentWord ?: return
        val preview = (session.inlineTranslateState as? LookupStatus.Success)?.data ?: return
        if (session.isSavingInlineLookup) return
        _uiState.update { state ->
            val current = state.reviewSession ?: return@update state
            state.copy(reviewSession = current.copy(isSavingInlineLookup = true))
        }
        viewModelScope.launch {
            dictionaryRepository
                .updateUserFields(
                    wordId = word.id,
                    userId = activeUser.requireUserId(),
                    definition = word.definition,
                    partOfSpeech = word.partOfSpeech,
                    phonetic = word.phonetic,
                    example = word.example,
                    translation = preview.translation,
                ).fold(
                    onSuccess = { updatedWord ->
                        _uiState.update { state ->
                            val current = state.reviewSession ?: return@update state
                            val updatedQueue =
                                current.queue.map { if (it.id == updatedWord.id) updatedWord else it }
                            state.copy(
                                reviewSession =
                                    current.copy(
                                        queue = updatedQueue,
                                        inlineTranslateState = LookupStatus.Idle,
                                        isSavingInlineLookup = false,
                                    ),
                            )
                        }
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                stringResolver.get(R.string.dictionary_snackbar_translation_saved),
                                NoticeTone.SUCCESS,
                            ),
                        )
                    },
                    onFailure = { e ->
                        _uiState.update { state ->
                            val current = state.reviewSession ?: return@update state
                            state.copy(reviewSession = current.copy(isSavingInlineLookup = false))
                        }
                        _uiEvent.emit(
                            UiEvent.ShowSnackbar(
                                e.message ?: stringResolver.get(R.string.dictionary_snackbar_save_failed),
                                NoticeTone.ERROR,
                            ),
                        )
                    },
                )
        }
    }

    fun onContinuePracticing() {
        val due = _uiState.value.dueWordCount
        onStartReview(includeAll = due == 0)
    }

    // ── Shared lookup helpers ────────────────────────────────────

    private suspend fun resolveLanguageForWord(word: DictionaryWord): String? {
        val bookId = word.sourceBookId?.trim()?.takeIf { it.isNotEmpty() }
        val manualBookLang = bookId?.let { runCatching { resolveBookSourceLanguage?.invoke(it) }.getOrNull() }
        val metadataLang =
            if (manualBookLang.isNullOrBlank() && bookId != null) {
                runCatching { resolveBookMetadataLanguage?.invoke(bookId) }.getOrNull()
            } else {
                null
            }
        return resolveWordLanguage(
            word = word,
            manualBookSourceLanguage = manualBookLang,
            bookMetadataLanguage = metadataLang,
            accountSourceLanguage = defaultTranslationSourceLanguage(),
        )
    }

    private suspend fun resolveTranslationPairForWord(word: DictionaryWord): Pair<String, String> {
        val detectedSource = resolveLanguageForWord(word)
        return resolveSmartTranslationPair(
            detectedSource = detectedSource,
            targetLanguage = defaultTranslationTargetLanguage(),
            defaultLanguage = DEFAULT_LANGUAGE,
            defaultTargetLanguage = DEFAULT_TARGET_LANGUAGE,
        )
    }

    private suspend fun performDefinitionLookup(
        word: DictionaryWord,
        languageOverride: String? = null,
    ): Pair<LookupStatus<DefinitionLookupPreview>, String> {
        val readerLanguage = defaultDefinitionLanguage().ifBlank { DEFAULT_LANGUAGE }
        val resolvedWordLang =
            languageOverride?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
                ?: resolveLanguageForWord(word)
        val effectiveLang = resolvedWordLang ?: readerLanguage

        val repo =
            definitionRepository
                ?: return LookupStatus.Error(stringResolver.get(R.string.dictionary_lookup_error_generic)) to effectiveLang
        val trimmed = word.word.trim()
        if (trimmed.isEmpty()) {
            return LookupStatus.Error(stringResolver.get(R.string.dictionary_lookup_not_found)) to effectiveLang
        }

        // 1. Exact lookup with resolved word language (or reader language if unknown)
        var result =
            repo.define(
                DefinitionRequest(
                    word = trimmed,
                    readerLanguage = readerLanguage,
                    wordLanguage = WordLanguage.known(effectiveLang),
                ),
            )

        // 2. Inflection / lemma fallback (up to 3 candidates) when empty & not offline
        if (result.isEmpty && result.failure?.code != DefinitionErrorCode.NETWORK) {
            val candidates = lemmaCandidates(trimmed, effectiveLang).take(MAX_LEMMA_ATTEMPTS)
            for (candidate in candidates) {
                val attempt =
                    repo.define(
                        DefinitionRequest(
                            word = candidate,
                            readerLanguage = readerLanguage,
                            wordLanguage = WordLanguage.known(effectiveLang),
                        ),
                    )
                if (attempt.failure?.code == DefinitionErrorCode.NETWORK) {
                    result = attempt
                    break
                }
                if (!attempt.isEmpty) {
                    result = attempt
                    break
                }
            }
        }

        // 3. Final fallback to WordLanguage.unknown() when no manual override was forced
        if (result.isEmpty &&
            languageOverride.isNullOrBlank() &&
            result.failure?.code != DefinitionErrorCode.NETWORK
        ) {
            val fallbackResult =
                repo.define(
                    DefinitionRequest(
                        word = trimmed,
                        readerLanguage = readerLanguage,
                        wordLanguage = WordLanguage.unknown(),
                    ),
                )
            if (!fallbackResult.isEmpty || fallbackResult.failure != null) {
                result = fallbackResult
            }
        }

        return mapDefinitionResult(result, trimmed, effectiveLang) to effectiveLang
    }

    private fun mapDefinitionResult(
        result: DefinitionResult,
        originalWord: String,
        resolvedWordLanguage: String,
    ): LookupStatus<DefinitionLookupPreview> {
        val failure = result.failure
        if (failure != null) {
            val msg =
                when (failure.code) {
                    DefinitionErrorCode.NETWORK -> stringResolver.get(R.string.dictionary_lookup_error_network)
                    else -> stringResolver.get(R.string.dictionary_lookup_error_generic)
                }
            return LookupStatus.Error(msg)
        }
        val first = result.definitions.firstOrNull()
        if (first == null) {
            return LookupStatus.Error(stringResolver.get(R.string.dictionary_lookup_not_found))
        }
        val matched =
            result.word
                .trim()
                .takeIf { it.isNotEmpty() && !it.equals(originalWord.trim(), ignoreCase = true) }
        val lang = result.wordLanguage.trim().ifBlank { resolvedWordLanguage }
        return LookupStatus.Success(
            DefinitionLookupPreview(
                definition = first.text.trim(),
                partOfSpeech = first.partOfSpeech?.trim()?.takeIf { it.isNotEmpty() },
                source = result.source,
                attribution = result.attribution,
                isTranslatedGloss = result.source == DefinitionSource.Translated,
                matchedWord = matched,
                wordLanguage = lang,
            ),
        )
    }

    private suspend fun performTranslationLookup(
        word: String,
        sourceLanguage: String,
        targetLanguage: String,
    ): LookupStatus<TranslationLookupPreview> {
        val repo =
            translationRepository
                ?: return LookupStatus.Error(stringResolver.get(R.string.dictionary_translate_error_generic))
        val trimmed = word.trim()
        if (trimmed.isEmpty()) {
            return LookupStatus.Error(stringResolver.get(R.string.dictionary_translate_no_result))
        }
        if (sourceLanguage.equals(targetLanguage, ignoreCase = true)) {
            return LookupStatus.Error(stringResolver.get(R.string.dictionary_translate_same_language))
        }
        return when (val outcome = repo.translate(trimmed, sourceLanguage, targetLanguage)) {
            is TranslationOutcome.Translated ->
                LookupStatus.Success(
                    TranslationLookupPreview(
                        translation = outcome.text.trim(),
                        sourceLanguage = sourceLanguage,
                        targetLanguage = targetLanguage,
                    ),
                )
            TranslationOutcome.NoTranslation ->
                LookupStatus.Error(stringResolver.get(R.string.dictionary_translate_no_result))
            TranslationOutcome.Offline ->
                LookupStatus.Error(stringResolver.get(R.string.dictionary_translate_offline))
            is TranslationOutcome.Error ->
                LookupStatus.Error(
                    outcome.message.ifBlank { stringResolver.get(R.string.dictionary_translate_error_generic) },
                )
        }
    }

    private fun resolveDefaultTranslationPair(): Pair<String, String> {
        val target =
            defaultTranslationTargetLanguage()
                .trim()
                .lowercase(Locale.ROOT)
                .ifBlank { DEFAULT_TARGET_LANGUAGE }
        val configuredSource =
            defaultTranslationSourceLanguage()
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotBlank() && !it.equals(target, ignoreCase = true) }
        val source =
            configuredSource ?: if (target == DEFAULT_LANGUAGE) DEFAULT_TARGET_LANGUAGE else DEFAULT_LANGUAGE
        return source to target
    }

    private fun extractBookOptions(words: List<DictionaryWord>): List<ReviewBookOption> =
        words
            .mapNotNull { word ->
                val id = word.sourceBookId?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val title = word.sourceBookTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                ReviewBookOption(bookId = id, bookTitle = title)
            }.distinctBy { it.bookId }
            .sortedBy { it.bookTitle.lowercase(Locale.getDefault()) }

    private fun isValidHttpsImageUrl(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) &&
            url.length > "https://".length &&
            url.none { it.isWhitespace() }

    private fun String.trimmedOrNull(): String? = trim().takeIf { it.isNotBlank() }

    companion object {
        fun factory(
            dictionaryRepository: DictionaryRepository,
            activeUser: ActiveUserProvider,
            stringResolver: StringResolver,
            nowMillis: () -> Long,
            zone: () -> ZoneId,
        ): DictionaryViewModel =
            DictionaryViewModel(
                dictionaryRepository = dictionaryRepository,
                activeUser = activeUser,
                stringResolver = stringResolver,
                nowMillis = nowMillis,
                zone = zone,
            )

        private const val DEFAULT_LANGUAGE = "en"
        private const val DEFAULT_TARGET_LANGUAGE = "es"
        private const val MAX_IMAGE_CANDIDATES = 6
        private const val MAX_LEMMA_ATTEMPTS = 3
    }
}
