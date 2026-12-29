package com.nexo.data.webarticle

import com.nexo.domain.model.Book
import com.nexo.domain.model.BookImportRequest
import com.nexo.domain.model.DuplicateBookException
import com.nexo.domain.usecase.ImportEpubBookUseCase
import com.nexo.domain.webarticle.SaveWebArticleRequest
import com.nexo.domain.webarticle.WebArticleErrorCode
import com.nexo.domain.webarticle.WebArticleException
import com.nexo.domain.webarticle.WebArticleRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.min

/**
 * Orchestrates the full Android "Save web article" pipeline:
 * 1. Fetch HTML over strict SSRF-guarded HTTPS via [WebArticleFetcher].
 * 2. Extract readable XHTML and metadata via [WebArticleExtractor].
 * 3. Optionally download offline cover + inline images within strict budgets
 *    (max 10 MiB total, 2 MiB/image, 25 images, non-fatal failures).
 * 4. Package into canonical EPUB 3 via [WebArticleEpubPackager].
 * 5. Persist under `booksDir/{userId}/` and register via [ImportEpubBookUseCase]
 *    so the article inherits SHA-256 deduplication, Room storage, cover caching,
 *    highlights, TTS, and cloud sync.
 */
class WebArticleRepositoryImpl(
    private val fetcher: WebArticleFetcher,
    private val importEpubBookUseCase: ImportEpubBookUseCase,
    private val booksDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : WebArticleRepository {
    override suspend fun saveArticle(
        userId: String,
        request: SaveWebArticleRequest,
    ): Result<Book> =
        withContext(ioDispatcher) {
            var persistedFile: File? = null
            var committed = false
            try {
                val page = fetcher.fetchHtml(request.url)
                val article = WebArticleExtractor.extract(page.html, page.finalUrl)

                val (downloadedImages, coverImage) =
                    if (request.includeImages) {
                        fetchArticleImages(article)
                    } else {
                        emptyMap<String, FetchedImageAsset>() to null
                    }

                val epubBytes =
                    WebArticleEpubPackager.packageToBytes(
                        article = article,
                        downloadedImages = downloadedImages,
                        coverImage = coverImage,
                    )

                val ownerBooksDir = File(booksDir, userId).apply { mkdirs() }
                val targetFile = uniqueTargetFile(ownerBooksDir, article.title, article.sourceUrl)
                persistedFile = targetFile
                targetFile.writeBytes(epubBytes)

                val importResult =
                    importEpubBookUseCase(
                        userId = userId,
                        request =
                            BookImportRequest(
                                sourcePath = targetFile.absolutePath,
                                fallbackTitle = article.title,
                            ),
                        inputStreamProvider = { targetFile.inputStream() },
                    )

                importResult.fold(
                    onSuccess = { book ->
                        committed = true
                        Result.success(book)
                    },
                    onFailure = { error ->
                        Result.failure(mapImportFailure(error))
                    },
                )
            } catch (err: CancellationException) {
                throw err
            } catch (err: WebArticleException) {
                Result.failure(err)
            } catch (err: Throwable) {
                Result.failure(
                    WebArticleException(
                        code = WebArticleErrorCode.IMPORT_FAILED,
                        message = err.message ?: "Failed to save web article",
                        cause = err,
                    ),
                )
            } finally {
                if (!committed) {
                    persistedFile?.delete()
                }
            }
        }

    private suspend fun fetchArticleImages(
        article: ExtractedWebArticle,
    ): Pair<Map<String, FetchedImageAsset>, FetchedImageAsset?> {
        var remainingBudget = WebArticleFetcher.MAX_TOTAL_IMAGE_BYTES
        var fetchedCount = 0
        val images = linkedMapOf<String, FetchedImageAsset>()

        var coverAsset: FetchedImageAsset? = null
        val coverUrl = article.coverImageUrl
        if (!coverUrl.isNullOrBlank() && remainingBudget > 0) {
            val maxForCover = min(WebArticleFetcher.MAX_IMAGE_BYTES, remainingBudget)
            val downloaded = fetcher.fetchImage(coverUrl, maxBytes = maxForCover)
            if (downloaded != null) {
                coverAsset = downloaded
                remainingBudget -= downloaded.bytes.size
                fetchedCount++
                if (coverUrl in article.imageUrls) {
                    images[coverUrl] = downloaded
                }
            }
        }

        for (imageUrl in article.imageUrls) {
            if (fetchedCount >= WebArticleFetcher.MAX_IMAGES || remainingBudget <= 0) break
            if (images.containsKey(imageUrl)) continue

            val maxForImage = min(WebArticleFetcher.MAX_IMAGE_BYTES, remainingBudget)
            val downloaded = fetcher.fetchImage(imageUrl, maxBytes = maxForImage)
            if (downloaded != null) {
                images[imageUrl] = downloaded
                remainingBudget -= downloaded.bytes.size
                fetchedCount++
            }
        }

        return images to coverAsset
    }

    private fun mapImportFailure(error: Throwable): WebArticleException =
        when (error) {
            is WebArticleException -> error
            is DuplicateBookException ->
                WebArticleException(
                    code = WebArticleErrorCode.ALREADY_SAVED,
                    message = error.message ?: "Article already in library",
                    existingBookId = error.existingBookId,
                    cause = error,
                )
            else ->
                WebArticleException(
                    code = WebArticleErrorCode.IMPORT_FAILED,
                    message = error.message ?: "Failed to import packaged web article",
                    cause = error,
                )
        }

    private fun uniqueTargetFile(
        ownerBooksDir: File,
        title: String,
        sourceUrl: String,
    ): File {
        val slug =
            title
                .lowercase(Locale.US)
                .replace(NON_ALNUM_REGEX, "-")
                .trim('-')
                .take(MAX_SLUG_LENGTH)
                .ifEmpty { "article" }
        val urlHash =
            MessageDigest
                .getInstance("SHA-256")
                .digest(sourceUrl.toByteArray(Charsets.UTF_8))
                .take(HASH_PREFIX_BYTES)
                .joinToString("") { byte -> String.format(Locale.US, "%02x", byte) }

        val base = File(ownerBooksDir, "web-$slug-$urlHash.epub")
        if (!base.exists()) return base

        var suffix = 2
        while (true) {
            val candidate = File(ownerBooksDir, "web-$slug-$urlHash-$suffix.epub")
            if (!candidate.exists()) return candidate
            suffix++
        }
    }

    private companion object {
        const val MAX_SLUG_LENGTH = 48
        const val HASH_PREFIX_BYTES = 6
        val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
    }
}
