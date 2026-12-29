package com.nexo.data.webarticle

import com.nexo.data.epub.SimpleBookFormat
import com.nexo.data.epub.SimpleFormatCoverGenerator
import com.nexo.data.epub.ZipEpubParserService
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookImportRequest
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.usecase.ImportEpubBookUseCase
import com.nexo.domain.webarticle.SaveWebArticleRequest
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

class WebArticleEpubPackagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val parser = ZipEpubParserService()

    private fun loadFixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("web_articles/$name")) {
            "Missing fixture web_articles/$name"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }

    @Test
    fun `packages extracted article into valid epub 3 with web metadata, embedded image, and cover`() =
        runBlocking {
            val html = loadFixture("blog_post_jsonld.html")
            val extracted = WebArticleExtractor.extract(html, "https://journal.example.com/posts/offline-reading")
            val coverBytes = SimpleFormatCoverGenerator.generatePngCover("Hero", "Ada", SimpleBookFormat.WEB)
            val diagramBytes = SimpleFormatCoverGenerator.generatePngCover("Diagram", null, SimpleBookFormat.WEB)

            val epubBytes =
                WebArticleEpubPackager.packageToBytes(
                    article = extracted,
                    downloadedImages =
                        mapOf(
                            "https://journal.example.com/assets/diagram.png" to
                                FetchedImageAsset(
                                    url = "https://journal.example.com/assets/diagram.png",
                                    mediaType = "image/png",
                                    extension = "png",
                                    bytes = diagramBytes,
                                ),
                        ),
                    coverImage =
                        FetchedImageAsset(
                            url = "https://journal.example.com/images/hero-cover.png",
                            mediaType = "image/png",
                            extension = "png",
                            bytes = coverBytes,
                        ),
                )

            val entries = readAllEntries(epubBytes)
            assertEquals("mimetype", entries.keys.first())
            assertTrue(entries.containsKey("META-INF/container.xml"))
            assertTrue(entries.containsKey("OEBPS/content.opf"))
            assertTrue(entries.containsKey("OEBPS/images/cover.png"))
            assertTrue(entries.containsKey("OEBPS/images/img-001.png"))

            val opf = entries.getValue("OEBPS/content.opf")
            assertTrue(opf.contains("""<meta name="nexo:source-format" content="web"/>"""))
            assertTrue(opf.contains("""<dc:source>https://journal.example.com/posts/offline-reading</dc:source>"""))

            val chapter = entries.getValue("OEBPS/ch001.xhtml")
            assertTrue(chapter.contains("""src="images/img-001.png""""))
            assertFalse(chapter.contains("https://journal.example.com/assets/diagram.png"))

            val nav = entries.getValue("OEBPS/nav.xhtml")
            assertTrue(nav.contains("Why Offline Reading Matters"))
            assertTrue(nav.contains("Designing for Sustained Attention"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("Why Offline Reading Matters", metadata.title)
            assertEquals("Ada Lovelace", metadata.author)
            assertEquals("en", metadata.language)
            assertNotNull(metadata.coverImageBytes)
        }

    @Test
    fun `strips remote image tags and generates typographic WEB cover when images are excluded`() =
        runBlocking {
            val html = loadFixture("blog_post_jsonld.html")
            val extracted = WebArticleExtractor.extract(html, "https://journal.example.com/posts/offline-reading")

            val epubBytes =
                WebArticleEpubPackager.packageToBytes(
                    article = extracted,
                    downloadedImages = emptyMap(),
                    coverImage = null,
                )

            val entries = readAllEntries(epubBytes)
            assertTrue(entries.containsKey("OEBPS/images/cover.png"))
            assertFalse(entries.keys.any { it.startsWith("OEBPS/images/img-") })
            assertFalse(entries.getValue("OEBPS/ch001.xhtml").contains("<img"))
        }

    @Test
    fun `repository persists epub and delegates registration to ImportEpubBookUseCase`() =
        runTest {
            val html = loadFixture("blog_post_jsonld.html")
            val fakeFetcher =
                object : WebArticleFetcher {
                    override suspend fun fetchHtml(url: String): FetchedHtmlPage =
                        FetchedHtmlPage(
                            finalUrl = "https://journal.example.com/posts/offline-reading",
                            html = html,
                            contentType = "text/html",
                        )

                    override suspend fun fetchImage(
                        url: String,
                        maxBytes: Int,
                    ): FetchedImageAsset? = null
                }

            val libraryRepository = mockk<LibraryRepository>()
            val requestSlot = slot<BookImportRequest>()
            coEvery { libraryRepository.importBookFromEpub(any(), capture(requestSlot), any()) } answers {
                val req = secondArg<BookImportRequest>()
                Result.success(
                    Book(
                        id = "imported-web-1",
                        title = req.fallbackTitle ?: "Untitled",
                        author = "Ada Lovelace",
                        coverPath = null,
                        filePath = req.sourcePath,
                        format = "epub",
                        updatedAtEpochMillis = 1L,
                    ),
                )
            }

            val booksDir = tempFolder.newFolder("books")
            val repo =
                WebArticleRepositoryImpl(
                    fetcher = fakeFetcher,
                    importEpubBookUseCase = ImportEpubBookUseCase(libraryRepository),
                    booksDir = booksDir,
                )

            val result = repo.saveArticle("user-42", SaveWebArticleRequest("https://journal.example.com/posts/offline-reading"))

            assertTrue(result.isSuccess)
            val savedBook = result.getOrThrow()
            assertEquals("Why Offline Reading Matters", savedBook.title)
            val epubFile = File(requestSlot.captured.sourcePath)
            assertTrue("Persisted EPUB file should exist", epubFile.exists())
            assertTrue(epubFile.parentFile?.name == "user-42")
            assertEquals("https://journal.example.com/posts/offline-reading", requestSlot.captured.sourceItemId)
            assertTrue(requestSlot.captured.sourceAddonId?.startsWith("web-article:") == true)
        }

    @Test
    fun `repository imports direct PDF url via LibraryRepository importBookFromPdf`() =
        runTest {
            val pdfBytes = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF".toByteArray(Charsets.US_ASCII)
            val fakeFetcher =
                object : WebArticleFetcher {
                    override suspend fun fetchHtml(url: String): FetchedHtmlPage = error("fetchHtml should not be called for direct PDF")

                    override suspend fun fetchArticleOrPdf(url: String): FetchedWebResource =
                        FetchedWebResource.Pdf(
                            finalUrl = "https://arxiv.example.org/pdf/2604.01234.pdf",
                            bytes = pdfBytes,
                            contentType = "application/pdf",
                            suggestedFileName = "attention_is_all_you_need.pdf",
                        )

                    override suspend fun fetchImage(
                        url: String,
                        maxBytes: Int,
                    ): FetchedImageAsset? = null
                }

            val libraryRepository = mockk<LibraryRepository>()
            val requestSlot = slot<BookImportRequest>()
            val fileSlot = slot<File>()
            coEvery { libraryRepository.importBookFromPdf(any(), capture(requestSlot), capture(fileSlot)) } answers {
                val req = secondArg<BookImportRequest>()
                Result.success(
                    Book(
                        id = "imported-pdf-1",
                        title = req.fallbackTitle ?: "Untitled",
                        author = null,
                        coverPath = null,
                        filePath = req.sourcePath,
                        format = "pdf",
                        sourceAddonId = req.sourceAddonId,
                        sourceItemId = req.sourceItemId,
                        updatedAtEpochMillis = 1L,
                    ),
                )
            }

            val booksDir = tempFolder.newFolder("books-pdf")
            val repo =
                WebArticleRepositoryImpl(
                    fetcher = fakeFetcher,
                    importEpubBookUseCase = ImportEpubBookUseCase(libraryRepository),
                    booksDir = booksDir,
                    libraryRepository = libraryRepository,
                )

            val result = repo.saveArticle("user-42", SaveWebArticleRequest("https://arxiv.example.org/pdf/2604.01234.pdf"))

            assertTrue(result.isSuccess)
            val savedBook = result.getOrThrow()
            assertEquals("pdf", savedBook.format)
            assertEquals("attention is all you need", savedBook.title)
            assertEquals("web-article", requestSlot.captured.sourceAddonId)
            assertEquals("https://arxiv.example.org/pdf/2604.01234.pdf", requestSlot.captured.sourceItemId)
            assertTrue(fileSlot.captured.exists())
            assertTrue(fileSlot.captured.name.endsWith(".pdf"))
        }

    @Test
    fun `repository falls back to SSRF-safe amphtml refetch when primary SPA html has no content`() =
        runTest {
            val primaryHtml =
                """
                <!DOCTYPE html>
                <html>
                  <head>
                    <title>SPA Shell</title>
                    <link rel="amphtml" href="/amp/offline-reading" />
                  </head>
                  <body><div id="root"></div></body>
                </html>
                """.trimIndent()
            val ampHtml = loadFixture("blog_post_jsonld.html")
            val fetchedAmpUrls = mutableListOf<String>()

            val fakeFetcher =
                object : WebArticleFetcher {
                    override suspend fun fetchArticleOrPdf(url: String): FetchedWebResource =
                        FetchedWebResource.Html(
                            finalUrl = "https://journal.example.com/posts/offline-reading",
                            html = primaryHtml,
                            contentType = "text/html",
                        )

                    override suspend fun fetchHtml(url: String): FetchedHtmlPage {
                        fetchedAmpUrls.add(url)
                        return FetchedHtmlPage(
                            finalUrl = url,
                            html = ampHtml,
                            contentType = "text/html",
                        )
                    }

                    override suspend fun fetchImage(
                        url: String,
                        maxBytes: Int,
                    ): FetchedImageAsset? = null
                }

            val libraryRepository = mockk<LibraryRepository>()
            val requestSlot = slot<BookImportRequest>()
            coEvery { libraryRepository.importBookFromEpub(any(), capture(requestSlot), any()) } answers {
                val req = secondArg<BookImportRequest>()
                Result.success(
                    Book(
                        id = "imported-amp-1",
                        title = req.fallbackTitle ?: "Untitled",
                        author = "Ada Lovelace",
                        coverPath = null,
                        filePath = req.sourcePath,
                        format = "epub",
                        sourceAddonId = req.sourceAddonId,
                        sourceItemId = req.sourceItemId,
                        updatedAtEpochMillis = 1L,
                    ),
                )
            }

            val booksDir = tempFolder.newFolder("books-amp")
            val repo =
                WebArticleRepositoryImpl(
                    fetcher = fakeFetcher,
                    importEpubBookUseCase = ImportEpubBookUseCase(libraryRepository),
                    booksDir = booksDir,
                    libraryRepository = libraryRepository,
                )

            val result = repo.saveArticle("user-42", SaveWebArticleRequest("https://journal.example.com/posts/offline-reading"))

            assertTrue(result.isSuccess)
            assertEquals(listOf("https://journal.example.com/amp/offline-reading"), fetchedAmpUrls)
            assertEquals("Why Offline Reading Matters", result.getOrThrow().title)
            // Canonical article URL is preserved as sourceItemId.
            assertEquals("https://journal.example.com/posts/offline-reading", requestSlot.captured.sourceItemId)
        }

    private fun readAllEntries(epubBytes: ByteArray): LinkedHashMap<String, String> {
        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(epubBytes)).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            var first = true
            while (entry != null) {
                if (first) {
                    assertEquals("mimetype", entry.name)
                    first = false
                }
                val bytes = zis.readBytes()
                entries[entry.name] = String(bytes, Charsets.UTF_8)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return entries
    }
}
