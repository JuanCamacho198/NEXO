package com.nexo.data.cbz

import com.nexo.domain.model.BookFormat
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class CbzArchiveTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `orders pages naturally, filters macOS junk and zip-slip entries, and parses ComicInfo`() {
        val cbz = tempFolder.newFile("sample.cbz")
        writeZip(
            cbz,
            mapOf(
                "__MACOSX/._001.jpg" to byteArrayOf(0x01),
                "._hidden.png" to byteArrayOf(0x02),
                ".DS_Store" to byteArrayOf(0x03),
                "../escape.jpg" to byteArrayOf(0x04),
                "/absolute.jpg" to byteArrayOf(0x05),
                "notes.txt" to "ignore me".toByteArray(),
                "ComicInfo.xml" to "<ComicInfo><Title>Ch 1</Title><Manga>Yes</Manga></ComicInfo>".toByteArray(),
                "10.jpg" to "ten".toByteArray(),
                "2.jpg" to "two".toByteArray(),
                "1.png" to "one".toByteArray(),
            ),
        )

        CbzArchive.open(cbz).use { archive ->
            assertEquals(3, archive.pageCount)
            assertEquals(listOf("1.png", "2.jpg", "10.jpg"), archive.pages.map { it.entryName })
            assertEquals("image/png", archive.pages[0].mimeType)
            assertEquals("image/jpeg", archive.pages[1].mimeType)
            assertArrayEquals("one".toByteArray(), archive.readPageBytes(0))
            assertArrayEquals("two".toByteArray(), archive.readPageBytes(1))
            assertArrayEquals("ten".toByteArray(), archive.readPageBytes(2))
            assertArrayEquals("one".toByteArray(), archive.extractCoverBytes())
            assertNotNull(archive.comicInfo)
            assertTrue(archive.comicInfo!!.isManga)
        }
    }

    @Test
    fun `opens cb7 7-Zip archives with natural ordering, ComicInfo, and bounded reads`() {
        val cb7 = tempFolder.newFile("manga_vol1.cb7")
        writeSevenZ(
            cb7,
            mapOf(
                "__MACOSX/._001.jpg" to byteArrayOf(0x01),
                "../evil.jpg" to byteArrayOf(0x02),
                "ComicInfo.xml" to "<ComicInfo><Series>Vagabond</Series><Number>1</Number><Manga>Yes</Manga></ComicInfo>".toByteArray(),
                "page10.webp" to "ten-webp".toByteArray(),
                "page2.jpg" to "two-jpg".toByteArray(),
                "page1.png" to "one-png".toByteArray(),
            ),
        )

        assertTrue(CbzArchive.isSevenZFile(cb7))
        assertEquals(BookFormat.CBZ, ZipBookFormatDetector.detect(cb7))

        CbzArchive.open(cb7).use { archive ->
            assertEquals(3, archive.pageCount)
            assertEquals(listOf("page1.png", "page2.jpg", "page10.webp"), archive.pages.map { it.entryName })
            assertEquals("image/png", archive.pages[0].mimeType)
            assertEquals("image/webp", archive.pages[2].mimeType)
            assertArrayEquals("one-png".toByteArray(), archive.readPageBytes(0))
            assertArrayEquals("two-jpg".toByteArray(), archive.readPageBytes(1))
            assertArrayEquals("ten-webp".toByteArray(), archive.readPageBytes(2))
            assertArrayEquals("one-png".toByteArray(), archive.openPageStream(0).use { it.readBytes() })
            assertEquals("Vagabond", archive.comicInfo?.series)
            assertTrue(archive.comicInfo?.isManga == true)

            try {
                archive.readPageBytes(0, maxBytes = 3L)
                fail("Expected CbzEntryTooLargeException for CB7 entry")
            } catch (_: CbzEntryTooLargeException) {
                // Expected
            }
        }
    }

    @Test
    fun `opens ZIP-renamed cbr archive transparently`() {
        val cbrZip = tempFolder.newFile("renamed_zip.cbr")
        writeZip(
            cbrZip,
            mapOf(
                "01.jpg" to "cover".toByteArray(),
                "02.jpg" to "second".toByteArray(),
            ),
        )

        assertFalse(CbzArchive.isProprietaryRarFile(cbrZip))
        CbzArchive.open(cbrZip).use { archive ->
            assertEquals(2, archive.pageCount)
            assertArrayEquals("cover".toByteArray(), archive.readPageBytes(0))
            assertArrayEquals("second".toByteArray(), archive.readPageBytes(1))
        }
    }

    @Test
    fun `throws UnsupportedRarArchiveException for proprietary RAR cbr archives`() {
        val rar = tempFolder.newFile("proprietary.cbr")
        rar.writeBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00, 0x00))

        assertTrue(CbzArchive.isProprietaryRarFile(rar))
        try {
            CbzArchive.open(rar)
            fail("Expected UnsupportedRarArchiveException")
        } catch (err: UnsupportedRarArchiveException) {
            assertEquals("proprietary.cbr", err.fileName)
        }
    }

    @Test
    fun `rejects entry exceeding maxBytes cap`() {
        val cbz = tempFolder.newFile("oversized.cbz")
        val payload = ByteArray(1024) { 0x42 }
        writeZip(cbz, mapOf("001.jpg" to payload))

        CbzArchive.open(cbz).use { archive ->
            try {
                archive.readPageBytes(0, maxBytes = 512L)
                fail("Expected CbzEntryTooLargeException")
            } catch (_: CbzEntryTooLargeException) {
                // Expected
            }
        }
    }

    @Test
    fun `anti zip-slip check blocks traversal and absolute paths`() {
        assertFalse(CbzArchive.isSafeEntryName("../evil.jpg"))
        assertFalse(CbzArchive.isSafeEntryName("dir/../../evil.jpg"))
        assertFalse(CbzArchive.isSafeEntryName("/etc/passwd.jpg"))
        assertFalse(CbzArchive.isSafeEntryName("\\windows\\system.jpg"))
        assertFalse(CbzArchive.isSafeEntryName("C:\\temp\\evil.jpg"))
        assertTrue(CbzArchive.isSafeEntryName("chapter1/page_01.webp"))
    }

    private fun writeZip(
        target: File,
        entries: Map<String, ByteArray>,
    ) {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
    }

    private fun writeSevenZ(
        target: File,
        entries: Map<String, ByteArray>,
    ) {
        SevenZOutputFile(target).use { out ->
            for ((name, data) in entries) {
                val entry = SevenZArchiveEntry().apply { this.name = name }
                out.putArchiveEntry(entry)
                out.write(data)
                out.closeArchiveEntry()
            }
        }
    }
}
