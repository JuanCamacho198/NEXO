package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nexo.domain.cover.BookCoverEnricher
import com.nexo.domain.cover.FindBookCoverResult
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookCollection
import com.nexo.domain.model.ReadingProgress
import com.nexo.domain.model.ReadingStatus
import com.nexo.domain.repository.CollectionRepository
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

/** One-shot outcomes from the 1-tap Open Library cover lookup on book detail. */
sealed interface BookDetailCoverEvent {
    data object Updated : BookDetailCoverEvent

    data object NotFound : BookDetailCoverEvent

    data object Failed : BookDetailCoverEvent
}

data class BookDetailUiState(
    val book: Book? = null,
    val readingProgress: ReadingProgress? = null,
    val progressBlock: ProgressBlockState = ProgressBlockState.NotStarted,
    val allCollections: List<BookCollection> = emptyList(),
    val memberOf: Set<String> = emptySet(),
    val isLoading: Boolean = true,
    val removed: Boolean = false,
    val isFindingCover: Boolean = false,
) {
    val bookCollections: List<BookCollection> get() = allCollections.filter { it.id in memberOf }
}

@OptIn(ExperimentalCoroutinesApi::class)
class BookDetailViewModel(
    private val bookId: String,
    private val libraryRepository: LibraryRepository,
    private val collectionRepository: CollectionRepository,
    private val activeUser: ActiveUserProvider,
    private val spineHrefs: suspend (Book) -> List<String> = ::readEpubSpineHrefs,
    private val bookCoverEnricher: BookCoverEnricher? = null,
) : ViewModel() {
    private var cachedSpine: List<String>? = null

    private val findingCoverFlow = MutableStateFlow(false)
    private val _uiState = MutableStateFlow(BookDetailUiState())
    val uiState: StateFlow<BookDetailUiState> = _uiState.asStateFlow()

    private val _coverEvents = MutableSharedFlow<BookDetailCoverEvent>(extraBufferCapacity = 1)
    val coverEvents: SharedFlow<BookDetailCoverEvent> = _coverEvents.asSharedFlow()

    val canFindCover: Boolean
        get() = bookCoverEnricher != null

    init {
        viewModelScope.launch {
            activeUser.userId
                .flatMapLatest { userId ->
                    val id = userId.orEmpty()
                    val detailFlow =
                        combine(
                            libraryRepository.observeBookById(bookId, id),
                            libraryRepository.observeProgressForBook(bookId, id),
                            libraryRepository.observeReadingTimeByBook(id),
                            collectionRepository.observeCollections(id),
                            collectionRepository.observeCollectionIdsForBook(bookId, id),
                        ) { book, progress, timeByBook, collections, memberOf ->
                            BookDetailUiState(
                                book = book,
                                readingProgress = progress,
                                progressBlock =
                                    if (book == null) {
                                        ProgressBlockState.NotStarted
                                    } else {
                                        progressBlockState(book, progress, timeByBook[bookId], currentChapter(book, progress))
                                    },
                                allCollections = collections,
                                memberOf = memberOf,
                                isLoading = false,
                                removed = _uiState.value.removed,
                            )
                        }
                    combine(detailFlow, findingCoverFlow) { state, finding ->
                        state.copy(isFindingCover = finding)
                    }
                }.collect { state ->
                    _uiState.value = state
                }
        }
    }

    private suspend fun currentChapter(
        book: Book,
        progress: ReadingProgress?,
    ): Int? {
        val locator = progress?.locatorJson?.takeIf { it.isNotBlank() } ?: return null
        val total = book.chapterCount?.takeIf { it > 0 } ?: return null
        val spine = cachedSpine ?: spineHrefs(book).also { cachedSpine = it }
        return if (spine.size == total) chapterNumberFor(spine, locator) else null
    }

    fun updateRating(rating: Int?) {
        viewModelScope.launch {
            libraryRepository.setRating(bookId, activeUser.requireUserId(), rating)
        }
    }

    fun updateStatus(status: ReadingStatus?) {
        viewModelScope.launch {
            libraryRepository.setStatus(bookId, activeUser.requireUserId(), status)
        }
    }

    fun updateFavorite(favorite: Boolean) {
        viewModelScope.launch {
            libraryRepository.setFavorite(bookId, activeUser.requireUserId(), favorite)
        }
    }

    fun toggleCollection(
        collection: BookCollection,
        add: Boolean,
    ) {
        viewModelScope.launch {
            val userId = activeUser.requireUserId()
            if (add) {
                collectionRepository.addBook(collection.id, bookId, userId)
            } else {
                collectionRepository.removeBook(collection.id, bookId, userId)
            }
        }
    }

    fun createCollection(name: String) {
        viewModelScope.launch {
            val userId = activeUser.requireUserId()
            collectionRepository.create(name, null, userId)?.let { collectionRepository.addBook(it, bookId, userId) }
        }
    }

    fun findCover() {
        val enricher = bookCoverEnricher ?: return
        val book = _uiState.value.book ?: return
        if (findingCoverFlow.value || activeUser.isAnonymous()) return
        findingCoverFlow.value = true
        viewModelScope.launch {
            val result =
                try {
                    enricher.findAndSaveCover(
                        bookId = book.id,
                        userId = activeUser.requireUserId(),
                        title = book.title,
                        author = book.author,
                        isbn13 = book.isbn13,
                    )
                } finally {
                    findingCoverFlow.value = false
                }
            result.fold(
                onSuccess = { outcome ->
                    _coverEvents.tryEmit(
                        when (outcome) {
                            is FindBookCoverResult.Updated -> BookDetailCoverEvent.Updated
                            FindBookCoverResult.NotFound -> BookDetailCoverEvent.NotFound
                        },
                    )
                },
                onFailure = {
                    _coverEvents.tryEmit(BookDetailCoverEvent.Failed)
                },
            )
        }
    }

    fun removeFromLibrary() {
        viewModelScope.launch {
            libraryRepository
                .deleteBookLocalOnly(bookId, activeUser.requireUserId())
                .onSuccess { _uiState.value = _uiState.value.copy(removed = true) }
        }
    }

    class Factory(
        private val bookId: String,
        private val libraryRepository: LibraryRepository,
        private val collectionRepository: CollectionRepository,
        private val activeUser: ActiveUserProvider,
        private val bookCoverEnricher: BookCoverEnricher? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            BookDetailViewModel(
                bookId = bookId,
                libraryRepository = libraryRepository,
                collectionRepository = collectionRepository,
                activeUser = activeUser,
                bookCoverEnricher = bookCoverEnricher,
            ) as T
    }
}
