package com.nexo.presentation.screen.pdfjs

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

class PdfByteRangeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseHttpByteRange_absentOrMalformed_returnsNone() {
        assertEquals(ParsedByteRange.None, parseHttpByteRange(null, 1000L))
        assertEquals(ParsedByteRange.None, parseHttpByteRange("", 1000L))
        assertEquals(ParsedByteRange.None, parseHttpByteRange("items=0-10", 1000L))
        assertEquals(ParsedByteRange.None, parseHttpByteRange("bytes=0-10, 20-30", 1000L))
        assertEquals(ParsedByteRange.None, parseHttpByteRange("bytes=abc-def", 1000L))
        assertEquals(ParsedByteRange.None, parseHttpByteRange("bytes=50-10", 1000L))
    }

    @Test
    fun parseHttpByteRange_explicitRange_clampsEndToTotalLength() {
        assertEquals(
            ParsedByteRange.Valid(0L, 99L),
            parseHttpByteRange("bytes=0-99", 1000L),
        )
        assertEquals(
            ParsedByteRange.Valid(900L, 999L),
            parseHttpByteRange("bytes=900-5000", 1000L),
        )
    }

    @Test
    fun parseHttpByteRange_openEndedRange_readsToEnd() {
        assertEquals(
            ParsedByteRange.Valid(256L, 999L),
            parseHttpByteRange("bytes=256-", 1000L),
        )
    }

    @Test
    fun parseHttpByteRange_suffixRange_readsTrailingBytes() {
        assertEquals(
            ParsedByteRange.Valid(900L, 999L),
            parseHttpByteRange("bytes=-100", 1000L),
        )
        assertEquals(
            ParsedByteRange.Valid(0L, 999L),
            parseHttpByteRange("bytes=-5000", 1000L),
        )
    }

    @Test
    fun parseHttpByteRange_unsatisfiable_returnsUnsatisfiable() {
        assertEquals(ParsedByteRange.Unsatisfiable, parseHttpByteRange("bytes=1000-1005", 1000L))
        assertEquals(ParsedByteRange.Unsatisfiable, parseHttpByteRange("bytes=1000-", 1000L))
        assertEquals(ParsedByteRange.Unsatisfiable, parseHttpByteRange("bytes=-0", 1000L))
        assertEquals(ParsedByteRange.Unsatisfiable, parseHttpByteRange("bytes=0-0", 0L))
    }

    @Test
    fun boundedRandomAccessInputStream_readsExactSliceAndClosesUnderlyingFile() {
        val file = tempFolder.newFile("sample.pdf")
        val payload = ByteArray(100) { it.toByte() }
        file.writeBytes(payload)

        val raf = RandomAccessFile(file, "r")
        raf.seek(20L)
        val result =
            BoundedRandomAccessInputStream(raf, 15L).use { stream ->
                stream.readBytes()
            }

        assertArrayEquals(payload.copyOfRange(20, 35), result)
        // Verify RandomAccessFile was closed by BoundedRandomAccessInputStream.close().
        val closed = runCatching { raf.filePointer }.isFailure
        assertEquals(true, closed)
    }
}
