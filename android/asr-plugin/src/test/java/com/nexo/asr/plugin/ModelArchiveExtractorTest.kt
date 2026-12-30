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
import java.util.zip.GZIPOutputStream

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

    @Test
    fun `extracts gzip file and validates expected sha256`() {
        val payload = "tinyasr-binary-model-payload-12345".toByteArray()
        val gzipped = gzip(payload)
        val expectedSha = ModelArchiveExtractor.sha256Hex(gzipped)
        val outFile = File(tempFolder.newFolder("gz-out"), "en-es-it-pt.tzf")
        val progress = mutableListOf<Float>()

        val result =
            ModelArchiveExtractor.extractGzip(
                inputStream = ByteArrayInputStream(gzipped),
                totalBytes = gzipped.size.toLong(),
                targetFile = outFile,
                expectedSha256 = expectedSha,
                onProgress = { progress.add(it) },
            )

        assertEquals(outFile, result)
        assertEquals("tinyasr-binary-model-payload-12345", outFile.readText())
        assertEquals(1f, progress.last())
    }

    @Test
    fun `rejects gzip file when sha256 mismatches and leaves no output`() {
        val gzipped = gzip("corrupted-or-tampered-bytes".toByteArray())
        val outFile = File(tempFolder.newFolder("gz-bad"), "en-es-it-pt.tzf")

        assertThrows(SecurityException::class.java) {
            ModelArchiveExtractor.extractGzip(
                inputStream = ByteArrayInputStream(gzipped),
                totalBytes = gzipped.size.toLong(),
                targetFile = outFile,
                expectedSha256 = "0".repeat(64),
            )
        }

        assertFalse(outFile.exists())
    }

    @Test
    fun `extracts tinyasr tar bundle of gz files with per-file sha256 verification`() {
        val asrGz = gzip("asr-model-bytes".toByteArray())
        val vadGz = gzip("vad-onnx-bytes".toByteArray())
        val paraGz = gzip("tinypar-bytes".toByteArray())
        val lidGz = gzip("tinylid-bytes".toByteArray())
        val bundle =
            buildTar(
                mapOf(
                    "en-es-it-pt.tzf.gz" to asrGz,
                    "silero_vad.onnx.gz" to vadGz,
                    "tinypar.tpar.gz" to paraGz,
                    "tinylid.bin.gz" to lidGz,
                ),
            )
        val checksums =
            mapOf(
                "en-es-it-pt.tzf.gz" to ModelArchiveExtractor.sha256Hex(asrGz),
                "silero_vad.onnx.gz" to ModelArchiveExtractor.sha256Hex(vadGz),
                "tinypar.tpar.gz" to ModelArchiveExtractor.sha256Hex(paraGz),
                "tinylid.bin.gz" to ModelArchiveExtractor.sha256Hex(lidGz),
            )
        val modelsRoot = tempFolder.newFolder("models")

        val resultDir =
            ModelArchiveExtractor.extractTinyAsrBundle(
                inputStream = ByteArrayInputStream(bundle),
                totalBytes = bundle.size.toLong(),
                modelsRootDir = modelsRoot,
                modelId = "tinyasr-en-es-it-pt",
                expectedSha256ByFile = checksums,
            )

        assertEquals("asr-model-bytes", File(resultDir, "en-es-it-pt.tzf").readText())
        assertEquals("vad-onnx-bytes", File(resultDir, "silero_vad.onnx").readText())
        assertEquals("tinypar-bytes", File(resultDir, "tinypar.tpar").readText())
        assertEquals("tinylid-bytes", File(resultDir, "tinylid.bin").readText())
        assertTrue(TinyAsrEngine.resolveModelFiles(resultDir) != null)
    }

    @Test
    fun `rejects tinyasr tar bundle on sha256 mismatch`() {
        val asrGz = gzip("asr-model-bytes".toByteArray())
        val bundle = buildTar(mapOf("en-es-it-pt.tzf.gz" to asrGz))
        val modelsRoot = tempFolder.newFolder("models")

        assertThrows(SecurityException::class.java) {
            ModelArchiveExtractor.extractTinyAsrBundle(
                inputStream = ByteArrayInputStream(bundle),
                totalBytes = bundle.size.toLong(),
                modelsRootDir = modelsRoot,
                modelId = "tinyasr-en-es-it-pt",
                expectedSha256ByFile = mapOf("en-es-it-pt.tzf.gz" to "f".repeat(64)),
            )
        }

        assertFalse(File(modelsRoot, "tinyasr-en-es-it-pt").exists())
    }

    private fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun buildTar(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(out).use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for ((name, data) in entries) {
                val entry = TarArchiveEntry(name, true)
                entry.size = data.size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(data)
                tar.closeArchiveEntry()
            }
        }
        return out.toByteArray()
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
