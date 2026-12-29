package com.nexo.data.remote.catalog

import com.nexo.data.epub.sniffImageMime
import com.nexo.data.storage.CoverStorage
import com.nexo.domain.cover.BookCoverEnricher
import com.nexo.domain.cover.FindBookCoverResult
import com.nexo.domain.repository.LibraryRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.Locale

/** Narrow binary image fetcher for cover enrichment; easily faked in unit tests. */
interface RemoteCoverDownloader {
    suspend fun download(url: String): ByteArray?
}

/**
 * HTTPS-only, host-allowlisted, size-bounded cover image downloader over the
 * shared catalog [HttpClient]. Validates image magic bytes and rejects 1x1
 * placeholder images (such as Open Library's 43-byte transparent GIF).
 */
class KtorRemoteCoverDownloader(
    private val client: HttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RemoteCoverDownloader {
    override suspend fun download(url: String): ByteArray? =
        withContext(ioDispatcher) {
            if (!CoverImageValidator.isAllowedCoverUrl(url)) return@withContext null
            try {
                var downloaded: ByteArray? = null
                client
                    .prepareGet(url) {
                        header(HttpHeaders.Accept, REMOTE_COVER_ACCEPT)
                    }.execute { response ->
                        val finalUrl = response.request.url.toString()
                        if (!response.status.isSuccess()) return@execute
                        if (!CoverImageValidator.isAllowedCoverUrl(finalUrl)) return@execute

                        val declaredLen = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                        if (declaredLen != null && declaredLen > CoverImageValidator.MAX_COVER_BYTES) {
                            return@execute
                        }

                        val buffer = ByteArray(STREAM_BUFFER_BYTES)
                        val out = ByteArrayOutputStream()
                        val channel = response.bodyAsChannel()
                        while (true) {
                            val read = channel.readAvailable(buffer, 0, buffer.size)
                            if (read == -1) break
                            if (read > 0) {
                                if (out.size().toLong() + read.toLong() > CoverImageValidator.MAX_COVER_BYTES) {
                                    return@execute
                                }
                                out.write(buffer, 0, read)
                            }
                        }
                        val bytes = out.toByteArray()
                        if (CoverImageValidator.isValidCoverImageBytes(bytes)) {
                            downloaded = bytes
                        }
                    }
                downloaded
            } catch (err: CancellationException) {
                throw err
            } catch (_: Throwable) {
                null
            }
        }

    private companion object {
        const val REMOTE_COVER_ACCEPT = "image/jpeg, image/png, image/webp, image/gif, image/*;q=0.8"
        const val STREAM_BUFFER_BYTES = 8192
    }
}

/** Pure URL + magic-bytes + dimension guard for downloaded remote cover images. */
object CoverImageValidator {
    const val MAX_COVER_BYTES: Long = 10L * 1024L * 1024L
    const val MIN_COVER_BYTES: Int = 256

    private const val MIN_IMAGE_DIMENSION = 2
    private const val GIF_HEADER_MIN_LEN = 10
    private const val PNG_IHDR_MIN_LEN = 24
    private const val BYTE_MASK = 0xFF
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24

    private val ALLOWED_HOSTS =
        setOf(
            "covers.openlibrary.org",
            "openlibrary.org",
            "archive.org",
            "books.google.com",
            "www.gutenberg.org",
            "standardebooks.org",
        )

    fun isAllowedCoverUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return false
        return host in ALLOWED_HOSTS || host.endsWith(".archive.org")
    }

    fun isValidCoverImageBytes(bytes: ByteArray): Boolean {
        if (bytes.size < MIN_COVER_BYTES || bytes.size.toLong() > MAX_COVER_BYTES) return false
        val (ext, _) = sniffImageMime(bytes) ?: return false
        return when (ext) {
            "gif" -> hasMinimumGifDimensions(bytes)
            "png" -> hasMinimumPngDimensions(bytes)
            "jpg", "webp" -> true
            else -> false
        }
    }

    private fun hasMinimumGifDimensions(bytes: ByteArray): Boolean {
        if (bytes.size < GIF_HEADER_MIN_LEN) return false
        val width =
            (bytes[GIF_WIDTH_LO_OFFSET].toInt() and BYTE_MASK) or
                ((bytes[GIF_WIDTH_HI_OFFSET].toInt() and BYTE_MASK) shl SHIFT_8)
        val height =
            (bytes[GIF_HEIGHT_LO_OFFSET].toInt() and BYTE_MASK) or
                ((bytes[GIF_HEIGHT_HI_OFFSET].toInt() and BYTE_MASK) shl SHIFT_8)
        return width >= MIN_IMAGE_DIMENSION && height >= MIN_IMAGE_DIMENSION
    }

    private fun hasMinimumPngDimensions(bytes: ByteArray): Boolean {
        if (bytes.size < PNG_IHDR_MIN_LEN) return false
        val width = readInt32BE(bytes, PNG_WIDTH_OFFSET)
        val height = readInt32BE(bytes, PNG_HEIGHT_OFFSET)
        return width >= MIN_IMAGE_DIMENSION && height >= MIN_IMAGE_DIMENSION
    }

    private fun readInt32BE(
        data: ByteArray,
        offset: Int,
    ): Int =
        ((data[offset].toInt() and BYTE_MASK) shl SHIFT_24) or
            ((data[offset + 1].toInt() and BYTE_MASK) shl SHIFT_16) or
            ((data[offset + 2].toInt() and BYTE_MASK) shl SHIFT_8) or
            (data[offset + 3].toInt() and BYTE_MASK)

    private const val GIF_WIDTH_LO_OFFSET = 6
    private const val GIF_WIDTH_HI_OFFSET = 7
    private const val GIF_HEIGHT_LO_OFFSET = 8
    private const val GIF_HEIGHT_HI_OFFSET = 9
    private const val PNG_WIDTH_OFFSET = 16
    private const val PNG_HEIGHT_OFFSET = 20
}

/**
 * Production [BookCoverEnricher]: queries [OpenLibraryDataSource] for candidate
 * cover URLs (ISBN + title/author), downloads and validates the first real
 * image, writes it into [CoverStorage], and updates the book's `coverPath` in
 * [LibraryRepository].
 */
class OpenLibraryCoverEnricher(
    private val openLibraryDataSource: OpenLibraryDataSource,
    private val downloader: RemoteCoverDownloader,
    private val coverStorage: CoverStorage,
    private val libraryRepository: LibraryRepository,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) : BookCoverEnricher {
    override suspend fun findAndSaveCover(
        bookId: String,
        userId: String,
        title: String,
        author: String?,
        isbn13: String?,
    ): Result<FindBookCoverResult> =
        runCatching {
            val candidates =
                openLibraryDataSource.searchCoverCandidates(
                    OpenLibraryCoverSearchQuery(
                        title = title,
                        author = author,
                        isbn13 = isbn13,
                    ),
                )
            if (candidates.isEmpty()) return@runCatching FindBookCoverResult.NotFound

            val attempts = maxAttempts.coerceAtLeast(1)
            for (coverUrl in candidates.take(attempts)) {
                val bytes = downloader.download(coverUrl) ?: continue
                if (!CoverImageValidator.isValidCoverImageBytes(bytes)) continue
                val savedPath = coverStorage.saveCover(bookId = bookId, coverBytes = bytes).getOrThrow()
                val current =
                    libraryRepository.getBookById(bookId = bookId, userId = userId)
                        ?: throw IllegalStateException("Book $bookId not found")
                libraryRepository
                    .updateBookMetadata(
                        bookId = current.id,
                        userId = userId,
                        title = current.title,
                        author = current.author,
                        description = current.description,
                        coverPath = savedPath,
                        genre = current.genre,
                        language = current.language,
                        publisher = current.publisher,
                        tags = current.tags,
                        publishedDate = current.publishedDate,
                    ).getOrThrow()
                return@runCatching FindBookCoverResult.Updated(savedPath)
            }

            FindBookCoverResult.NotFound
        }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 4
    }
}
