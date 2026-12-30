package com.nexo.presentation.feature.audiobook

import androidx.compose.ui.graphics.Color
import com.nexo.data.audiobook.AsrPluginGateway
import com.nexo.data.audiobook.AudiobookCue
import com.nexo.data.audiobook.AudiobookTranscriptionEngine
import com.nexo.data.audiobook.ParakeetTranscriptionEngine
import com.nexo.data.audiobook.TinyAsrTranscriptionEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AudiobookTranscriptSearchAndAvailabilityTest {
    private val sampleCues =
        listOf(
            AudiobookCue(startMs = 0L, endMs = 4_000L, text = "Sing to me of the man, Muse, the man of twists and turns."),
            AudiobookCue(startMs = 4_000L, endMs = 8_500L, text = "Driven time and again off course once he had plundered Troy."),
            AudiobookCue(startMs = 8_500L, endMs = 12_000L, text = "Many cities of men he saw and learned their minds."),
        )

    @Test
    fun `findTranscriptMatches finds case-insensitive words and phrases with exact cue startMs`() {
        val matches = findTranscriptMatches(sampleCues, "  MAN  ")

        assertEquals(2, matches.size)
        assertEquals(0, matches[0].cueIndex)
        assertEquals(0L, matches[0].cue.startMs)
        assertEquals(listOf(18 until 21, 33 until 36), matches[0].ranges)
        assertEquals(2, matches[1].cueIndex)
        assertEquals(8_500L, matches[1].cue.startMs)
        assertEquals(listOf(0 until 3), matches[1].ranges)
        assertEquals(3, countTranscriptOccurrences(matches))

        val phraseMatches = findTranscriptMatches(sampleCues, "plundered troy")
        assertEquals(1, phraseMatches.size)
        assertEquals(1, phraseMatches[0].cueIndex)
        assertEquals(4_000L, phraseMatches[0].cue.startMs)
    }

    @Test
    fun `findTranscriptMatches returns empty for blank or non-matching queries`() {
        assertTrue(findTranscriptMatches(sampleCues, "").isEmpty())
        assertTrue(findTranscriptMatches(sampleCues, "   ").isEmpty())
        assertTrue(findTranscriptMatches(sampleCues, "Odysseus").isEmpty())
        assertEquals(0, countTranscriptOccurrences(emptyList()))
    }

    @Test
    fun `buildCueAnnotatedText highlights search matches inside cue text`() {
        val annotated =
            buildCueAnnotatedText(
                cue = sampleCues[0],
                trackIndex = 0,
                highlights = emptyList(),
                selection = null,
                selectionColor = Color.Yellow,
                searchQuery = "man",
                searchHighlightColor = Color.Cyan,
            )

        assertEquals(2, annotated.spanStyles.size)
        assertEquals(18, annotated.spanStyles[0].start)
        assertEquals(21, annotated.spanStyles[0].end)
        assertEquals(33, annotated.spanStyles[1].start)
        assertEquals(36, annotated.spanStyles[1].end)
    }

    @Test
    fun `default Android transcription engines report unavailable so UI hides local generation`() {
        assertFalse(isLocalTranscriptionAvailable())
        assertFalse(transcriptionEngineForModel("whisper").isAvailable())
        assertFalse(transcriptionEngineForModel("parakeet").isAvailable())
        assertFalse(transcriptionEngineForModel("tinyasr").isAvailable())
    }

    @Test
    fun `isLocalTranscriptionAvailable returns true when an available engine is supplied`() {
        val availableFake =
            object : AudiobookTranscriptionEngine {
                override val engineId: String = "whisper"

                override fun isAvailable(): Boolean = true

                override suspend fun transcribeChapter(
                    audioFile: File,
                    modelDir: File,
                    language: String?,
                ): Result<String> = Result.success("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHello")
            }

        assertTrue(isLocalTranscriptionAvailable(listOf(availableFake)))
    }

    @Test
    fun `Parakeet engine backed by installed plugin enables local transcription`() {
        val installedGateway =
            object : AsrPluginGateway {
                override fun isPluginInstalled(): Boolean = true

                override suspend fun isModelInstalled(modelId: String): Boolean = true

                override suspend fun getModelSizeBytes(modelId: String): Long = 0L

                override suspend fun deleteModel(modelId: String): Boolean = true

                override suspend fun installModel(
                    modelId: String,
                    archiveFile: File,
                    onProgress: (Float) -> Unit,
                ): Result<Unit> = Result.success(Unit)

                override suspend fun transcribe(
                    audioFile: File,
                    modelId: String,
                    language: String?,
                    onProgress: (Float) -> Unit,
                ): Result<String> = Result.success("WEBVTT")
            }
        val parakeet = ParakeetTranscriptionEngine(installedGateway)
        val tinyAsr = TinyAsrTranscriptionEngine(installedGateway)
        assertTrue(isLocalTranscriptionAvailable(defaultTranscriptionEngines(parakeet, tinyAsr)))
        assertTrue(transcriptionEngineForModel("parakeet", parakeet, tinyAsr).isAvailable())
        assertTrue(transcriptionEngineForModel("tinyasr", parakeet, tinyAsr).isAvailable())
    }
}
