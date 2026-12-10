package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.domain.model.BookCollection
import com.nexo.domain.repository.CollectionRepository
import com.nexo.domain.session.ActiveUserProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class CollectionsUiState(
    val collections: List<BookCollection> = emptyList(),
    val openCollectionId: String? = null,
    val openBookIds: Set<String> = emptySet(),
    val sheetBookId: String? = null,
    val sheetMemberOf: Set<String> = emptySet(),
    val collectionToRename: BookCollection? = null,
    val collectionToDelete: BookCollection? = null,
) {
    val openCollection: BookCollection? get() = collections.firstOrNull { it.id == openCollectionId }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CollectionsViewModel
    @Inject
    constructor(
        private val repository: CollectionRepository,
        private val activeUser: ActiveUserProvider,
    ) : ViewModel() {
        private val openId = MutableStateFlow<String?>(null)
        private val sheetBook = MutableStateFlow<String?>(null)
        private val renameTarget = MutableStateFlow<BookCollection?>(null)
        private val deleteTarget = MutableStateFlow<BookCollection?>(null)

        private val collections =
            activeUser.userId.flatMapLatest { repository.observeCollections(it.orEmpty()) }
        private val openBookIds =
            combine(activeUser.userId, openId) { user, id -> user to id }.flatMapLatest { (user, id) ->
                if (id == null) flowOf(emptyList()) else repository.observeBookIds(id, user.orEmpty())
            }
        private val sheetMemberOf =
            combine(activeUser.userId, sheetBook) { user, id -> user to id }.flatMapLatest { (user, id) ->
                if (id == null) flowOf(emptySet()) else repository.observeCollectionIdsForBook(id, user.orEmpty())
            }

        val uiState: StateFlow<CollectionsUiState> =
            combine(
                combine(collections, openId, openBookIds) { all, id, ids -> Triple(all, id, ids.toSet()) },
                combine(sheetBook, sheetMemberOf) { book, member -> book to member },
                combine(renameTarget, deleteTarget) { rename, delete -> rename to delete },
            ) { (all, id, ids), (book, member), (rename, delete) ->
                CollectionsUiState(
                    collections = all,
                    openCollectionId = id?.takeIf { open -> all.any { it.id == open } },
                    openBookIds = ids,
                    sheetBookId = book,
                    sheetMemberOf = member,
                    collectionToRename = rename,
                    collectionToDelete = delete,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), CollectionsUiState())

        fun open(collectionId: String) = openId.update { collectionId }

        fun closeCollection() = openId.update { null }

        fun showAddSheet(bookId: String) = sheetBook.update { bookId }

        fun dismissAddSheet() = sheetBook.update { null }

        fun requestRename(collection: BookCollection) = renameTarget.update { collection }

        fun dismissRename() = renameTarget.update { null }

        fun requestDelete(collection: BookCollection) = deleteTarget.update { collection }

        fun dismissDelete() = deleteTarget.update { null }

        fun setMembership(
            collectionId: String,
            add: Boolean,
        ) {
            val bookId = sheetBook.value ?: return
            viewModelScope.launch {
                val userId = activeUser.requireUserId()
                if (add) repository.addBook(collectionId, bookId, userId) else repository.removeBook(collectionId, bookId, userId)
            }
        }

        /** Creates a collection; when the add sheet is open the book goes straight into it. */
        fun create(name: String) {
            val bookId = sheetBook.value
            viewModelScope.launch {
                val userId = activeUser.requireUserId()
                val id = repository.create(name, null, userId) ?: return@launch
                if (bookId != null) repository.addBook(id, bookId, userId)
            }
        }

        fun confirmRename(name: String) {
            val target = renameTarget.value ?: return
            renameTarget.update { null }
            viewModelScope.launch { repository.rename(target.id, name, activeUser.requireUserId()) }
        }

        fun confirmDelete() {
            val target = deleteTarget.value ?: return
            deleteTarget.update { null }
            if (openId.value == target.id) openId.update { null }
            viewModelScope.launch { repository.delete(target.id, activeUser.requireUserId()) }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
