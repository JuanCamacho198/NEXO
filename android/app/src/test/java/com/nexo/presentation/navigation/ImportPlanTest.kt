package com.nexo.presentation.navigation

import com.lemonappdev.konsist.api.Konsist
import com.nexo.data.epub.SimpleBookFormat
import com.nexo.data.storage.AccountStorageLayout
import com.nexo.domain.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ImportPlanTest {
    private val filesDir = File("files")
    private val layout = AccountStorageLayout(filesDir)

    @Test
    fun `a picked pdf is copied into the account's own pdf folder`() {
        val plan = planImport(layout, "user-1", "Scan.pdf", "application/pdf")

        assertEquals(
            ImportPlan.Copy(BookFormat.PDF, File(File(File(filesDir, "pdfs"), "user-1"), "Scan.pdf"), "Scan"),
            plan,
        )
    }

    @Test
    fun `a picked epub is copied into the account's own epub folder`() {
        val plan = planImport(layout, "user-1", "Dune.epub", null)

        assertEquals(
            ImportPlan.Copy(BookFormat.EPUB, File(File(File(filesDir, "epubs"), "user-1"), "Dune.epub"), "Dune"),
            plan,
        )
    }

    @Test
    fun `simple text formats plan packaging into the account's epub folder`() {
        assertEquals(
            ImportPlan.PackageToEpub(
                sourceFormat = SimpleBookFormat.TXT,
                target = File(File(File(filesDir, "epubs"), "user-1"), "Notes.epub"),
                fallbackTitle = "Notes",
            ),
            planImport(layout, "user-1", "Notes.txt", "text/plain"),
        )
        assertEquals(
            ImportPlan.PackageToEpub(
                sourceFormat = SimpleBookFormat.MARKDOWN,
                target = File(File(File(filesDir, "epubs"), "user-1"), "Guide.epub"),
                fallbackTitle = "Guide",
            ),
            planImport(layout, "user-1", "Guide.markdown", "application/octet-stream"),
        )
        assertEquals(
            ImportPlan.PackageToEpub(
                sourceFormat = SimpleBookFormat.HTML,
                target = File(File(File(filesDir, "epubs"), "user-1"), "Article.epub"),
                fallbackTitle = "Article",
            ),
            planImport(layout, "user-1", "Article.htm", "text/html"),
        )
        assertEquals(
            ImportPlan.PackageToEpub(
                sourceFormat = SimpleBookFormat.FB2,
                target = File(File(File(filesDir, "epubs"), "user-1"), "Cossacks.epub"),
                fallbackTitle = "Cossacks",
            ),
            planImport(layout, "user-1", "Cossacks.fb2", "application/octet-stream"),
        )
        assertEquals(
            ImportPlan.PackageToEpub(
                sourceFormat = SimpleBookFormat.FB2_ZIP,
                target = File(File(File(filesDir, "epubs"), "user-1"), "Crime.epub"),
                fallbackTitle = "Crime",
            ),
            planImport(layout, "user-1", "Crime.fb2.zip", "application/zip"),
        )
        assertEquals(
            ImportPlan.PackageToEpub(
                sourceFormat = SimpleBookFormat.MOBI,
                target = File(File(File(filesDir, "epubs"), "user-1"), "Verne.epub"),
                fallbackTitle = "Verne",
            ),
            planImport(layout, "user-1", "Verne.mobi", "application/x-mobipocket-ebook"),
        )
        assertEquals(
            ImportPlan.PackageToEpub(
                sourceFormat = SimpleBookFormat.PRC,
                target = File(File(File(filesDir, "epubs"), "user-1"), "Legacy.epub"),
                fallbackTitle = "Legacy",
            ),
            planImport(layout, "user-1", "Legacy.prc", "application/octet-stream"),
        )
        assertEquals(
            ImportPlan.PackageToEpub(
                sourceFormat = SimpleBookFormat.AZW3,
                target = File(File(File(filesDir, "epubs"), "user-1"), "Kindle.epub"),
                fallbackTitle = "Kindle",
            ),
            planImport(layout, "user-1", "Kindle.azw3", "application/vnd.amazon.mobi8-ebook"),
        )
    }

    @Test
    fun `two accounts importing the same file name never share a target`() {
        val first = planImport(layout, "user-1", "Dune.epub", null) as ImportPlan.Copy
        val second = planImport(layout, "user-2", "Dune.epub", null) as ImportPlan.Copy

        assertTrue(first.target != second.target)
    }

    @Test
    fun `signed out is refused even for a supported file`() {
        assertEquals(ImportPlan.SignedOut, planImport(layout, null, "Dune.epub", "application/epub+zip"))
        assertEquals(ImportPlan.SignedOut, planImport(layout, null, "Notes.txt", "text/plain"))
    }

    @Test
    fun `a picked cbz, cb7, or cbr is copied into the account's own comics folder`() {
        val cbzPlan = planImport(layout, "user-1", "Manga.cbz", "application/vnd.comicbook+zip")
        val cb7Plan = planImport(layout, "user-1", "Manga.cb7", "application/x-cb7")
        val cbrPlan = planImport(layout, "user-1", "Manga.cbr", "application/vnd.comicbook-rar")

        assertEquals(
            ImportPlan.Copy(BookFormat.CBZ, File(File(File(filesDir, "comics"), "user-1"), "Manga.cbz"), "Manga"),
            cbzPlan,
        )
        assertEquals(
            ImportPlan.Copy(BookFormat.CBZ, File(File(File(filesDir, "comics"), "user-1"), "Manga.cb7"), "Manga"),
            cb7Plan,
        )
        assertEquals(
            ImportPlan.Copy(BookFormat.CBZ, File(File(File(filesDir, "comics"), "user-1"), "Manga.cbr"), "Manga"),
            cbrPlan,
        )
    }

    @Test
    fun `an unsupported file is reported instead of dropped`() {
        assertEquals(ImportPlan.Unsupported, planImport(layout, "user-1", "archive.zip", "application/zip"))
    }

    @Test
    fun `a picked audiobook file plans local audiobook import`() {
        assertEquals(
            ImportPlan.LocalAudiobook("Odyssey"),
            planImport(layout, "user-1", "Odyssey.m4b", "audio/mp4"),
        )
        assertEquals(
            ImportPlan.LocalAudiobook("chapter_01"),
            planImport(layout, "user-1", "chapter_01.mp3", "audio/mpeg"),
        )
    }

    @Test
    fun `only the shared import launcher opens the book picker`() {
        val pickers =
            Konsist
                .scopeFromProduction()
                .files
                .filter {
                    it.text.contains("ActivityResultContracts.OpenDocument()") ||
                        it.text.contains("ActivityResultContracts.OpenMultipleDocuments()")
                }.map { it.path.replace('\\', '/').substringAfterLast("/") }

        assertEquals(listOf("ImportLauncher.kt"), pickers)
    }
}
