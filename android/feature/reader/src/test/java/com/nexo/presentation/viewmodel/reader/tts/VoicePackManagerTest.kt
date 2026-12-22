package com.nexo.presentation.viewmodel.reader.tts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

        // Honest real HTTP Content-Length sizes (not understated placeholders)
        assertEquals(334, kokoro.sizeMb)
        assertEquals(64, VoicePackCatalog.findById("piper-es-mx")!!.sizeMb)
        assertEquals(64, VoicePackCatalog.findById("piper-es-es")!!.sizeMb)
        assertEquals(110, VoicePackCatalog.findById("piper-es-ar")!!.sizeMb)
    }

    @Test
    fun `initial statuses mark device installed and neural packs not installed`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            val manager = VoicePackManager(modelsRootDir = root, scope = this, ioDispatcher = dispatcher)

            val statuses = manager.statuses.value
            assertEquals(VoicePackStatus.Installed(installedBytes = 0L), statuses[VoicePackCatalog.DEVICE_ID])
            assertEquals(VoicePackStatus.NotInstalled, statuses[VoicePackCatalog.KOKORO_HD_ID])
            assertEquals(VoicePackStatus.NotInstalled, statuses[VoicePackCatalog.PIPER_ES_MX_ID])
            assertEquals(0L, manager.totalStorageBytes.value)
        }

    @Test
    fun `download extracts tar bz2 verifies sha256 writes manifest atomically and resolves Piper files`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            val archiveBytes =
                buildTarBz2(
                    mapOf(
                        "vits-piper-es_MX-ald-medium/es_MX-ald-medium.onnx" to "fake-piper-onnx-weights".toByteArray(),
                        "vits-piper-es_MX-ald-medium/tokens.txt" to "a 1\nb 2\n".toByteArray(),
                        "vits-piper-es_MX-ald-medium/espeak-ng-data/phontab" to "espeak-data".toByteArray(),
                    ),
                )
            val expectedSha = sha256Hex(archiveBytes)

            val customCatalog =
                VoicePackCatalog.packs.map {
                    if (it.id == VoicePackCatalog.PIPER_ES_MX_ID) it.copy(sha256 = expectedSha) else it
                }

            val downloader =
                VoicePackDownloader { _, targetFile, _, onProgress ->
                    targetFile.parentFile?.mkdirs()
                    targetFile.writeBytes(archiveBytes)
                    onProgress(archiveBytes.size.toLong(), archiveBytes.size.toLong())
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

            val installedStatus = manager.statuses.value[VoicePackCatalog.PIPER_ES_MX_ID]
            assertTrue("Expected Installed status, got $installedStatus", installedStatus is VoicePackStatus.Installed)
            val expectedBytes = manager.packStorageBytes(VoicePackCatalog.PIPER_ES_MX_ID)
            assertTrue(expectedBytes > 0L)
            assertEquals(expectedBytes, (installedStatus as VoicePackStatus.Installed).installedBytes)
            assertEquals(expectedBytes, manager.totalStorageBytes.value)
            assertTrue(manager.isInstalled(VoicePackCatalog.PIPER_ES_MX_ID))
            assertTrue(File(manager.packDir(VoicePackCatalog.PIPER_ES_MX_ID), VoicePackManager.MANIFEST_FILE_NAME).isFile)

            // Re-scanning on disk reports the same installedBytes
            manager.refreshStatuses()
            assertEquals(
                VoicePackStatus.Installed(installedBytes = expectedBytes),
                manager.statuses.value[VoicePackCatalog.PIPER_ES_MX_ID],
            )

            val resolved = manager.resolveModelFiles(VoicePackCatalog.PIPER_ES_MX_ID)
            assertTrue("Expected InstalledModelFiles.Piper, got $resolved", resolved is InstalledModelFiles.Piper)
            val piper = resolved as InstalledModelFiles.Piper
            assertEquals("es_MX-ald-medium.onnx", piper.model.name)
            assertEquals("tokens.txt", piper.tokens.name)
            assertEquals("espeak-ng-data", piper.dataDir.name)
            assertTrue(piper.dataDir.isDirectory)

            val freed = manager.deletePack(VoicePackCatalog.PIPER_ES_MX_ID)
            assertTrue(freed > 0L)
            assertEquals(VoicePackStatus.NotInstalled, manager.statuses.value[VoicePackCatalog.PIPER_ES_MX_ID])
            assertFalse(manager.isInstalled(VoicePackCatalog.PIPER_ES_MX_ID))
            assertNull(manager.resolveModelFiles(VoicePackCatalog.PIPER_ES_MX_ID))
            assertEquals(0L, manager.totalStorageBytes.value)
        }

    @Test
    fun `download extracts Kokoro tar bz2 with nested folder and resolves Kokoro model files`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            val archiveBytes =
                buildTarBz2(
                    mapOf(
                        "kokoro-multi-lang-v1_0/model.int8.onnx" to "kokoro-int8-weights".toByteArray(),
                        "kokoro-multi-lang-v1_0/voices.bin" to "kokoro-voices".toByteArray(),
                        "kokoro-multi-lang-v1_0/tokens.txt" to "tok 0\n".toByteArray(),
                        "kokoro-multi-lang-v1_0/espeak-ng-data/en_dict" to "dict".toByteArray(),
                    ),
                )

            val downloader =
                VoicePackDownloader { _, targetFile, _, onProgress ->
                    targetFile.parentFile?.mkdirs()
                    targetFile.writeBytes(archiveBytes)
                    onProgress(archiveBytes.size.toLong(), archiveBytes.size.toLong())
                }

            val manager =
                VoicePackManager(
                    modelsRootDir = root,
                    scope = this,
                    ioDispatcher = dispatcher,
                    downloader = downloader,
                )

            manager.downloadPack(VoicePackCatalog.KOKORO_HD_ID)?.join()
            advanceUntilIdle()

            val kokoroStatus = manager.statuses.value[VoicePackCatalog.KOKORO_HD_ID]
            assertTrue("Expected Installed status, got $kokoroStatus", kokoroStatus is VoicePackStatus.Installed)
            assertEquals(
                manager.packStorageBytes(VoicePackCatalog.KOKORO_HD_ID),
                (kokoroStatus as VoicePackStatus.Installed).installedBytes,
            )
            val resolved = manager.resolveModelFiles(VoicePackCatalog.KOKORO_HD_ID)
            assertNotNull(resolved)
            assertTrue(resolved is InstalledModelFiles.Kokoro)
            val kokoro = resolved as InstalledModelFiles.Kokoro
            assertEquals("model.int8.onnx", kokoro.model.name)
            assertEquals("voices.bin", kokoro.voices.name)
            assertEquals("tokens.txt", kokoro.tokens.name)
            assertEquals("espeak-ng-data", kokoro.dataDir.name)
            assertTrue(kokoro.dataDir.isDirectory)
        }

    @Test
    fun `download extracts zip voice pack archive cleanly`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            val zipBytes =
                buildZip(
                    mapOf(
                        "piper-zip-root/model.onnx" to "zip-piper-model".toByteArray(),
                        "piper-zip-root/tokens.txt" to "x 1".toByteArray(),
                        "piper-zip-root/espeak-ng-data/phontab" to "data".toByteArray(),
                    ),
                )

            val customCatalog =
                VoicePackCatalog.packs.map {
                    if (it.id == VoicePackCatalog.PIPER_ES_AR_ID) {
                        it.copy(downloadUrl = "https://example.invalid/piper.zip")
                    } else {
                        it
                    }
                }

            val downloader =
                VoicePackDownloader { _, targetFile, _, onProgress ->
                    targetFile.parentFile?.mkdirs()
                    targetFile.writeBytes(zipBytes)
                    onProgress(zipBytes.size.toLong(), zipBytes.size.toLong())
                }

            val manager =
                VoicePackManager(
                    modelsRootDir = root,
                    scope = this,
                    ioDispatcher = dispatcher,
                    catalog = customCatalog,
                    downloader = downloader,
                )

            manager.downloadPack(VoicePackCatalog.PIPER_ES_AR_ID)?.join()
            advanceUntilIdle()

            val arStatus = manager.statuses.value[VoicePackCatalog.PIPER_ES_AR_ID]
            assertTrue("Expected Installed status, got $arStatus", arStatus is VoicePackStatus.Installed)
            assertEquals(
                manager.packStorageBytes(VoicePackCatalog.PIPER_ES_AR_ID),
                (arStatus as VoicePackStatus.Installed).installedBytes,
            )
            val resolved = manager.resolveModelFiles(VoicePackCatalog.PIPER_ES_AR_ID)
            assertTrue(resolved is InstalledModelFiles.Piper)
        }

    @Test
    fun `zip slip traversal entry is blocked and transitions pack to Error`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            val maliciousZip =
                buildZip(
                    mapOf(
                        "../../escaped-zip-slip.txt" to "pwned".toByteArray(),
                    ),
                )

            val downloader =
                VoicePackDownloader { _, targetFile, _, onProgress ->
                    targetFile.parentFile?.mkdirs()
                    targetFile.writeBytes(maliciousZip)
                    onProgress(maliciousZip.size.toLong(), maliciousZip.size.toLong())
                }

            val manager =
                VoicePackManager(
                    modelsRootDir = root,
                    scope = this,
                    ioDispatcher = dispatcher,
                    downloader = downloader,
                )

            manager.downloadPack(VoicePackCatalog.PIPER_ES_ES_ID)?.join()
            advanceUntilIdle()

            val status = manager.statuses.value[VoicePackCatalog.PIPER_ES_ES_ID]
            assertTrue("Expected Error status for zip-slip, got $status", status is VoicePackStatus.Error)
            assertFalse(manager.isInstalled(VoicePackCatalog.PIPER_ES_ES_ID))
            assertFalse(File(root.parentFile, "escaped-zip-slip.txt").exists())
            assertFalse(File(root, "escaped-zip-slip.txt").exists())
        }

    @Test
    fun `tar bz2 path traversal entry is blocked and transitions pack to Error`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            val maliciousTarBz2 =
                buildTarBz2(
                    mapOf(
                        "../../../escaped-tar-slip.txt" to "pwned".toByteArray(),
                    ),
                )

            val downloader =
                VoicePackDownloader { _, targetFile, _, onProgress ->
                    targetFile.parentFile?.mkdirs()
                    targetFile.writeBytes(maliciousTarBz2)
                    onProgress(maliciousTarBz2.size.toLong(), maliciousTarBz2.size.toLong())
                }

            val manager =
                VoicePackManager(
                    modelsRootDir = root,
                    scope = this,
                    ioDispatcher = dispatcher,
                    downloader = downloader,
                )

            manager.downloadPack(VoicePackCatalog.KOKORO_HD_ID)?.join()
            advanceUntilIdle()

            val status = manager.statuses.value[VoicePackCatalog.KOKORO_HD_ID]
            assertTrue("Expected Error status for tar-slip, got $status", status is VoicePackStatus.Error)
            assertFalse(manager.isInstalled(VoicePackCatalog.KOKORO_HD_ID))
            assertFalse(File(root, "escaped-tar-slip.txt").exists())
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

    private fun buildTarBz2(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        BZip2CompressorOutputStream(baos).use { bzOut ->
            TarArchiveOutputStream(bzOut).use { tarOut ->
                tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                for ((name, bytes) in entries) {
                    val entry = TarArchiveEntry(name)
                    entry.size = bytes.size.toLong()
                    tarOut.putArchiveEntry(entry)
                    tarOut.write(bytes)
                    tarOut.closeArchiveEntry()
                }
            }
        }
        return baos.toByteArray()
    }

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zipOut ->
            for ((name, bytes) in entries) {
                zipOut.putNextEntry(ZipEntry(name))
                zipOut.write(bytes)
                zipOut.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
