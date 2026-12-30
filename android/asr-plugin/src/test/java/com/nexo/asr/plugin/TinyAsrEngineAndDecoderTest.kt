package com.nexo.asr.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

private class FakeTinyAsrBackend(
    private val available: Boolean = true,
    private val detectedLanguage: String? = "es",
) : TinyAsrBackend {
    var loadCount = 0
    var releaseCount = 0
    var detectCount = 0
    var startedLanguage: String? = null
    val pushedChunkSizes = mutableListOf<Int>()
    var closedSessionHandle = 0L

    override fun isAvailable(): Boolean = available

    override fun load(
        asrPath: String,
        vadPath: String,
        paraPath: String?,
        lidPath: String?,
        threads: Int,
    ): Long {
        loadCount++
        return 100L + loadCount
    }

    override fun release(modelsHandle: Long) {
        releaseCount++
    }

    override fun supportedLangs(modelsHandle: Long): Array<String> = arrayOf("en", "es", "it", "pt")

    override fun detectLanguage(
        modelsHandle: Long,
        pcm16k: FloatArray,
    ): String? {
        detectCount++
        return detectedLanguage
    }

    override fun startSession(
        modelsHandle: Long,
        language: String?,
        beam: Int,
    ): Long {
        startedLanguage = language
        return 999L
    }

    override fun pushPcm(
        sessionHandle: Long,
        pcm16k: FloatArray,
    ): Array<TinyAsrWord> {
        pushedChunkSizes.add(pcm16k.size)
        return if (pushedChunkSizes.size == 1) {
            arrayOf(TinyAsrWord(text = "Capítulo", startMs = 0L, endMs = 450L, join = false))
        } else {
            emptyArray()
        }
    }

    override fun finishSession(sessionHandle: Long): Array<TinyAsrWord> = arrayOf(TinyAsrWord(text = "uno.", startMs = 500L, endMs = 950L, join = false))

    override fun closeSession(sessionHandle: Long) {
        closedSessionHandle = sessionHandle
    }
}

class TinyAsrEngineAndDecoderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `TinyAsrNative handles missing native library gracefully on JVM`() {
        assertFalse(TinyAsrNative.isLibraryLoaded)
        assertNotNull(TinyAsrNative.loadError)
    }

    @Test
    fun `TinyAsrEngine streams chunks with auto LID and caches loaded model`() {
        val modelDir = tempFolder.newFolder("tinyasr-en-es-it-pt")
        File(modelDir, "en-es-it-pt.tzf").writeText("tzf")
        File(modelDir, "silero_vad.onnx").writeText("vad")
        File(modelDir, "tinylid.bin").writeText("lid")
        val modelFiles = TinyAsrEngine.resolveModelFiles(modelDir)
        assertNotNull(modelFiles)

        val backend = FakeTinyAsrBackend(detectedLanguage = "es")
        val engine = TinyAsrEngine(backend)

        val vtt =
            engine.transcribeStreaming(
                modelId = "tinyasr-en-es-it-pt",
                modelFiles = modelFiles!!,
                language = null,
                streamChunks = { onChunk ->
                    onChunk(FloatArray(16_000) { 0.1f }, 0.5f)
                    onChunk(FloatArray(16_000) { 0.2f }, 1.0f)
                },
            )

        assertEquals(1, backend.loadCount)
        assertEquals(1, backend.detectCount)
        assertEquals("es", backend.startedLanguage)
        assertEquals(listOf(16_000, 16_000), backend.pushedChunkSizes)
        assertEquals(999L, backend.closedSessionHandle)
        assertTrue(vtt.contains("00:00:00.000 --> 00:00:00.950"))
        assertTrue(vtt.contains("Capítulo uno."))

        // Second call with explicit language reuses cached model and skips LID.
        engine.transcribeStreaming(
            modelId = "tinyasr-en-es-it-pt",
            modelFiles = modelFiles,
            language = "en",
            streamChunks = { onChunk -> onChunk(FloatArray(8_000), 1.0f) },
        )
        assertEquals(1, backend.loadCount)
        assertEquals(1, backend.detectCount)
        assertEquals("en", backend.startedLanguage)

        engine.releaseIfMatches("tinyasr-en-es-it-pt")
        assertEquals(1, backend.releaseCount)
    }

    @Test
    fun `resolveModelFiles requires both tzf and silero_vad`() {
        val incompleteDir = tempFolder.newFolder("incomplete")
        File(incompleteDir, "en-es-it-pt.tzf").writeText("tzf")
        assertNull(TinyAsrEngine.resolveModelFiles(incompleteDir))

        File(incompleteDir, "silero_vad.onnx").writeText("vad")
        val resolved = TinyAsrEngine.resolveModelFiles(incompleteDir)
        assertNotNull(resolved)
        assertNull(resolved!!.para)
        assertNull(resolved.lid)
    }

    @Test
    fun `StreamingLinearResampler matches full-buffer resampleLinear across chunk boundaries`() {
        val inputRate = 44_100
        val targetRate = AudioPcmDecoder.TARGET_SAMPLE_RATE
        val fullInput = FloatArray(inputRate * 2) { i -> (i % 1000) / 1000f }

        val fullResampled = AudioPcmDecoder.resampleLinear(fullInput, inputRate, targetRate)

        val streaming = AudioPcmDecoder.StreamingLinearResampler(inputRate, targetRate)
        val collected = mutableListOf<Float>()
        val chunkSize = 4_096
        var offset = 0
        while (offset < fullInput.size) {
            val end = minOf(offset + chunkSize, fullInput.size)
            val piece = streaming.process(fullInput.copyOfRange(offset, end))
            for (s in piece) collected.add(s)
            offset = end
        }
        for (s in streaming.flush()) collected.add(s)

        assertEquals(fullResampled.size, collected.size)
        for (i in fullResampled.indices) {
            assertTrue(
                "Sample mismatch at index $i: expected=${fullResampled[i]}, actual=${collected[i]}",
                abs(fullResampled[i] - collected[i]) < 1e-4f,
            )
        }
    }
}
