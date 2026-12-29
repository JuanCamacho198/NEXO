package com.nexo.data.cbz

import com.nexo.domain.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipBookFormatDetectorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `detects EPUB even when archive also contains images`() {
        val file = tempFolder.newFile("book.zip")
        writeZip(
            file,
            mapOf(
                "mimetype" to "application/epub+zip".toByteArray(),
                "META-INF/container.xml" to "<container/>".toByteArray(),
                "OEBPS/cover.jpg" to byteArrayOf(0xFF.toByte(), 0xD8.toByte()),
            ),
        )

        assertEquals(BookFormat.EPUB, ZipBookFormatDetector.detect(file))
    }

    @Test
    fun `detects CBZ when zip has images and no EPUB structure`() {
        val file = tempFolder.newFile("manga.zip")
        writeZip(
            file,
            mapOf(
                "ComicInfo.xml" to "<ComicInfo/>".toByteArray(),
                "001.jpg" to byteArrayOf(0xFF.toByte(), 0xD8.toByte()),
                "002.webp" to byteArrayOf(0x52, 0x49, 0x46, 0x46),
            ),
        )

        assertEquals(BookFormat.CBZ, ZipBookFormatDetector.detect(file))
    }

    @Test
    fun `returns null for generic zip without EPUB structure or valid images`() {
        val file = tempFolder.newFile("archive.zip")
        writeZip(
            file,
            mapOf(
                "readme.txt" to "hello".toByteArray(),
                "__MACOSX/._001.jpg" to byteArrayOf(0x01),
            ),
        )

        assertNull(ZipBookFormatDetector.detect(file))
    }

    @Test
    fun `detects PDF header and rejects corrupt or non-book files`() {
        val pdf = tempFolder.newFile("doc.pdf").apply { writeBytes("%PDF-1.7\nbody".toByteArray()) }
        val corruptZip = tempFolder.newFile("broken.cbz").apply { writeBytes("PK\u0003\u0004not-a-valid-zip".toByteArray()) }
        val text = tempFolder.newFile("plain.txt").apply { writeText("just text") }

        assertEquals(BookFormat.PDF, ZipBookFormatDetector.detect(pdf))
        assertNull(ZipBookFormatDetector.detect(corruptZip))
        assertNull(ZipBookFormatDetector.detect(text))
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
