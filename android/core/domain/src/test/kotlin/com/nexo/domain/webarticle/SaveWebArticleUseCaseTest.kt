package com.nexo.domain.webarticle

import com.nexo.domain.model.Book
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveWebArticleUseCaseTest {
    @Test
    fun `normalizes http url to https before delegating to repository`() =
        runTest {
            var capturedRequest: SaveWebArticleRequest? = null
            val fakeBook =
                Book(
                    id = "web-1",
                    title = "Offline Reading",
                    author = "Ada Lovelace",
                    coverPath = null,
                    filePath = "/books/web-1.epub",
                    format = "epub",
                    updatedAtEpochMillis = 1L,
                )
            val useCase =
                SaveWebArticleUseCase(
                    webArticleRepository =
                        object : WebArticleRepository {
                            override suspend fun saveArticle(
                                userId: String,
                                request: SaveWebArticleRequest,
                            ): Result<Book> {
                                capturedRequest = request
                                return Result.success(fakeBook)
                            }
                        },
                )

            val result = useCase("user-1", SaveWebArticleRequest("  http://example.com/essays/read-later  ", includeImages = false))

            assertTrue(result.isSuccess)
            assertEquals(fakeBook, result.getOrNull())
            assertEquals("https://example.com/essays/read-later", capturedRequest?.url)
            assertEquals(false, capturedRequest?.includeImages)
        }

    @Test
    fun `prepends https for bare domain input`() =
        runTest {
            var capturedUrl: String? = null
            val useCase =
                SaveWebArticleUseCase(
                    webArticleRepository =
                        object : WebArticleRepository {
                            override suspend fun saveArticle(
                                userId: String,
                                request: SaveWebArticleRequest,
                            ): Result<Book> {
                                capturedUrl = request.url
                                return Result.success(
                                    Book("id", "T", null, null, "/p.epub", "epub", updatedAtEpochMillis = 1L),
                                )
                            }
                        },
                )

            val result = useCase("user-1", SaveWebArticleRequest("blog.example.org/post-42"))

            assertTrue(result.isSuccess)
            assertEquals("https://blog.example.org/post-42", capturedUrl)
        }

    @Test
    fun `rejects non-http schemes without calling repository`() =
        runTest {
            var called = false
            val useCase =
                SaveWebArticleUseCase(
                    webArticleRepository =
                        object : WebArticleRepository {
                            override suspend fun saveArticle(
                                userId: String,
                                request: SaveWebArticleRequest,
                            ): Result<Book> {
                                called = true
                                error("should not be called")
                            }
                        },
                )

            listOf(
                "javascript:alert(1)",
                "file:///etc/passwd",
                "ftp://example.com/file.html",
                "data:text/html,<h1>Hi</h1>",
                "   ",
                "not a url",
            ).forEach { badUrl ->
                val result = useCase("user-1", SaveWebArticleRequest(badUrl))
                assertTrue("Expected failure for $badUrl", result.isFailure)
                val err = result.exceptionOrNull() as WebArticleException
                assertEquals("Wrong code for $badUrl", WebArticleErrorCode.INVALID_URL, err.code)
            }
            assertEquals(false, called)
        }

    @Test
    fun `rejects blank userId with ANONYMOUS_USER`() =
        runTest {
            val useCase = SaveWebArticleUseCase(NoOpWebArticleRepository)

            val result = useCase("", SaveWebArticleRequest("https://example.com/article"))

            assertTrue(result.isFailure)
            val err = result.exceptionOrNull() as WebArticleException
            assertEquals(WebArticleErrorCode.ANONYMOUS_USER, err.code)
        }
}
