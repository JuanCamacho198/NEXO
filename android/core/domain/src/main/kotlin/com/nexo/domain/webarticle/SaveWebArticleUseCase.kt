package com.nexo.domain.webarticle

import com.nexo.domain.model.Book
import com.nexo.domain.telemetry.TelemetrySink

/**
 * Validates and normalizes a web article URL, then delegates to
 * [WebArticleRepository] to fetch, extract, package into EPUB 3, and import
 * into the user's library.
 */
class SaveWebArticleUseCase(
    private val webArticleRepository: WebArticleRepository,
    private val telemetry: TelemetrySink = TelemetrySink.NoOp,
) {
    suspend operator fun invoke(
        userId: String,
        request: SaveWebArticleRequest,
    ): Result<Book> {
        if (userId.isBlank()) {
            return Result.failure(
                WebArticleException(
                    WebArticleErrorCode.ANONYMOUS_USER,
                    "Sign in to save web articles",
                ),
            )
        }

        val normalizedUrl =
            try {
                WebArticleUrlNormalizer.normalize(request.url)
            } catch (err: WebArticleException) {
                return Result.failure(err)
            }

        val start = System.nanoTime()
        val result =
            webArticleRepository.saveArticle(
                userId = userId,
                request = request.copy(url = normalizedUrl),
            )

        runCatching {
            val elapsedMs = (System.nanoTime() - start) / NANOS_PER_MILLI
            val exception = result.exceptionOrNull()
            val tags =
                mutableMapOf(
                    "source" to "web_article",
                    "format" to (result.getOrNull()?.format ?: "epub"),
                    "platform" to "android",
                )
            if (exception != null) {
                val code =
                    (exception as? WebArticleException)?.code?.name
                        ?: exception.javaClass.simpleName
                tags["error_code"] = code.take(MAX_ERROR_TAG_LEN)
            }
            telemetry.distribution(
                "book_import",
                telemetry.bucketDurationMs(elapsedMs),
                tags,
            )
        }

        return result
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
        const val MAX_ERROR_TAG_LEN = 16
    }
}
