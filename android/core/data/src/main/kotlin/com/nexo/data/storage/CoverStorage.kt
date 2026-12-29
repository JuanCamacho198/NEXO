package com.nexo.data.storage

interface CoverStorage {
    suspend fun saveCover(
        bookId: String,
        coverBytes: ByteArray,
    ): Result<String>

    suspend fun saveGeneratedCover(
        bookId: String,
        coverBytes: ByteArray,
    ): Result<String> = saveCover(bookId, coverBytes)

    suspend fun deleteCover(bookId: String): Result<Unit>
}
