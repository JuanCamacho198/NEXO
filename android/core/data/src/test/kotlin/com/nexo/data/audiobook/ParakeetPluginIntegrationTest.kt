package com.nexo.data.audiobook

import com.nexo.domain.model.CatalogFileSource
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private class FakeAsrPluginGateway(
    var installed: Boolean = false,
    var installedModelSizeBytes: Long = 640_000_000L,
    var vttResponse: String = "WEBVTT\n\n00:00:00.000 --> 00:00:02.000\nHello from Parakeet",
) : AsrPluginGateway {
    val installedModels = mutableSetOf<String>()
    var lastInstallArchiveExistsDuringCall: Boolean = false
    var lastTranscribedModelId: String? = null
    var lastTranscribedLanguage: String? = null
    var deletedModels = mutableListOf<String>()

    override fun isPluginInstalled(): Boolean = installed

    override suspend fun isModelInstalled(modelId: String): Boolean = modelId in installedModels

    override suspend fun getModelSizeBytes(modelId: String): Long =
        if (modelId in installedModels) installedModelSizeBytes else 0L

    override suspend fun deleteModel(modelId: String): Boolean {
        deletedModels += modelId
        return installedModels.remove(modelId)
    }

    override suspend fun installModel(
        modelId: String,
        archiveFile: File,
        onProgress: (Float) -> Unit,
    ): Result<Unit> {
        lastInstallArchiveExistsDuringCall = archiveFile.isFile
        onProgress(0.5f)
        onProgress(1.0f)
        installedModels += modelId
        return Result.success(Unit)
    }

    override suspend fun transcribe(
        audioFile: File,
        modelId: String,
        language: String?,
        onProgress: (Float) -> Unit,
    ): Result<String> {
        lastTranscribedModelId = modelId
        lastTranscribedLanguage = language
        onProgress(1.0f)
        return Result.success(vttResponse)
    }
}

class ParakeetPluginIntegrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `ParakeetTranscriptionEngine reports availability from plugin gateway`() {
        assertFalse(ParakeetTranscriptionEngine(null).isAvailable())

        val gateway = FakeAsrPluginGateway(installed = false)
        val engine = ParakeetTranscriptionEngine(gateway)
        assertFalse(engine.isAvailable())

        gateway.installed = true
        assertTrue(engine.isAvailable())
    }

    @Test
    fun `ParakeetTranscriptionEngine delegates transcribeChapter when plugin installed`() =
        runTest {
            val audioFile = tempFolder.newFile("chapter1.mp3").apply { writeText("fake-audio") }
            val modelDir = tempFolder.newFolder("models")
            val gateway = FakeAsrPluginGateway(installed = false)
            val engine = ParakeetTranscriptionEngine(gateway)

            val unavailable = engine.transcribeChapter(audioFile, modelDir, "es")
            assertTrue(unavailable.isFailure)
            assertTrue(unavailable.exceptionOrNull() is TranscriptionRuntimeUnavailableException)

            gateway.installed = true
            val result = engine.transcribeChapter(audioFile, modelDir, "es")
            assertTrue(result.isSuccess)
            assertEquals(gateway.vttResponse, result.getOrNull())
            assertEquals(TranscriptionModels.PARAKEET_MODEL_ID, gateway.lastTranscribedModelId)
            assertEquals("es", gateway.lastTranscribedLanguage)
        }

    @Test
    fun `TranscriptionModelManager installs Parakeet into plugin and cleans temp archive`() =
        runTest {
            val modelsDir = tempFolder.newFolder("transcription-models")
            val gateway = FakeAsrPluginGateway(installed = true, installedModelSizeBytes = 641_234_567L)
            val fakeSource =
                object : CatalogFileSource {
                    override suspend fun download(
                        url: String,
                        destination: File,
                        onProgress: (Long, Long?) -> Unit,
                    ) {
                        destination.writeBytes(ByteArray(1024) { 1 })
                        onProgress(1024L, 1024L)
                    }
                }
            val manager =
                TranscriptionModelManager(
                    fileSource = fakeSource,
                    modelsDir = modelsDir,
                    pluginGateway = gateway,
                )

            val events = manager.download(TranscriptionModels.PARAKEET_MODEL_ID).toList()
            val terminal = events.last()
            assertTrue("Expected Success, got $terminal", terminal is TranscriptionDownloadState.Success)
            assertEquals(641_234_567L, (terminal as TranscriptionDownloadState.Success).sizeBytes)
            assertTrue(gateway.lastInstallArchiveExistsDuringCall)
            assertTrue(TranscriptionModels.PARAKEET_MODEL_ID in gateway.installedModels)

            val tempArchive = manager.modelFile(TranscriptionModels.PARAKEET_MODEL_ID)
            assertFalse("Temp .tar.bz2 archive must be deleted after plugin install", tempArchive?.exists() == true)

            val parakeetStatus = manager.statuses().first { it.model.id == TranscriptionModels.PARAKEET_MODEL_ID }
            assertTrue(parakeetStatus.installed)
            assertEquals(641_234_567L, parakeetStatus.sizeBytes)

            assertTrue(manager.deleteModel(TranscriptionModels.PARAKEET_MODEL_ID))
            assertEquals(listOf(TranscriptionModels.PARAKEET_MODEL_ID), gateway.deletedModels)
            val afterDelete = manager.statuses().first { it.model.id == TranscriptionModels.PARAKEET_MODEL_ID }
            assertFalse(afterDelete.installed)
            assertEquals(0L, afterDelete.sizeBytes)
        }
}
