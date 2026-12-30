package com.nexo.data.audiobook

import com.nexo.domain.model.CatalogFileSource
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class TinyAsrModelRegistryAndPluginTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `TranscriptionModels registers tinyasr-en-es-it-pt with canonical companion files`() {
        val model = TranscriptionModels.find(TranscriptionModels.TINYASR_MODEL_ID)
        assertNotNull(model)
        requireNotNull(model)
        assertEquals("tinyasr", model.engine)
        assertEquals("TinyASR (ES/EN/IT/PT)", model.label)
        assertEquals(38_731_524L, model.approxSizeBytes)
        assertEquals(listOf("en", "es", "it", "pt"), model.languages)
        assertEquals(
            "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-es-it-pt.tzf.gz",
            model.downloadUrl,
        )
        assertFalse(model.isDefault)
        assertEquals(4, model.companionFiles.size)
        assertEquals(
            listOf("en-es-it-pt.tzf.gz", "silero_vad.onnx.gz", "tinypar.tpar.gz", "tinylid.bin.gz"),
            model.companionFiles.map { it.fileName },
        )
        assertEquals(model.approxSizeBytes, model.companionFiles.sumOf { it.approxSizeBytes })
    }

    @Test
    fun `TinyAsrTranscriptionEngine delegates to installed ASR plugin gateway`() =
        runTest {
            val audioFile = tempFolder.newFile("chapter1.m4b").apply { writeText("audio") }
            val modelDir = tempFolder.newFolder("models")
            var installed = false
            var lastModelId: String? = null
            var lastLang: String? = null
            val gateway =
                object : AsrPluginGateway {
                    override fun isPluginInstalled(): Boolean = installed

                    override suspend fun isModelInstalled(modelId: String): Boolean = true

                    override suspend fun getModelSizeBytes(modelId: String): Long = 38_731_524L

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
                    ): Result<String> {
                        lastModelId = modelId
                        lastLang = language
                        return Result.success("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHola")
                    }
                }

            val engine = TinyAsrTranscriptionEngine(gateway)
            assertFalse(engine.isAvailable())
            assertTrue(engine.transcribeChapter(audioFile, modelDir, "es").isFailure)

            installed = true
            assertTrue(engine.isAvailable())
            val res = engine.transcribeChapter(audioFile, modelDir, "es")
            assertTrue(res.isSuccess)
            assertEquals(TranscriptionModels.TINYASR_MODEL_ID, lastModelId)
            assertEquals("es", lastLang)
        }

    @Test
    fun `TranscriptionModelManager verifies companion sha256 and bundles tar for plugin install`() =
        runTest {
            val file1Bytes = "fake-tzf-gz".toByteArray()
            val file2Bytes = "fake-vad-gz".toByteArray()
            val customModel =
                TranscriptionModel(
                    id = TranscriptionModels.TINYASR_MODEL_ID,
                    engine = "tinyasr",
                    label = "TinyASR Test",
                    approxSizeBytes = (file1Bytes.size + file2Bytes.size).toLong(),
                    languages = listOf("en", "es"),
                    downloadUrl = "https://example.invalid/en-es-it-pt.tzf.gz",
                    isDefault = false,
                    companionFiles =
                        listOf(
                            TranscriptionModelFile(
                                fileName = "en-es-it-pt.tzf.gz",
                                downloadUrl = "https://example.invalid/en-es-it-pt.tzf.gz",
                                approxSizeBytes = file1Bytes.size.toLong(),
                                sha256 = sha256Hex(file1Bytes),
                            ),
                            TranscriptionModelFile(
                                fileName = "silero_vad.onnx.gz",
                                downloadUrl = "https://example.invalid/silero_vad.onnx.gz",
                                approxSizeBytes = file2Bytes.size.toLong(),
                                sha256 = sha256Hex(file2Bytes),
                            ),
                        ),
                )

            var receivedTarBytes: ByteArray? = null
            val installedModels = mutableSetOf<String>()
            val gateway =
                object : AsrPluginGateway {
                    override fun isPluginInstalled(): Boolean = true

                    override suspend fun isModelInstalled(modelId: String): Boolean = modelId in installedModels

                    override suspend fun getModelSizeBytes(modelId: String): Long = if (modelId in installedModels) 40_000_000L else 0L

                    override suspend fun deleteModel(modelId: String): Boolean = installedModels.remove(modelId)

                    override suspend fun installModel(
                        modelId: String,
                        archiveFile: File,
                        onProgress: (Float) -> Unit,
                    ): Result<Unit> {
                        receivedTarBytes = archiveFile.readBytes()
                        onProgress(1f)
                        installedModels.add(modelId)
                        return Result.success(Unit)
                    }

                    override suspend fun transcribe(
                        audioFile: File,
                        modelId: String,
                        language: String?,
                        onProgress: (Float) -> Unit,
                    ): Result<String> = Result.success("WEBVTT\n")
                }

            val source =
                object : CatalogFileSource {
                    override suspend fun download(
                        url: String,
                        destination: File,
                        onProgress: (Long, Long?) -> Unit,
                    ) {
                        val bytes = if (url.endsWith("en-es-it-pt.tzf.gz")) file1Bytes else file2Bytes
                        destination.writeBytes(bytes)
                        onProgress(bytes.size.toLong(), bytes.size.toLong())
                    }
                }

            val modelsDir = tempFolder.newFolder("models")
            val manager =
                TranscriptionModelManager(
                    fileSource = source,
                    modelsDir = modelsDir,
                    registry = listOf(customModel),
                    pluginGateway = gateway,
                )

            val events = manager.download(customModel.id).toList()
            val terminal = events.last()
            assertTrue("Expected Success, got $terminal", terminal is TranscriptionDownloadState.Success)
            assertNotNull(receivedTarBytes)
            assertTrue(receivedTarBytes!!.size >= 512 * 4)
            assertFalse("Temp model dir should be cleaned up", File(modelsDir, customModel.id).exists())
        }

    @Test
    fun `TranscriptionModelManager fails download when companion sha256 mismatches`() =
        runTest {
            val customModel =
                TranscriptionModel(
                    id = TranscriptionModels.TINYASR_MODEL_ID,
                    engine = "tinyasr",
                    label = "TinyASR Bad Hash",
                    approxSizeBytes = 10L,
                    languages = listOf("en"),
                    downloadUrl = "https://example.invalid/en-es-it-pt.tzf.gz",
                    isDefault = false,
                    companionFiles =
                        listOf(
                            TranscriptionModelFile(
                                fileName = "en-es-it-pt.tzf.gz",
                                downloadUrl = "https://example.invalid/en-es-it-pt.tzf.gz",
                                approxSizeBytes = 10L,
                                sha256 = "0".repeat(64),
                            ),
                        ),
                )
            val source =
                object : CatalogFileSource {
                    override suspend fun download(
                        url: String,
                        destination: File,
                        onProgress: (Long, Long?) -> Unit,
                    ) {
                        destination.writeBytes("tampered".toByteArray())
                        onProgress(8L, 8L)
                    }
                }
            val manager =
                TranscriptionModelManager(
                    fileSource = source,
                    modelsDir = tempFolder.newFolder("models-bad"),
                    registry = listOf(customModel),
                )

            val terminal = manager.download(customModel.id).toList().last()
            assertTrue("Expected Failed, got $terminal", terminal is TranscriptionDownloadState.Failed)
            assertTrue((terminal as TranscriptionDownloadState.Failed).message.contains("SHA-256"))
        }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
