package com.nexo.data.local.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.nexo.data.local.entity.CollectionBookEntity
import com.nexo.data.local.entity.CollectionEntity
import kotlinx.coroutines.flow.Flow

data class CollectionWithCount(
    val id: String,
    val name: String,
    val color: String?,
    @ColumnInfo(name = "book_count")
    val bookCount: Int,
)

@Dao
interface CollectionDao {
    @Query(
        "SELECT c.id AS id, c.name AS name, c.color AS color, COUNT(b.id) AS book_count FROM collections c " +
            "LEFT JOIN collection_books cb ON cb.collection_id = c.id AND cb.user_id = :userId AND cb.deleted_at IS NULL " +
            "LEFT JOIN books b ON b.id = cb.book_id AND b.user_id = :userId AND b.deleted_at IS NULL " +
            "WHERE c.user_id = :userId AND c.deleted_at IS NULL " +
            "GROUP BY c.id ORDER BY c.name COLLATE NOCASE ASC, c.created_at ASC",
    )
    fun observeWithCounts(userId: String): Flow<List<CollectionWithCount>>

    @Query(
        "SELECT cb.collection_id FROM collection_books cb " +
            "JOIN collections c ON c.id = cb.collection_id AND c.deleted_at IS NULL " +
            "WHERE cb.user_id = :userId AND cb.book_id = :bookId AND cb.deleted_at IS NULL",
    )
    fun observeCollectionIdsForBook(
        bookId: String,
        userId: String,
    ): Flow<List<String>>

    @Query(
        "SELECT cb.book_id FROM collection_books cb " +
            "JOIN collections c ON c.id = cb.collection_id AND c.deleted_at IS NULL " +
            "WHERE cb.user_id = :userId AND cb.collection_id = :collectionId AND cb.deleted_at IS NULL " +
            "ORDER BY cb.added_at DESC",
    )
    fun observeBookIds(
        collectionId: String,
        userId: String,
    ): Flow<List<String>>

    @Query("SELECT * FROM collections WHERE id = :id AND user_id = :userId LIMIT 1")
    suspend fun getCollection(
        id: String,
        userId: String,
    ): CollectionEntity?

    @Query("SELECT * FROM collection_books WHERE collection_id = :collectionId AND book_id = :bookId AND user_id = :userId LIMIT 1")
    suspend fun getMembership(
        collectionId: String,
        bookId: String,
        userId: String,
    ): CollectionBookEntity?

    @Upsert
    suspend fun upsertCollection(collection: CollectionEntity)

    @Upsert
    suspend fun upsertMembership(membership: CollectionBookEntity)

    @Query("DELETE FROM collection_books WHERE collection_id = :collectionId AND user_id = :userId")
    suspend fun deleteMembershipsOf(
        collectionId: String,
        userId: String,
    )

    @Query("DELETE FROM collections WHERE id = :id AND user_id = :userId")
    suspend fun deleteCollection(
        id: String,
        userId: String,
    )

    @Query("DELETE FROM collection_books WHERE collection_id = :collectionId AND book_id = :bookId AND user_id = :userId")
    suspend fun deleteMembership(
        collectionId: String,
        bookId: String,
        userId: String,
    )
}
