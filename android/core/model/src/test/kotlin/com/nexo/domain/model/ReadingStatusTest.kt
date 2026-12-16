package com.nexo.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingStatusTest {
    @Test
    fun `automatic status follows progress`() {
        assertEquals(ReadingStatus.TO_READ, resolveReadingStatus(null, 0f))
        assertEquals(ReadingStatus.READING, resolveReadingStatus(null, 0.5f))
        assertEquals(ReadingStatus.READING, resolveReadingStatus(null, 99.9f))
        assertEquals(ReadingStatus.COMPLETED, resolveReadingStatus(null, 100f))
    }

    @Test
    fun `manual status wins over progress`() {
        assertEquals(ReadingStatus.TO_READ, resolveReadingStatus(ReadingStatus.TO_READ, 40f))
        assertEquals(ReadingStatus.COMPLETED, resolveReadingStatus(ReadingStatus.COMPLETED, 0f))
        assertEquals(ReadingStatus.READING, resolveReadingStatus(ReadingStatus.READING, 100f))
    }

    @Test
    fun `manual to_read is released when progress increases`() {
        assertNull(releaseManualToRead(ReadingStatus.TO_READ, 10f, 11f))
        assertNull(releaseManualToRead(ReadingStatus.TO_READ, 0f, 3f))
    }

    @Test
    fun `manual to_read stays while progress does not increase`() {
        assertEquals(ReadingStatus.TO_READ, releaseManualToRead(ReadingStatus.TO_READ, 10f, 10f))
        assertEquals(ReadingStatus.TO_READ, releaseManualToRead(ReadingStatus.TO_READ, 10f, 4f))
    }

    @Test
    fun `manual completed and reading stay when the book is reread`() {
        assertEquals(ReadingStatus.COMPLETED, releaseManualToRead(ReadingStatus.COMPLETED, 100f, 5f))
        assertEquals(ReadingStatus.COMPLETED, releaseManualToRead(ReadingStatus.COMPLETED, 5f, 50f))
        assertEquals(ReadingStatus.READING, releaseManualToRead(ReadingStatus.READING, 5f, 50f))
        assertNull(releaseManualToRead(null, 5f, 50f))
    }

    @Test
    fun `wire values round trip and unknown is automatic`() {
        ReadingStatus.entries.forEach { assertEquals(it, ReadingStatus.fromWire(it.wire)) }
        assertNull(ReadingStatus.fromWire("plan_to_read"))
        assertNull(ReadingStatus.fromWire(null))
    }
}
