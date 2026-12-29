package com.nexo.data.webarticle

import com.nexo.domain.model.Book
import com.nexo.domain.model.BookImportRequest
import com.nexo.domain.model.DuplicateBookException
import com.nexo.domain.model.WEB_ARTICLE_SOURCE_ADDON_PREFIX
import com.nexo.domain.model.encodeWebArticleSourceAddonId
import com.nexo.domain.repository.LibraryRepository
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
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.min

/**
 * Orchestrates the full Android "Save web article" pipeline:
 * 1. Fetch HTML or direct PDF over strict SSRF-guarded HTTPS via [WebArticleFetcher].
 * 2. For direct PDFs (`application/pdf` or `%PDF-` magic bytes, cap 50 MiB), persist
 *    and import straight into [LibraryRepository.importBookFromPdf].
 * 3. For HTML pages, extract readable XHTML and metadata via [WebArticleExtractor]
 *    (with JSON-LD `articleBody` and `<link rel="amphtml">` fallbacks for SPA/JS sites).
 * 4. Optionally download offline cover + inline images within strict budgets
 *    (max 10 MiB total, 2 MiB/image, 25 images, non-fatal failures).
 * 5. Package into canonical EPUB 3 via [WebArticleEpubPackager].
 * 6. Persist under `booksDir/{userId}/` and register via [ImportEpubBookUseCase]
 *    with `sourceAddonId = "web-article:<minutes>"` and `sourceItemId = sourceUrl`
 *    so the article inherits SHA-256 deduplication, Room storage, cover caching,
 *    reading-time badges, "Articles" filtering, highlights, TTS, and cloud sync.
 */
class WebArticleRepositoryImpl(
    private val fetcher: WebArticleFetcher,
    private val importEpubBookUseCase: ImportEpubBookUseCase,
    private val booksDir: File,
    private val libraryRepository: LibraryRepository? = null,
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
                when (val resource = fetcher.fetchArticleOrPdf(request.url)) {
                    is FetchedWebResource.Pdf -> {
                        val (file, result) = saveDirectPdf(userId, resource)
                        persistedFile = file
                        result.fold(
                            onSuccess = { book ->
                                committed = true
                                Result.success(book)
                            },
                            onFailure = { error -> Result.failure(mapImportFailure(error)) },
                        )
                    }
                    is FetchedWebResource.Html -> {
                        val article = extractWithAmpFallback(resource.html, resource.finalUrl)
                        val (file, result) = saveExtractedArticle(userId, article, request.includeImages)
                        persistedFile = file
                        result.fold(
                            onSuccess = { book ->
                                committed = true
                                Result.success(book)
                            },
                            onFailure = { error -> Result.failure(mapImportFailure(error)) },
                        )
                    }
                }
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

    private suspend fun extractWithAmpFallback(
        html: String,
        finalUrl: String,
    ): ExtractedWebArticle =
        try {
            WebArticleExtractor.extract(html, finalUrl)
        } catch (primaryError: WebArticleException) {
            if (primaryError.code != WebArticleErrorCode.NO_READABLE_CONTENT) throw primaryError
            val ampUrl = WebArticleExtractor.findAmpHtmlUrl(html, finalUrl) ?: throw primaryError
            val ampPage =
                try {
                    fetcher.fetchHtml(ampUrl)
                } catch (ampError: WebArticleException) {
                    if (ampError.code == WebArticleErrorCode.BLOCKED_ADDRESS) throw ampError
                    throw primaryError
                }
            val ampArticle = WebArticleExtractor.extract(ampPage.html, ampPage.finalUrl)
            // Keep canonical article URL so "Open original source" opens the canonical page.
            ampArticle.copy(sourceUrl = finalUrl)
        }

    private suspend fun saveExtractedArticle(
        userId: String,
        article: ExtractedWebArticle,
        includeImages: Boolean,
    ): Pair<File, Result<Book>> {
        val (downloadedImages, coverImage) =
            if (includeImages) {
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
        val targetFile = uniqueTargetFile(ownerBooksDir, article.title, article.sourceUrl, extension = "epub")
        targetFile.writeBytes(epubBytes)

        val importResult =
            importEpubBookUseCase(
                userId = userId,
                request =
                    BookImportRequest(
                        sourcePath = targetFile.absolutePath,
                        fallbackTitle = article.title,
                        sourceAddonId = encodeWebArticleSourceAddonId(article.estimatedReadMinutes),
                        sourceItemId = article.sourceUrl,
                    ),
                inputStreamProvider = { targetFile.inputStream() },
            )
        return targetFile to importResult
    }

    private suspend fun saveDirectPdf(
        userId: String,
        pdf: FetchedWebResource.Pdf,
    ): Pair<File, Result<Book>> {
        val repo =
            libraryRepository
                ?: throw WebArticleException(
                    code = WebArticleErrorCode.IMPORT_FAILED,
                    message = "PDF import repository is not configured",
                )
        val fallbackTitle = derivePdfFallbackTitle(pdf.suggestedFileName, pdf.finalUrl)
        val ownerBooksDir = File(booksDir, userId).apply { mkdirs() }
        val targetFile = uniqueTargetFile(ownerBooksDir, fallbackTitle, pdf.finalUrl, extension = "pdf")
        targetFile.writeBytes(pdf.bytes)

        val importResult =
            repo.importBookFromPdf(
                userId = userId,
                request =
                    BookImportRequest(
                        sourcePath = targetFile.absolutePath,
                        fallbackTitle = fallbackTitle,
                        sourceAddonId = WEB_ARTICLE_SOURCE_ADDON_PREFIX,
                        sourceItemId = pdf.finalUrl,
                    ),
                file = targetFile,
            )
        return targetFile to importResult
    }

    private fun derivePdfFallbackTitle(
        suggestedFileName: String?,
        finalUrl: String,
    ): String {
        val rawName =
            suggestedFileName
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.takeIf { it.isNotBlank() }
                ?: runCatching {
                    val path = URI(finalUrl).rawPath.orEmpty()
                    val lastSegment = path.substringAfterLast('/')
                    URLDecoder.decode(lastSegment, Charsets.UTF_8.name())
                }.getOrNull()?.takeIf { it.isNotBlank() }
        if (rawName != null) {
            val cleaned =
                rawName
                    .removeSuffix(".pdf")
                    .removeSuffix(".PDF")
                    .replace(PDF_TITLE_SEPARATOR_REGEX, " ")
                    .trim()
            if (cleaned.isNotEmpty()) return cleaned
        }
        return runCatching { URI(finalUrl).host?.removePrefix("www.") }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "Document"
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
        extension: String,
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

        val base = File(ownerBooksDir, "web-$slug-$urlHash.$extension")
        if (!base.exists()) return base

        var suffix = 2
        while (true) {
            val candidate = File(ownerBooksDir, "web-$slug-$urlHash-$suffix.$extension")
            if (!candidate.exists()) return candidate
            suffix++
        }
    }

    private companion object {
        const val MAX_SLUG_LENGTH = 48
        const val HASH_PREFIX_BYTES = 6
        val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
        val PDF_TITLE_SEPARATOR_REGEX = Regex("""[_\-+]+""")
    }
}
