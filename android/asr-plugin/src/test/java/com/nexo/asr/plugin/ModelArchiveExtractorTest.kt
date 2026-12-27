package com.nexo.asr.plugin

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class ModelArchiveExtractorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `extracts flat tar bz2 archive into model directory`() {
        val archive =
            buildTarBz2(
                mapOf(
                    "encoder.int8.onnx" to "enc-data".toByteArray(),
                    "tokens.txt" to "a 0\nb 1\n".toByteArray(),
                ),
            )
        val modelsRoot = tempFolder.newFolder("models")
        val progressUpdates = mutableListOf<Float>()

        val resultDir =
            ModelArchiveExtractor.extractTarBz2(
                inputStream = ByteArrayInputStream(archive),
                totalBytes = archive.size.toLong(),
                modelsRootDir = modelsRoot,
                modelId = "parakeet-tdt-0.6b-v3-int8",
                onProgress = { progressUpdates.add(it) },
            )

        assertEquals(File(modelsRoot, "parakeet-tdt-0.6b-v3-int8"), resultDir)
        assertEquals("enc-data", File(resultDir, "encoder.int8.onnx").readText())
        assertEquals("a 0\nb 1\n", File(resultDir, "tokens.txt").readText())
        assertEquals(1f, progressUpdates.last())
    }

    @Test
    fun `unwraps single root directory inside tar bz2 archive`() {
        val archive =
            buildTarBz2(
                mapOf(
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/encoder.int8.onnx" to "enc".toByteArray(),
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/decoder.int8.onnx" to "dec".toByteArray(),
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/joiner.int8.onnx" to "join".toByteArray(),
                    "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/tokens.txt" to "tok".toByteArray(),
                ),
            )
        val modelsRoot = tempFolder.newFolder("models")

        val resultDir =
            ModelArchiveExtractor.extractTarBz2(
                inputStream = ByteArrayInputStream(archive),
                totalBytes = archive.size.toLong(),
                modelsRootDir = modelsRoot,
                modelId = "parakeet-tdt-0.6b-v3-int8",
            )

        assertTrue(File(resultDir, "encoder.int8.onnx").isFile)
        assertTrue(File(resultDir, "decoder.int8.onnx").isFile)
        assertTrue(File(resultDir, "joiner.int8.onnx").isFile)
        assertTrue(File(resultDir, "tokens.txt").isFile)
        assertFalse(File(resultDir, "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8").exists())
    }

    @Test
    fun `blocks zip slip with parent directory traversal`() {
        val archive =
            buildTarBz2(
                mapOf(
                    "../escaped.txt" to "pwned".toByteArray(),
                ),
            )
        val modelsRoot = tempFolder.newFolder("models")

        assertThrows(SecurityException::class.java) {
            ModelArchiveExtractor.extractTarBz2(
                inputStream = ByteArrayInputStream(archive),
                totalBytes = archive.size.toLong(),
                modelsRootDir = modelsRoot,
                modelId = "parakeet-test",
            )
        }

        assertFalse(File(modelsRoot.parentFile, "escaped.txt").exists())
        assertFalse(File(modelsRoot, "escaped.txt").exists())
        assertFalse(File(modelsRoot, "parakeet-test").exists())
    }

    @Test
    fun `blocks zip slip with nested parent traversal`() {
        val archive =
            buildTarBz2(
                mapOf(
                    "nested/../../escaped.txt" to "pwned".toByteArray(),
                ),
            )
        val modelsRoot = tempFolder.newFolder("models")

        assertThrows(SecurityException::class.java) {
            ModelArchiveExtractor.extractTarBz2(
                inputStream = ByteArrayInputStream(archive),
                totalBytes = archive.size.toLong(),
                modelsRootDir = modelsRoot,
                modelId = "parakeet-test",
            )
        }

        assertFalse(File(modelsRoot, "escaped.txt").exists())
    }

    @Test
    fun `blocks zip slip with absolute path`() {
        val archive =
            buildTarBz2(
                mapOf(
                    "/etc/passwd" to "root".toByteArray(),
                ),
            )
        val modelsRoot = tempFolder.newFolder("models")

        assertThrows(SecurityException::class.java) {
            ModelArchiveExtractor.extractTarBz2(
                inputStream = ByteArrayInputStream(archive),
                totalBytes = archive.size.toLong(),
                modelsRootDir = modelsRoot,
                modelId = "parakeet-test",
            )
        }
    }

    @Test
    fun `blocks windows drive letter path and invalid modelId`() {
        assertThrows(SecurityException::class.java) {
            ModelArchiveExtractor.validateAndNormalizeEntryName("C:/Windows/evil.txt")
        }
        assertThrows(SecurityException::class.java) {
            ModelArchiveExtractor.validateModelId("../escape")
        }
        assertThrows(SecurityException::class.java) {
            ModelArchiveExtractor.validateModelId("foo/bar")
        }
    }

    private fun buildTarBz2(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        BZip2CompressorOutputStream(out).use { bz2 ->
            TarArchiveOutputStream(bz2).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                for ((name, data) in entries) {
                    val entry = TarArchiveEntry(name, true)
                    entry.size = data.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(data)
                    tar.closeArchiveEntry()
                }
            }
        }
        return out.toByteArray()
    }
}
