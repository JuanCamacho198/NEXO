package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.R
import com.nexo.domain.event.NoticeTone
import com.nexo.domain.event.UiEvent
import com.nexo.domain.model.DictionaryWord
import com.nexo.domain.repository.DictionaryRepository
import com.nexo.domain.session.ActiveUserProvider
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
import java.time.ZoneId

data class DictionaryUiState(
    val words: List<DictionaryWord> = emptyList(),
    val searchQuery: String = "",
    val filteredWords: List<DictionaryWord> = emptyList(),
    val sections: List<DictionarySection> = emptyList(),
    val sort: DictionarySort = DictionarySort.RECENT,
    val missingDefinitionOnly: Boolean = false,
    val isLoading: Boolean = true,
    /** Word removed from the list but not yet deleted: the Undo snackbar is still showing. */
    val pendingDeletion: DictionaryWord? = null,
    /** Pending (undoable) and in-flight deletions excluded from [totalWordCount] and the list. */
    val hiddenIds: Set<String> = emptySet(),
    val showAddDialog: Boolean = false,
    val addWordText: String = "",
    val addDefinitionText: String = "",
    val selectedWord: DictionaryWord? = null,
    val editDefinitionText: String = "",
    val editPartOfSpeechText: String = "",
    val editPhoneticText: String = "",
    val editExampleText: String = "",
    val showDiscardConfirm: Boolean = false,
    val isSaving: Boolean = false,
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
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : ViewModel() {
    private val _uiState = MutableStateFlow(DictionaryUiState())
    val uiState: StateFlow<DictionaryUiState> = _uiState.asStateFlow()

    private val _uiEvent = MutableSharedFlow<UiEvent>()
    val uiEvent: SharedFlow<UiEvent> = _uiEvent.asSharedFlow()

    private val controls = MutableStateFlow(ListControls())

    init {
        viewModelScope.launch {
            combine(
                activeUser.userId.flatMapLatest { userId ->
                    dictionaryRepository.observeAll(userId.orEmpty())
                },
                controls,
            ) { words, controls ->
                val visible =
                    DictionaryListBuilder.build(
                        words = words,
                        query = controls.query,
                        missingDefinitionOnly = controls.missingDefinitionOnly,
                        hiddenIds = controls.hiddenIds,
                        sort = controls.sort,
                    )
                val sections = DictionaryListBuilder.sections(visible, controls.sort, nowMillis(), zone())
                _uiState.update {
                    it.copy(
                        words = words,
                        searchQuery = controls.query,
                        sort = controls.sort,
                        missingDefinitionOnly = controls.missingDefinitionOnly,
                        hiddenIds = controls.hiddenIds,
                        filteredWords = visible,
                        sections = sections,
                        isLoading = false,
                    )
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
        _uiState.update { it.copy(pendingDeletion = word) }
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
     * Opens the editor for [word], pre-filling the four user-authored drafts. The six evidence
     * fields are read from [word] for display only; they are never drafted or saved here.
     */
    fun onRequestEditWord(word: DictionaryWord) {
        _uiState.update {
            it.copy(
                selectedWord = word,
                editDefinitionText = word.definition.orEmpty(),
                editPartOfSpeechText = word.partOfSpeech.orEmpty(),
                editPhoneticText = word.phonetic.orEmpty(),
                editExampleText = word.example.orEmpty(),
                showDiscardConfirm = false,
            )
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

    /**
     * Saves the four user-authored fields through [DictionaryRepository.updateUserFields], which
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
                editPartOfSpeechText = "",
                editPhoneticText = "",
                editExampleText = "",
                showDiscardConfirm = false,
                isSaving = false,
            )
        }
    }

    private fun String.trimmedOrNull(): String? = trim().takeIf { it.isNotBlank() }
}
