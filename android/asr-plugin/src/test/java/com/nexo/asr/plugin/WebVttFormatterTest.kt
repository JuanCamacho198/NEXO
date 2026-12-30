package com.nexo.asr.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebVttFormatterTest {
    @Test
    fun `empty tokens produces minimal WEBVTT header`() {
        val vtt = WebVttFormatter.format(emptyArray(), FloatArray(0), FloatArray(0))
        assertEquals("WEBVTT\n", vtt)
    }

    @Test
    fun `joins sentencepiece subword tokens into clean words with timestamps`() {
        val tokens = arrayOf("\u2581Hello", "\u2581wor", "ld", "!")
        val timestamps = floatArrayOf(0.5f, 1.0f, 1.2f, 1.4f)
        val durations = floatArrayOf(0.4f, 0.2f, 0.2f, 0.1f)

        val vtt = WebVttFormatter.format(tokens, timestamps, durations)
        assertEquals(
            "WEBVTT\n\n" +
                "00:00:00.500 --> 00:00:01.500\n" +
                "Hello world!\n",
            vtt,
        )
    }

    @Test
    fun `splits cues when pause exceeds 0_7 seconds`() {
        val tokens = arrayOf("\u2581First", "\u2581part", "\u2581Second", "\u2581part")
        val timestamps = floatArrayOf(0.0f, 0.4f, 2.0f, 2.4f)
        val durations = floatArrayOf(0.3f, 0.3f, 0.3f, 0.4f)

        val vtt = WebVttFormatter.format(tokens, timestamps, durations)
        assertEquals(
            "WEBVTT\n\n" +
                "00:00:00.000 --> 00:00:00.700\n" +
                "First part\n\n" +
                "00:00:02.000 --> 00:00:02.800\n" +
                "Second part\n",
            vtt,
        )
    }

    @Test
    fun `splits long continuous speech into cues of at most 12 words`() {
        val words = (1..15).map { "\u2581word$it" }.toTypedArray()
        val timestamps = FloatArray(15) { it * 0.4f }
        val durations = FloatArray(15) { 0.3f }

        val vtt = WebVttFormatter.format(words, timestamps, durations)
        val cueBlocks = vtt.removePrefix("WEBVTT\n\n").trim().split("\n\n")
        assertEquals(2, cueBlocks.size)

        val firstCueText = cueBlocks[0].lines()[1]
        val secondCueText = cueBlocks[1].lines()[1]
        assertEquals(12, firstCueText.split(" ").size)
        assertEquals(3, secondCueText.split(" ").size)
    }

    @Test
    fun `splits on sentence punctuation after at least 6 words`() {
        val tokens =
            arrayOf(
                "\u2581One",
                "\u2581two",
                "\u2581three",
                "\u2581four",
                "\u2581five",
                "\u2581six.",
                "\u2581Seven",
                "\u2581eight",
            )
        val timestamps = FloatArray(tokens.size) { it * 0.3f }
        val durations = FloatArray(tokens.size) { 0.25f }

        val vtt = WebVttFormatter.format(tokens, timestamps, durations)
        val cueBlocks = vtt.removePrefix("WEBVTT\n\n").trim().split("\n\n")
        assertEquals(2, cueBlocks.size)
        assertEquals("One two three four five six.", cueBlocks[0].lines()[1])
        assertEquals("Seven eight", cueBlocks[1].lines()[1])
    }

    @Test
    fun `applies chunk time offset and formats hours accurately`() {
        val timed =
            WebVttFormatter.toTimedTokens(
                tokens = arrayOf("\u2581Chapter", "\u2581two"),
                timestamps = floatArrayOf(2.5f, 3.0f),
                durations = floatArrayOf(0.4f, 0.5f),
                timeOffsetSec = 3900f, // 1h 05m 00s
            )
        val vtt = WebVttFormatter.formatTimedTokens(timed)
        assertTrue(vtt.contains("01:05:02.500 --> 01:05:03.500"))
        assertTrue(vtt.contains("Chapter two"))
    }

    @Test
    fun `formatTinyAsrWords handles empty list and basic words`() {
        assertEquals("WEBVTT\n", WebVttFormatter.formatTinyAsrWords(emptyList()))

        val words =
            listOf(
                TinyAsrWord(text = "Hola", startMs = 200L, endMs = 600L, join = false),
                TinyAsrWord(text = "mundo.", startMs = 650L, endMs = 1100L, join = false),
            )
        assertEquals(
            "WEBVTT\n\n" +
                "00:00:00.200 --> 00:00:01.100\n" +
                "Hola mundo.\n",
            WebVttFormatter.formatTinyAsrWords(words),
        )
    }

    @Test
    fun `formatTinyAsrWords merges joined words without spaces and splits on pauses and paragraph breaks`() {
        val words =
            listOf(
                TinyAsrWord(text = "Hello", startMs = 0L, endMs = 300L, join = false),
                TinyAsrWord(text = "-world", startMs = 300L, endMs = 600L, join = true),
                TinyAsrWord(text = "\n\nNext", startMs = 700L, endMs = 1000L, join = false),
                TinyAsrWord(text = "paragraph.", startMs = 1050L, endMs = 1500L, join = false),
                TinyAsrWord(text = "After", startMs = 3000L, endMs = 3300L, join = false),
                TinyAsrWord(text = "pause.", startMs = 3350L, endMs = 3800L, join = false),
            )

        assertEquals(
            "WEBVTT\n\n" +
                "00:00:00.000 --> 00:00:00.600\n" +
                "Hello-world\n\n" +
                "00:00:00.700 --> 00:00:01.500\n" +
                "Next paragraph.\n\n" +
                "00:00:03.000 --> 00:00:03.800\n" +
                "After pause.\n",
            WebVttFormatter.formatTinyAsrWords(words),
        )
    }
}
