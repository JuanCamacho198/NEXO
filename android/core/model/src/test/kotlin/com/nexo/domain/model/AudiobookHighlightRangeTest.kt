package com.nexo.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudiobookHighlightRangeTest {
    @Test
    fun `whole cue range encodes and decodes`() {
        val range = AudiobookHighlightRange(trackIndex = 2, startMs = 12_000L, endMs = 18_500L)

        assertEquals("audio:2:12000-18500", range.encode())
        assertEquals(range, AudiobookHighlightRange.decode("audio:2:12000-18500"))
    }

    @Test
    fun `sub-range with character offsets encodes and decodes`() {
        val range =
            AudiobookHighlightRange(
                trackIndex = 0,
                startMs = 0L,
                endMs = 5_250L,
                charStart = 3,
                charEnd = 17,
            )

        assertEquals("audio:0:0-5250:3-17", range.encode())
        assertEquals(range, AudiobookHighlightRange.decode("audio:0:0-5250:3-17"))
    }

    @Test
    fun `zero values and zero-width ranges round trip`() {
        val zeroCue = AudiobookHighlightRange(trackIndex = 0, startMs = 0L, endMs = 0L)
        assertEquals("audio:0:0-0", zeroCue.encode())
        assertEquals(zeroCue, AudiobookHighlightRange.decode("audio:0:0-0"))

        val zeroChars = AudiobookHighlightRange(trackIndex = 1, startMs = 5L, endMs = 5L, charStart = 0, charEnd = 0)
        assertEquals("audio:1:5-5:0-0", zeroChars.encode())
        assertEquals(zeroChars, AudiobookHighlightRange.decode("audio:1:5-5:0-0"))
    }

    @Test
    fun `malformed ranges decode to null`() {
        val malformed =
            listOf(
                "",
                "audio:",
                "epubcfi(/6/2)",
                "pdfpage:3",
                "audio:0:100",
                "audio:0:100-",
                "audio:-1:0-100",
                "audio:0:-5-100",
                "audio:0:100-50",
                "audio:0:100-200:1",
                "audio:0:100-200:1-",
                "audio:0:100-200:-1-4",
                "audio:0:100-200:5-4",
                "audio:0:100-200:1-2:3",
                "audio:a:100-200",
                "audio:0:abc-200",
                "audio:0:100-xyz",
                "audio:0:99999999999999999999-200",
                "audio:99999999999999999999:100-200",
            )

        malformed.forEach { stored ->
            assertNull("expected null for '$stored'", AudiobookHighlightRange.decode(stored))
        }
    }

    @Test
    fun `constructor rejects invalid ranges`() {
        val invalid =
            listOf(
                { AudiobookHighlightRange(-1, 0L, 10L) },
                { AudiobookHighlightRange(0, -1L, 10L) },
                { AudiobookHighlightRange(0, 10L, 5L) },
                { AudiobookHighlightRange(0, 0L, 10L, charStart = 1, charEnd = null) },
                { AudiobookHighlightRange(0, 0L, 10L, charStart = null, charEnd = 1) },
                { AudiobookHighlightRange(0, 0L, 10L, charStart = -1, charEnd = 1) },
                { AudiobookHighlightRange(0, 0L, 10L, charStart = 5, charEnd = 4) },
            )

        invalid.forEach { create ->
            var failed = false
            try {
                create()
            } catch (_: IllegalArgumentException) {
                failed = true
            }
            assertEquals(true, failed)
        }
    }

    @Test
    fun `audio highlight range is distinct from single audio positions`() {
        assertNull(ReadingPosition.decode("audio:0:1000-2000"))
        assertEquals(
            AudiobookHighlightRange(0, 1_000L, 2_000L),
            AudiobookHighlightRange.decode("audio:0:1000-2000"),
        )
    }

    @Test
    fun `highlight timestamp formats short and long offsets`() {
        assertEquals("04:12", formatAudiobookTimestamp(252_000L))
        assertEquals("00:00", formatAudiobookTimestamp(0L))
        assertEquals("1:04:12", formatAudiobookTimestamp(3_852_000L))
        assertEquals("00:00", formatAudiobookTimestamp(-5_000L))
    }
}
