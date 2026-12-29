package com.nexo.data.cbz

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
}
