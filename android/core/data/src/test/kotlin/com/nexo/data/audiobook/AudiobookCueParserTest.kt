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

    @Test
    fun `WebVTT inline word timestamps strip clean text and produce exact char offsets`() {
        val vtt =
            """
            WEBVTT

            00:00:01.000 --> 00:00:05.000
            La <00:00:01.350>mayoría <00:00:01.900>de <00:00:02.100>las <00:00:02.450>personas
            """.trimIndent()

        val cue = AudiobookCueParser.parseVtt(vtt).single()

        assertEquals("La mayoría de las personas", cue.text)
        assertEquals(
            listOf("La", "mayoría", "de", "las", "personas"),
            cue.words.map { it.text },
        )
        assertEquals(listOf(1_000L, 1_350L, 1_900L, 2_100L, 2_450L), cue.words.map { it.startMs })
        assertEquals(listOf(1_350L, 1_900L, 2_100L, 2_450L, 5_000L), cue.words.map { it.endMs })
        cue.words.forEach { word ->
            assertEquals(word.text, cue.text.substring(word.charStart, word.charEnd))
        }
        assertEquals(listOf(0, 3, 11, 14, 18), cue.words.map { it.charStart })
        assertEquals(listOf(2, 10, 13, 17, 26), cue.words.map { it.charEnd })
    }

    @Test
    fun `WebVTT word timestamps survive formatting tags and roundtrip through toVtt`() {
        val vtt =
            """
            WEBVTT

            00:00:02.000 --> 00:00:06.000
            <v Narrator>Hola <00:00:02.500><b>mundo</b> <00:00:03.250>cruel</v>
            """.trimIndent()

        val cue = AudiobookCueParser.parseVtt(vtt).single()
        assertEquals("Hola mundo cruel", cue.text)
        assertEquals(listOf("Hola", "mundo", "cruel"), cue.words.map { it.text })
        assertEquals(listOf(2_000L, 2_500L, 3_250L), cue.words.map { it.startMs })
        cue.words.forEach { word ->
            assertEquals(word.text, cue.text.substring(word.charStart, word.charEnd))
        }

        val roundtripped = AudiobookCueParser.parseVtt(AudiobookCueParser.toVtt(listOf(cue))).single()
        assertEquals(cue.text, roundtripped.text)
        assertEquals(cue.words, roundtripped.words)
    }

    @Test
    fun `proportional fallback weights words by length plus punctuation pauses`() {
        val cue = AudiobookCue(startMs = 0L, endMs = 6_000L, text = "Hi, there. Ok")

        val words = AudiobookCueParser.resolveCueWords(cue)

        assertEquals(listOf("Hi,", "there.", "Ok"), words.map { it.text })
        assertEquals(listOf(0L, 1_765L, 5_294L), words.map { it.startMs })
        assertEquals(listOf(1_765L, 5_294L, 6_000L), words.map { it.endMs })
        assertEquals(listOf(0, 4, 11), words.map { it.charStart })
        assertEquals(listOf(3, 10, 13), words.map { it.charEnd })
        assertEquals(words, AudiobookCueParser.resolveCueWords(cue))
    }

    @Test
    fun `proportional fallback gives comma-terminated word a longer share than length alone`() {
        val withoutPunctuation = AudiobookCue(startMs = 0L, endMs = 1_000L, text = "a bb")
        val withPunctuation = AudiobookCue(startMs = 0L, endMs = 1_000L, text = "a, bb")

        val plainWords = AudiobookCueParser.resolveCueWords(withoutPunctuation)
        val punctuatedWords = AudiobookCueParser.resolveCueWords(withPunctuation)

        assertEquals(333L, plainWords[0].endMs)
        assertEquals(667L, punctuatedWords[0].endMs)
    }

    @Test
    fun `proportional fallback preserves inline words and covers the whole cue`() {
        val inlineWord = AudiobookWordTiming("One", 100L, 400L, 0, 3)
        val inlineCue = AudiobookCue(startMs = 100L, endMs = 500L, text = "One", words = listOf(inlineWord))
        assertEquals(listOf(inlineWord), AudiobookCueParser.resolveCueWords(inlineCue))

        val fallbackCue = AudiobookCue(startMs = 1_000L, endMs = 2_000L, text = "Hello world")
        val words = AudiobookCueParser.resolveCueWords(fallbackCue)
        assertEquals(1_000L, words.first().startMs)
        assertEquals(2_000L, words.last().endMs)
        assertEquals("Hello world", words.joinToString(" ") { it.text })
        assertEquals(emptyList<AudiobookWordTiming>(), AudiobookCueParser.resolveCueWords(AudiobookCue(0L, 1_000L, "   ")))
    }

    @Test
    fun `findActiveWordIndex returns the half-open word window or minus one`() {
        val words =
            listOf(
                AudiobookWordTiming("La", 1_000L, 1_350L, 0, 2),
                AudiobookWordTiming("mayoría", 1_350L, 1_900L, 3, 10),
                AudiobookWordTiming("de", 1_900L, 2_100L, 11, 13),
            )

        assertEquals(-1, AudiobookCueParser.findActiveWordIndex(words, 999L))
        assertEquals(0, AudiobookCueParser.findActiveWordIndex(words, 1_000L))
        assertEquals(0, AudiobookCueParser.findActiveWordIndex(words, 1_349L))
        assertEquals(1, AudiobookCueParser.findActiveWordIndex(words, 1_350L))
        assertEquals(2, AudiobookCueParser.findActiveWordIndex(words, 2_099L))
        assertEquals(-1, AudiobookCueParser.findActiveWordIndex(words, 2_100L))
        assertEquals(-1, AudiobookCueParser.findActiveWordIndex(emptyList(), 1_500L))
    }
}
