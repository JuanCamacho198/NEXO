package com.nexo.presentation.viewmodel.reader.tts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class VoicePackManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `catalog exposes all 5 required contract tiers`() {
        val ids = VoicePackCatalog.packs.map { it.id }
        assertEquals(
            listOf("device", "kokoro-hd", "piper-es-mx", "piper-es-es", "piper-es-ar"),
            ids,
        )
        val kokoro = VoicePackCatalog.findById("kokoro-hd")!!
        assertEquals(4, kokoro.speakers.size)
        assertTrue(VoicePackCatalog.findById("device")!!.isBuiltIn)
    }

    @Test
    fun `initial statuses mark device installed and neural packs not installed`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            val manager = VoicePackManager(modelsRootDir = root, scope = this, ioDispatcher = dispatcher)

            val statuses = manager.statuses.value
            assertEquals(VoicePackStatus.Installed, statuses[VoicePackCatalog.DEVICE_ID])
            assertEquals(VoicePackStatus.NotInstalled, statuses[VoicePackCatalog.KOKORO_HD_ID])
            assertEquals(VoicePackStatus.NotInstalled, statuses[VoicePackCatalog.PIPER_ES_MX_ID])
            assertEquals(0L, manager.totalStorageBytes.value)
        }

    @Test
    fun `download verifies sha256 writes manifest atomically and tracks storage`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            val payload = "simulated-piper-onnx-model-bytes".toByteArray()
            val expectedSha =
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(payload)
                    .joinToString("") { "%02x".format(it) }

            val customCatalog =
                VoicePackCatalog.packs.map {
                    if (it.id == VoicePackCatalog.PIPER_ES_MX_ID) it.copy(sha256 = expectedSha) else it
                }

            val downloader =
                VoicePackDownloader { _, targetFile, _, onProgress ->
                    targetFile.parentFile?.mkdirs()
                    targetFile.writeBytes(payload)
                    onProgress(payload.size.toLong(), payload.size.toLong())
                }

            val manager =
                VoicePackManager(
                    modelsRootDir = root,
                    scope = this,
                    ioDispatcher = dispatcher,
                    catalog = customCatalog,
                    downloader = downloader,
                )

            manager.downloadPack(VoicePackCatalog.PIPER_ES_MX_ID)?.join()
            advanceUntilIdle()

            assertEquals(VoicePackStatus.Installed, manager.statuses.value[VoicePackCatalog.PIPER_ES_MX_ID])
            assertTrue(manager.isInstalled(VoicePackCatalog.PIPER_ES_MX_ID))
            assertTrue(File(manager.packDir(VoicePackCatalog.PIPER_ES_MX_ID), VoicePackManager.MANIFEST_FILE_NAME).isFile)
            assertTrue(manager.totalStorageBytes.value >= payload.size.toLong())

            val freed = manager.deletePack(VoicePackCatalog.PIPER_ES_MX_ID)
            assertTrue(freed >= payload.size.toLong())
            assertEquals(VoicePackStatus.NotInstalled, manager.statuses.value[VoicePackCatalog.PIPER_ES_MX_ID])
            assertFalse(manager.isInstalled(VoicePackCatalog.PIPER_ES_MX_ID))
            assertEquals(0L, manager.totalStorageBytes.value)
        }

    @Test
    fun `sha256 mismatch transitions to Error and removes partial file`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            val customCatalog =
                VoicePackCatalog.packs.map {
                    if (it.id == VoicePackCatalog.PIPER_ES_ES_ID) {
                        it.copy(sha256 = "0000000000000000000000000000000000000000000000000000000000000000")
                    } else {
                        it
                    }
                }
            val downloader =
                VoicePackDownloader { _, targetFile, _, onProgress ->
                    targetFile.parentFile?.mkdirs()
                    targetFile.writeBytes("corrupted-bytes".toByteArray())
                    onProgress(15L, 15L)
                }

            val manager =
                VoicePackManager(
                    modelsRootDir = root,
                    scope = this,
                    ioDispatcher = dispatcher,
                    catalog = customCatalog,
                    downloader = downloader,
                )

            manager.downloadPack(VoicePackCatalog.PIPER_ES_ES_ID)?.join()
            advanceUntilIdle()

            val status = manager.statuses.value[VoicePackCatalog.PIPER_ES_ES_ID]
            assertTrue(status is VoicePackStatus.Error)
            assertFalse(manager.isInstalled(VoicePackCatalog.PIPER_ES_ES_ID))
            assertFalse(File(manager.packDir(VoicePackCatalog.PIPER_ES_ES_ID), VoicePackManager.MANIFEST_FILE_NAME).exists())
        }

    @Test
    fun `cancelDownload stops job cleans partial state and resets to NotInstalled`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            val gate = CompletableDeferred<Unit>()
            val downloader =
                VoicePackDownloader { _, targetFile, _, onProgress ->
                    targetFile.parentFile?.mkdirs()
                    targetFile.writeBytes("partial".toByteArray())
                    onProgress(7L, 100L)
                    gate.await()
                }

            val manager =
                VoicePackManager(
                    modelsRootDir = root,
                    scope = this,
                    ioDispatcher = dispatcher,
                    downloader = downloader,
                )

            manager.downloadPack(VoicePackCatalog.KOKORO_HD_ID)
            testScheduler.runCurrent()

            assertTrue(manager.statuses.value[VoicePackCatalog.KOKORO_HD_ID] is VoicePackStatus.Downloading)
            manager.cancelDownload(VoicePackCatalog.KOKORO_HD_ID)
            advanceUntilIdle()

            assertEquals(VoicePackStatus.NotInstalled, manager.statuses.value[VoicePackCatalog.KOKORO_HD_ID])
            assertFalse(manager.isInstalled(VoicePackCatalog.KOKORO_HD_ID))
        }
}
