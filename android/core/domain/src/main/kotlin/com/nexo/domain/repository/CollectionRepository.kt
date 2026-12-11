package com.nexo.domain.repository

import com.nexo.domain.model.BookCollection
import kotlinx.coroutines.flow.Flow

interface CollectionRepository {
    fun observeCollections(userId: String): Flow<List<BookCollection>>

    fun observeCollectionIdsForBook(
        bookId: String,
        userId: String,
    ): Flow<Set<String>>

    fun observeBookIds(
        collectionId: String,
        userId: String,
    ): Flow<List<String>>

    /** Returns the new collection's id, or null when [name] is blank. */
    suspend fun create(
        name: String,
        color: String?,
        userId: String,
    ): String?

    suspend fun rename(
        collectionId: String,
        name: String,
        userId: String,
    )

    suspend fun delete(
        collectionId: String,
        userId: String,
    )

    suspend fun addBook(
        collectionId: String,
        bookId: String,
        userId: String,
    )

    suspend fun removeBook(
        collectionId: String,
        bookId: String,
        userId: String,
    )
}
