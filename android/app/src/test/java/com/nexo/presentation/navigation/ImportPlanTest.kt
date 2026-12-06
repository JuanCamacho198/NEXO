package com.nexo.presentation.navigation

import com.lemonappdev.konsist.api.Konsist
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
    fun `two accounts importing the same file name never share a target`() {
        val first = planImport(layout, "user-1", "Dune.epub", null) as ImportPlan.Copy
        val second = planImport(layout, "user-2", "Dune.epub", null) as ImportPlan.Copy

        assertTrue(first.target != second.target)
    }

    @Test
    fun `signed out is refused even for a supported file`() {
        assertEquals(ImportPlan.SignedOut, planImport(layout, null, "Dune.epub", "application/epub+zip"))
    }

    @Test
    fun `an unsupported file is reported instead of dropped`() {
        assertEquals(ImportPlan.Unsupported, planImport(layout, "user-1", "comic.cbz", "application/vnd.comicbook+zip"))
    }

    @Test
    fun `only the shared import launcher opens the book picker`() {
        val pickers =
            Konsist
                .scopeFromProduction()
                .files
                .filter { it.text.contains("ActivityResultContracts.OpenDocument()") }
                .map { it.path.replace('\\', '/').substringAfterLast("/") }

        assertEquals(listOf("ImportLauncher.kt"), pickers)
    }
}
