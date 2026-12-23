package com.nexo.data.audiobook

import com.nexo.data.remote.supabase.AudiobookTranscript
import com.nexo.data.remote.supabase.SupabaseAudiobookTranscriptRow
import com.nexo.data.remote.supabase.resolveAudiobookTranscript
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Runs every shared case in `packages/sync-contract-fixtures/audiobook-transcript.json`. */
class AudiobookTranscriptContractTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val fixture: JsonObject by lazy {
        json.parseToJsonElement(locateFixture("audiobook-transcript.json").readText()).jsonObject
    }

    @Test
    fun `model registry matches the shared contract`() {
        val defaultId = fixture.getValue("defaultModelId").jsonPrimitive.content
        assertEquals(defaultId, TranscriptionModels.DEFAULT_MODEL_ID)

        val models = fixture.getValue("models").jsonArray.map { it.jsonObject }
        assertEquals(models.size, TranscriptionModels.all.size)
        for (modelObject in models) {
            val id = modelObject.getValue("id").jsonPrimitive.content
            val model = TranscriptionModels.find(id)
            assertNotNull("registry is missing $id", model)
            requireNotNull(model)
            assertEquals(modelObject.getValue("engine").jsonPrimitive.content, model.engine)
            assertEquals(modelObject.getValue("label").jsonPrimitive.content, model.label)
            assertEquals(modelObject.getValue("approxSizeBytes").jsonPrimitive.long, model.approxSizeBytes)
            assertEquals(modelObject.getValue("downloadUrl").jsonPrimitive.content, model.downloadUrl)
            assertEquals(
                modelObject.getValue("languages").jsonArray.map { it.jsonPrimitive.content },
                model.languages,
            )
            assertEquals(modelObject.getValue("default").jsonPrimitive.booleanOrNull, model.isDefault)
        }
        assertEquals(true, TranscriptionModels.defaultModel().isDefault)
    }

    @Test
    fun `sync row sample decodes and maps to the snake_case Supabase row`() {
        val syncRow = fixture.getValue("syncRow").jsonObject
        assertEquals("public.audiobook_transcripts", syncRow.getValue("table").jsonPrimitive.content)
        assertEquals("updatedAt", syncRow.getValue("lwwField").jsonPrimitive.content)
        assertEquals("updated_at", syncRow.getValue("lwwColumn").jsonPrimitive.content)

        val sample = json.decodeFromString<AudiobookTranscript>(syncRow.getValue("sample").toString())
        assertEquals("11111111-1111-1111-1111-111111111111", sample.userId)
        assertEquals("book-1", sample.bookId)
        assertEquals(0, sample.trackIndex)
        assertEquals("whisper", sample.engine)
        assertEquals("whisper-base-q5_0", sample.modelId)
        assertEquals("en", sample.language)
        val row = SupabaseAudiobookTranscriptRow.from(sample)
        assertEquals(sample.vttContent, row.vttContent)
        assertEquals(sample.updatedAt, row.updatedAt)
        assertEquals(sample, row.toTranscript())
    }

    @Test
    fun `LWW merge cases match the shared contract`() {
        val cases = fixture.getValue("lwwCases").jsonArray.map { it.jsonObject }
        assertTrue(cases.size >= 5)
        val failures = mutableListOf<String>()
        for (case in cases) {
            val name = case.getValue("name").jsonPrimitive.content
            val input = case.getValue("input").jsonObject
            val local = input["local"]?.takeUnless { it is JsonNull }?.let { json.decodeFromString<AudiobookTranscript>(it.toString()) }
            val remote = input["remote"]?.takeUnless { it is JsonNull }?.let { json.decodeFromString<AudiobookTranscript>(it.toString()) }
            val expected = case.getValue("expected").jsonPrimitive.content
            val winner = resolveAudiobookTranscript(local, remote)
            val actual =
                when {
                    expected == "remote" && winner == remote -> "remote"
                    expected == "local" && winner == local -> "local"
                    else -> "unexpected($winner)"
                }
            if (actual != expected) {
                failures += "$name: expected $expected but got $actual"
            }
        }
        if (failures.isNotEmpty()) {
            throw AssertionError("audiobook-transcript.json LWW cases failed:\n${failures.joinToString("\n")}")
        }
    }

    @Test
    fun `VTT roundtrip cases match the shared contract`() {
        val cases = fixture.getValue("vttRoundtripCases").jsonArray.map { it.jsonObject }
        assertTrue(cases.size >= 3)
        val failures = mutableListOf<String>()
        for (case in cases) {
            val name = case.getValue("name").jsonPrimitive.content
            val vtt = case.getValue("vtt").jsonPrimitive.content
            val expected =
                case.getValue("cues").jsonArray.map { cueElement ->
                    val cue = cueElement.jsonObject
                    AudiobookCue(
                        startMs = cue.getValue("startMs").jsonPrimitive.long,
                        endMs = cue.getValue("endMs").jsonPrimitive.long,
                        text = cue.getValue("text").jsonPrimitive.content,
                    )
                }
            val parsed = AudiobookCueParser.parseVtt(vtt)
            if (parsed != expected) {
                failures += "$name: parsed $parsed != $expected"
            }
            val serialized = AudiobookCueParser.toVtt(expected)
            val reparsed = AudiobookCueParser.parseVtt(serialized)
            if (reparsed != expected) {
                failures += "$name: roundtrip $reparsed != $expected (vtt=$serialized)"
            }
            val auto = AudiobookCueParser.parseAuto(vtt, "chapter.vtt")
            if (auto != expected) {
                failures += "$name: parseAuto $auto != $expected"
            }
        }
        if (failures.isNotEmpty()) {
            throw AssertionError("audiobook-transcript.json VTT cases failed:\n${failures.joinToString("\n")}")
        }
        assertNull(AudiobookCueParser.activeCue(emptyList(), 0L))
    }

    private fun locateFixture(file: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "packages/sync-contract-fixtures/$file")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$file not found above ${System.getProperty("user.dir")}")
    }
}
