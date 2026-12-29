package com.nexo.presentation.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nexo.data.storage.CoverStorage
import com.nexo.domain.cover.BookCoverEnricher
import com.nexo.domain.cover.FindBookCoverResult
import com.nexo.domain.event.UiEvent
import com.nexo.domain.metadata.parseChipList
import com.nexo.domain.metadata.sanitizeChipList
import com.nexo.domain.metadata.sanitizeChipValue
import com.nexo.domain.model.Book
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Maximum number of genre values the editor accepts (REQ-data-model-8). */
internal const val MAX_GENRES = 5

/** Maximum number of tag values the editor accepts (REQ-data-model-8). */
internal const val MAX_TAGS = 10

/**
 * Sanitizes a whole chip list: strips commas, trims, dedupes case-insensitively,
 * and caps at [max] (REQ-data-model-8 — "input con coma se normaliza; duplicados
 * se colapsan"; UI limits 5 genres / 10 tags).
 */

/**
 * Form state for the full-screen edit-metadata editor (design A9ymv).
 *
 * [genres] and [tags] are held as lists while editing; they are serialized to
 * comma-separated TEXT on save (the encoding used by [Book.genre]/[Book.tags]).
 */
data class EditBookMetadataUiState(
    val book: Book? = null,
    val isLoading: Boolean = true,
    val title: String = "",
    val author: String = "",
    val description: String = "",
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val language: String? = null,
    val publisher: String = "",
    val publishedDate: String? = null,
    val coverUri: Uri? = null,
    val coverBytes: ByteArray? = null,
    val coverRefreshKey: Int = 0,
    val isSaving: Boolean = false,
    val isRefreshing: Boolean = false,
    val isFindingCover: Boolean = false,
) {
    /**
     * Whether the form differs from the stored book. Compared against the same
     * normalisation the form was seeded with (chip lists sanitised, nulls as
     * empty strings), so merely opening the screen never reads as an edit.
     * Drives the Save button and the discard-changes prompt on back.
     */
    val hasChanges: Boolean
        get() {
            val stored = book ?: return false
            return coverBytes != null ||
                title != stored.title ||
                author != stored.author.orEmpty() ||
                description != stored.description.orEmpty() ||
                publisher != stored.publisher.orEmpty() ||
                language != stored.language ||
                publishedDate != stored.publishedDate ||
                genres != sanitizeChipList(parseChipList(stored.genre), MAX_GENRES) ||
                tags != sanitizeChipList(parseChipList(stored.tags), MAX_TAGS)
        }
}

/**
 * Loads a book by id, exposes an editable form derived from it, sanitizes
 * genre/tag input (commas stripped, trim, dedupe, caps 5/10), and persists on
 * save via [LibraryRepository.updateBookMetadata] — saving the cover first when
 * a new one was picked, emitting a snackbar and invoking [onSaved] on success.
 *
 * The legacy edit-dialog logic moved here (design D3 — the dialog, its
 * `LibraryDialogs` branch, and the `BookActionStateHolder` edit state are
 * removed; this ViewModel is their replacement).
 */
class EditBookMetadataViewModel(
    private val bookId: String,
    private val libraryRepository: LibraryRepository,
    private val activeUser: ActiveUserProvider,
    private val coverStorage: CoverStorage,
    private val savedMessage: String,
    private val saveFailedMessage: String,
    private val refreshNoneMessage: String = "",
    private val refreshFailedMessage: String = "",
    private val coverUpdatedMessage: String = "",
    private val coverNotFoundMessage: String = "",
    private val coverLookupFailedMessage: String = "",
    private val bookCoverEnricher: BookCoverEnricher? = null,
    private val onSaved: () -> Unit = {},
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : ViewModel() {
    val canFindCover: Boolean
        get() = bookCoverEnricher != null
    private val _uiState = MutableStateFlow(EditBookMetadataUiState())
    val uiState: StateFlow<EditBookMetadataUiState> = _uiState.asStateFlow()

    private val _uiEvent = MutableSharedFlow<UiEvent>(extraBufferCapacity = 1)

    /** One-shot UI events (snackbars) emitted by save. */
    val uiEvent: SharedFlow<UiEvent> = _uiEvent.asSharedFlow()

    /** `true` once the form has been seeded from the loaded book. */
    private var seeded = false

    init {
        viewModelScope.launch {
            activeUser.userId
                .flatMapLatest { userId ->
                    libraryRepository.observeBookById(bookId, userId.orEmpty())
                }.collect { book ->
                    if (book == null) {
                        _uiState.update { it.copy(isLoading = false) }
                        return@collect
                    }
                    if (!seeded) {
                        seeded = true
                        _uiState.update {
                            it.copy(
                                book = book,
                                isLoading = false,
                                title = book.title,
                                author = book.author.orEmpty(),
                                description = book.description.orEmpty(),
                                genres = sanitizeChipList(parseChipList(book.genre), MAX_GENRES),
                                tags = sanitizeChipList(parseChipList(book.tags), MAX_TAGS),
                                language = book.language,
                                publisher = book.publisher.orEmpty(),
                                publishedDate = book.publishedDate,
                            )
                        }
                    } else {
                        _uiState.update { it.copy(book = book, isLoading = false) }
                    }
                }
        }
    }

    fun onTitleChange(value: String) = _uiState.update { it.copy(title = value) }

    fun onAuthorChange(value: String) = _uiState.update { it.copy(author = value) }

    fun onDescriptionChange(value: String) = _uiState.update { it.copy(description = value) }

    fun onPublisherChange(value: String) = _uiState.update { it.copy(publisher = value) }

    fun onLanguageChange(value: String) = _uiState.update { it.copy(language = value) }

    fun onPublishedDateChange(value: String?) = _uiState.update { it.copy(publishedDate = value) }

    /** Registers a newly picked cover (preview uri + bytes read from the picker). */
    fun onCoverSelected(
        uri: Uri?,
        bytes: ByteArray?,
    ) = _uiState.update { it.copy(coverUri = uri, coverBytes = bytes) }

    /** Adds a genre value after sanitization; ignores duplicates and over-cap input. */
    fun onGenreAdd(value: String) {
        val clean = sanitizeChipValue(value) ?: return
        val genres = _uiState.value.genres
        if (genres.size >= MAX_GENRES) return
        if (genres.any { it.equals(clean, ignoreCase = true) }) return
        _uiState.update { it.copy(genres = genres + clean) }
    }

    /** Removes the given genre value, if present. */
    fun onGenreRemove(value: String) = _uiState.update { it.copy(genres = it.genres.filterNot { v -> v.equals(value, ignoreCase = true) }) }

    /** Adds a tag value after sanitization; ignores duplicates and over-cap input. */
    fun onTagAdd(value: String) {
        val clean = sanitizeChipValue(value) ?: return
        val tags = _uiState.value.tags
        if (tags.size >= MAX_TAGS) return
        if (tags.any { it.equals(clean, ignoreCase = true) }) return
        _uiState.update { it.copy(tags = tags + clean) }
    }

    /** Removes the given tag value, if present. */
    fun onTagRemove(value: String) = _uiState.update { it.copy(tags = it.tags.filterNot { v -> v.equals(value, ignoreCase = true) }) }

    /**
     * Persists the form: saves a new cover (when picked), updates metadata via
     * [LibraryRepository.updateBookMetadata] (which also queues the outbox
     * UPDATE, REQ-data-model-6), emits a success/error snackbar, and calls
     * [onSaved] on success so the host navigates back.
     */
    fun save() {
        val current = _uiState.value
        val book = current.book ?: return
        if (current.isSaving) return
        _uiState.update { it.copy(isSaving = true) }

        viewModelScope.launch(mainDispatcher) {
            val coverPath =
                current.coverBytes?.let { bytes ->
                    coverStorage.saveCover(bookId = book.id, coverBytes = bytes).getOrNull()
                } ?: book.coverPath

            val result =
                libraryRepository.updateBookMetadata(
                    bookId = book.id,
                    userId = activeUser.requireUserId(),
                    title = current.title.trim().ifBlank { book.title },
                    author = current.author.trim().ifBlank { null },
                    description = current.description.trim().ifBlank { null },
                    coverPath = coverPath,
                    genre = current.genres.joinToString(", ").ifBlank { null },
                    language = current.language?.trim()?.ifBlank { null },
                    publisher = current.publisher.trim().ifBlank { null },
                    tags = current.tags.joinToString(", ").ifBlank { null },
                    publishedDate = current.publishedDate,
                )

            _uiState.update { it.copy(isSaving = false) }

            result.fold(
                onSuccess = {
                    _uiEvent.tryEmit(
                        UiEvent.ShowSnackbar(savedMessage),
                    )
                    onSaved()
                },
                onFailure = { error ->
                    _uiEvent.tryEmit(
                        UiEvent.ShowSnackbar(
                            error.message ?: saveFailedMessage,
                        ),
                    )
                },
            )
        }
    }

    /**
     * The manual counterpart of import-time enrichment: re-asks the metadata
     * addons for this book, bypassing the response cache, and writes whatever
     * they could contribute into the row's blanks ([LibraryRepository.refreshLibraryMetadata]).
     *
     * Only the fields the merge can fill are copied back into the form, and only
     * where the form is blank — the reader's unsaved edits are never replaced.
     * The snackbar distinguishes "something was filled" from "the addons had
     * nothing to add"; a failure is reported, never thrown.
     */
    fun refreshMetadata() {
        val book = _uiState.value.book ?: return
        if (_uiState.value.isRefreshing || _uiState.value.isSaving) return
        _uiState.update { it.copy(isRefreshing = true) }

        viewModelScope.launch(mainDispatcher) {
            val userId = activeUser.requireUserId()
            val result = libraryRepository.refreshLibraryMetadata(book.id, userId)
            _uiState.update { it.copy(isRefreshing = false) }

            result.fold(
                onSuccess = { changed ->
                    if (changed) {
                        libraryRepository.getBookById(book.id, userId)?.let(::fillBlankFields)
                        _uiEvent.tryEmit(
                            UiEvent.ShowSnackbar(savedMessage),
                        )
                    } else {
                        _uiEvent.tryEmit(
                            UiEvent.ShowSnackbar(refreshNoneMessage),
                        )
                    }
                },
                onFailure = {
                    _uiEvent.tryEmit(
                        UiEvent.ShowSnackbar(refreshFailedMessage),
                    )
                },
            )
        }
    }

    /**
     * Queries Open Library for a cover matching the current draft title/author
     * and ISBN, persists it immediately into cover storage + Room, and triggers
     * a preview refresh with clear snackbar feedback.
     */
    fun findCover() {
        val enricher = bookCoverEnricher ?: return
        val current = _uiState.value
        val book = current.book ?: return
        if (current.isFindingCover || current.isSaving || activeUser.isAnonymous()) return
        _uiState.update { it.copy(isFindingCover = true) }

        viewModelScope.launch(mainDispatcher) {
            val result =
                try {
                    enricher.findAndSaveCover(
                        bookId = book.id,
                        userId = activeUser.requireUserId(),
                        title = current.title.trim().ifBlank { book.title },
                        author = current.author.trim().ifBlank { book.author },
                        isbn13 = book.isbn13,
                    )
                } finally {
                    _uiState.update { it.copy(isFindingCover = false) }
                }

            result.fold(
                onSuccess = { outcome ->
                    when (outcome) {
                        is FindBookCoverResult.Updated -> {
                            _uiState.update { state ->
                                state.copy(
                                    coverUri = null,
                                    coverBytes = null,
                                    coverRefreshKey = state.coverRefreshKey + 1,
                                )
                            }
                            _uiEvent.tryEmit(UiEvent.ShowSnackbar(coverUpdatedMessage))
                        }
                        FindBookCoverResult.NotFound -> {
                            _uiEvent.tryEmit(UiEvent.ShowSnackbar(coverNotFoundMessage))
                        }
                    }
                },
                onFailure = {
                    _uiEvent.tryEmit(UiEvent.ShowSnackbar(coverLookupFailedMessage))
                },
            )
        }
    }

    /** Fill-only form update: a blank field takes the refreshed row, an edited one keeps its value. */
    private fun fillBlankFields(fresh: Book) =
        _uiState.update { state ->
            state.copy(
                description = state.description.ifBlank { fresh.description.orEmpty() },
                publisher = state.publisher.ifBlank { fresh.publisher.orEmpty() },
                publishedDate = state.publishedDate ?: fresh.publishedDate,
                language = state.language ?: fresh.language,
                genres = state.genres.ifEmpty { sanitizeChipList(parseChipList(fresh.genre), MAX_GENRES) },
                tags = state.tags.ifEmpty { sanitizeChipList(parseChipList(fresh.tags), MAX_TAGS) },
            )
        }

    class Factory(
        private val bookId: String,
        private val libraryRepository: LibraryRepository,
        private val activeUser: ActiveUserProvider,
        private val coverStorage: CoverStorage,
        private val savedMessage: String,
        private val saveFailedMessage: String,
        private val refreshNoneMessage: String = "",
        private val refreshFailedMessage: String = "",
        private val coverUpdatedMessage: String = "",
        private val coverNotFoundMessage: String = "",
        private val coverLookupFailedMessage: String = "",
        private val bookCoverEnricher: BookCoverEnricher? = null,
        private val onSaved: () -> Unit = {},
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            EditBookMetadataViewModel(
                bookId = bookId,
                libraryRepository = libraryRepository,
                activeUser = activeUser,
                coverStorage = coverStorage,
                savedMessage = savedMessage,
                saveFailedMessage = saveFailedMessage,
                refreshNoneMessage = refreshNoneMessage,
                refreshFailedMessage = refreshFailedMessage,
                coverUpdatedMessage = coverUpdatedMessage,
                coverNotFoundMessage = coverNotFoundMessage,
                coverLookupFailedMessage = coverLookupFailedMessage,
                bookCoverEnricher = bookCoverEnricher,
                onSaved = onSaved,
            ) as T
    }
}
