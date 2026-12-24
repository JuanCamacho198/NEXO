package com.nexo.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobookCueParserTest {
    @Test
    fun `parses WebVTT cues with identifiers, tags, and settings`() {
        val vtt =
            """
            WEBVTT

            intro
            00:00:01.000 --> 00:00:04.500 align:start
            <v Narrator>Hello <b>world</b></v>

            00:05.000 --> 00:08.250
            Second
            line
            """.trimIndent()

        val cues = AudiobookCueParser.parseVtt(vtt)

        assertEquals(2, cues.size)
        assertEquals(AudiobookCue(1_000L, 4_500L, "Hello world"), cues[0])
        assertEquals(AudiobookCue(5_000L, 8_250L, "Second line"), cues[1])
    }

    @Test
    fun `parses JSON cue arrays and wrapped cue objects`() {
        val arrayJson =
            """
            [
              {"startMs": 0, "endMs": 1500, "text": "One"},
              {"start": 1500, "end": 3200, "content": "Two"}
            ]
            """.trimIndent()
        val wrappedJson =
            """
            {"cues": [{"startMs": 100, "endMs": 200, "text": "Wrapped"}]}
            """.trimIndent()

        assertEquals(
            listOf(AudiobookCue(0L, 1_500L, "One"), AudiobookCue(1_500L, 3_200L, "Two")),
            AudiobookCueParser.parseJson(arrayJson),
        )
        assertEquals(
            listOf(AudiobookCue(100L, 200L, "Wrapped")),
            AudiobookCueParser.parseJson(wrappedJson),
        )
        assertTrue(AudiobookCueParser.parseJson("not json").isEmpty())
    }

    @Test
    fun `plain text fallback distributes paragraphs proportionally across the chapter`() {
        val text = "aaaa\n\nbb\n\ncccccc"
        val cues = AudiobookCueParser.fromPlainText(text, chapterDurationMs = 12_000L)

        assertEquals(3, cues.size)
        assertEquals(listOf("aaaa", "bb", "cccccc"), cues.map { it.text })
        assertEquals(0L, cues[0].startMs)
        assertEquals(4_000L, cues[0].endMs)
        assertEquals(4_000L, cues[1].startMs)
        assertEquals(6_000L, cues[1].endMs)
        assertEquals(6_000L, cues[2].startMs)
        assertEquals(12_000L, cues[2].endMs)
    }

    @Test
    fun `plain text fallback handles duration zero with a default paragraph duration`() {
        val cues = AudiobookCueParser.fromPlainText("First\n\nSecond", chapterDurationMs = 0L)
        assertEquals(2, cues.size)
        assertEquals(0L, cues[0].startMs)
        assertEquals(5_000L, cues[0].endMs)
        assertEquals(5_000L, cues[1].startMs)
        assertEquals(10_000L, cues[1].endMs)
    }

    @Test
    fun `parseAuto detects VTT, JSON, and plain text by extension and content`() {
        val vtt = AudiobookCueParser.parseAuto("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHi", "x.txt")
        assertEquals(listOf(AudiobookCue(0L, 1_000L, "Hi")), vtt)

        val json = AudiobookCueParser.parseAuto("""[{"startMs":0,"endMs":1000,"text":"A"}]""", "x.txt")
        assertEquals("A", json.single().text)

        val txt = AudiobookCueParser.parseAuto("Hello world", "x.txt", chapterDurationMs = 3_000L)
        assertEquals(3_000L, txt.single().endMs)
    }

    @Test
    fun `activeCue picks the window containing the playback position`() {
        val cues =
            listOf(
                AudiobookCue(0L, 1_000L, "A"),
                AudiobookCue(1_000L, 2_000L, "B"),
                AudiobookCue(2_000L, 3_000L, "C"),
            )

        assertEquals("A", AudiobookCueParser.activeCue(cues, 0L)?.text)
        assertEquals("B", AudiobookCueParser.activeCue(cues, 1_500L)?.text)
        assertEquals("C", AudiobookCueParser.activeCue(cues, 2_999L)?.text)
        assertEquals("C", AudiobookCueParser.activeCue(cues, 4_000L)?.text)
        assertNull(AudiobookCueParser.activeCue(emptyList(), 0L))
    }
}
