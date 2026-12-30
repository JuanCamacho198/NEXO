package com.nexo.asr.plugin

import android.os.ParcelFileDescriptor
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.zip.GZIPInputStream

/**
 * Extracts `.tar.bz2`, `.gz`, and TinyASR `.tar` bundles of `.gz` model files into
 * `modelsRootDir/<modelId>/` with strict Zip-Slip path traversal protection,
 * optional SHA-256 verification, and single-root-directory normalization.
 */
object ModelArchiveExtractor {
    private const val COPY_BUFFER_SIZE = 32 * 1024
    private const val MAX_INTERMEDIATE_PROGRESS = 0.99f
    private const val GZIP_MAGIC_BYTE_0 = 0x1F
    private const val GZIP_MAGIC_BYTE_1 = 0x8B
    private const val HEADER_PEEK_BYTES = 16
    private const val HEX_MASK = 0xFF
    private const val HEX_NIBBLE_MASK = 0x0F
    private const val HEX_SHIFT = 4
    private const val HEX_ALPHABET = "0123456789abcdef"
    private const val GZ_SUFFIX = ".gz"
    private val SAFE_MODEL_ID_REGEX = Regex("^[A-Za-z0-9._-]+$")

    fun extractTarBz2(
        archivePfd: ParcelFileDescriptor,
        modelsRootDir: File,
        modelId: String,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): File {
        val totalBytes = archivePfd.statSize
        FileInputStream(archivePfd.fileDescriptor).use { fis ->
            return extractTarBz2(
                inputStream = fis,
                totalBytes = totalBytes,
                modelsRootDir = modelsRootDir,
                modelId = modelId,
                onProgress = onProgress,
                isCancelled = isCancelled,
            )
        }
    }

    fun extractTarBz2(
        inputStream: InputStream,
        totalBytes: Long,
        modelsRootDir: File,
        modelId: String,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): File {
        validateModelId(modelId)
        ensureModelsRoot(modelsRootDir)

        val stagingDir = createStagingDir(modelsRootDir, modelId)
        val targetDir = File(modelsRootDir, modelId)

        try {
            val countingStream = CountingInputStream(BufferedInputStream(inputStream))
            BZip2CompressorInputStream(countingStream).use { bz2Stream ->
                TarArchiveInputStream(bz2Stream).use { tarStream ->
                    extractTarEntries(
                        tarStream = tarStream,
                        stagingDir = stagingDir,
                        countingStream = countingStream,
                        totalBytes = totalBytes,
                        decompressGzipEntries = false,
                        expectedSha256ByFile = emptyMap(),
                        onProgress = onProgress,
                        isCancelled = isCancelled,
                    )
                }
            }

            promoteStagingDir(stagingDir, targetDir)
            onProgress(1f)
            return targetDir
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            throw t
        } finally {
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
        }
    }

    fun extractGzip(
        archivePfd: ParcelFileDescriptor,
        modelsRootDir: File,
        modelId: String,
        outputFileName: String,
        expectedSha256: String? = null,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): File {
        validateModelId(modelId)
        val safeName =
            validateAndNormalizeEntryName(outputFileName)
                ?: throw SecurityException("Invalid outputFileName: '$outputFileName'")
        val targetFile = File(File(modelsRootDir, modelId), safeName)
        val totalBytes = archivePfd.statSize
        FileInputStream(archivePfd.fileDescriptor).use { fis ->
            return extractGzip(
                inputStream = fis,
                totalBytes = totalBytes,
                targetFile = targetFile,
                expectedSha256 = expectedSha256,
                onProgress = onProgress,
                isCancelled = isCancelled,
            )
        }
    }

    fun extractGzip(
        inputStream: InputStream,
        totalBytes: Long,
        targetFile: File,
        expectedSha256: String? = null,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): File {
        val parentDir = targetFile.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            throw IOException("Failed to create target directory: ${parentDir.absolutePath}")
        }

        val stagingFile = File(parentDir ?: File("."), ".tmp-${targetFile.name}-${UUID.randomUUID()}")
        try {
            val countingStream = CountingInputStream(BufferedInputStream(inputStream))
            val digest = MessageDigest.getInstance("SHA-256")
            val digestStream = DigestInputStream(countingStream, digest)
            decompressGzipStream(
                compressedStream = digestStream,
                outFile = stagingFile,
                countingStream = countingStream,
                totalBytes = totalBytes,
                onProgress = onProgress,
                isCancelled = isCancelled,
            )
            drainStream(digestStream)

            if (!expectedSha256.isNullOrBlank()) {
                val actualHex = toHexString(digest.digest())
                verifySha256(actualHex = actualHex, expectedHex = expectedSha256, label = targetFile.name)
            }

            if (targetFile.exists() && !targetFile.delete()) {
                throw IOException("Failed to replace existing file: ${targetFile.absolutePath}")
            }
            if (!stagingFile.renameTo(targetFile)) {
                stagingFile.copyTo(targetFile, overwrite = true)
                stagingFile.delete()
            }
            onProgress(1f)
            return targetFile
        } catch (t: Throwable) {
            stagingFile.delete()
            throw t
        } finally {
            if (stagingFile.exists()) {
                stagingFile.delete()
            }
        }
    }

    fun extractTinyAsrBundle(
        archivePfd: ParcelFileDescriptor,
        modelsRootDir: File,
        modelId: String,
        defaultGzipOutputName: String = TinyAsrEngine.DEFAULT_ASR_FILE_NAME,
        expectedSha256ByFile: Map<String, String> = TinyAsrEngine.KNOWN_SHA256_BY_FILE,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): File {
        val totalBytes = archivePfd.statSize
        FileInputStream(archivePfd.fileDescriptor).use { fis ->
            return extractTinyAsrBundle(
                inputStream = fis,
                totalBytes = totalBytes,
                modelsRootDir = modelsRootDir,
                modelId = modelId,
                defaultGzipOutputName = defaultGzipOutputName,
                expectedSha256ByFile = expectedSha256ByFile,
                onProgress = onProgress,
                isCancelled = isCancelled,
            )
        }
    }

    fun extractTinyAsrBundle(
        inputStream: InputStream,
        totalBytes: Long,
        modelsRootDir: File,
        modelId: String,
        defaultGzipOutputName: String = TinyAsrEngine.DEFAULT_ASR_FILE_NAME,
        expectedSha256ByFile: Map<String, String> = TinyAsrEngine.KNOWN_SHA256_BY_FILE,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): File {
        validateModelId(modelId)
        ensureModelsRoot(modelsRootDir)

        val buffered = BufferedInputStream(inputStream)
        val isGzip = peekIsGzip(buffered)
        val stagingDir = createStagingDir(modelsRootDir, modelId)
        val targetDir = File(modelsRootDir, modelId)

        try {
            if (isGzip) {
                val safeOutput =
                    validateAndNormalizeEntryName(defaultGzipOutputName)
                        ?: throw SecurityException("Invalid output name: '$defaultGzipOutputName'")
                val expectedSha = expectedSha256ByFile["$safeOutput$GZ_SUFFIX"]
                extractGzip(
                    inputStream = buffered,
                    totalBytes = totalBytes,
                    targetFile = File(stagingDir, safeOutput),
                    expectedSha256 = expectedSha,
                    onProgress = { fraction -> onProgress(fraction.coerceIn(0f, MAX_INTERMEDIATE_PROGRESS)) },
                    isCancelled = isCancelled,
                )
            } else {
                val countingStream = CountingInputStream(buffered)
                TarArchiveInputStream(countingStream).use { tarStream ->
                    extractTarEntries(
                        tarStream = tarStream,
                        stagingDir = stagingDir,
                        countingStream = countingStream,
                        totalBytes = totalBytes,
                        decompressGzipEntries = true,
                        expectedSha256ByFile = expectedSha256ByFile,
                        onProgress = onProgress,
                        isCancelled = isCancelled,
                    )
                }
            }

            promoteStagingDir(stagingDir, targetDir)
            onProgress(1f)
            return targetDir
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            throw t
        } finally {
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
        }
    }

    fun sha256Hex(bytes: ByteArray): String = toHexString(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return toHexString(digest.digest())
    }

    fun verifySha256(
        actualHex: String,
        expectedHex: String,
        label: String,
    ) {
        if (!actualHex.equals(expectedHex.trim(), ignoreCase = true)) {
            throw SecurityException(
                "SHA-256 mismatch for $label: expected ${expectedHex.trim()}, got $actualHex",
            )
        }
    }

    internal fun validateModelId(modelId: String) {
        if (modelId.isBlank() ||
            modelId == "." ||
            modelId == ".." ||
            !SAFE_MODEL_ID_REGEX.matches(modelId)
        ) {
            throw SecurityException("Invalid modelId: '$modelId'")
        }
    }

    internal fun validateAndNormalizeEntryName(rawName: String): String? {
        if (rawName.isEmpty()) return null
        if (rawName.contains('\u0000')) {
            throw SecurityException("Zip-Slip detected (null byte): $rawName")
        }

        val normalized = rawName.replace('\\', '/')
        if (normalized.startsWith("/")) {
            throw SecurityException("Zip-Slip detected (absolute path): $rawName")
        }
        // Reject Windows drive-letter paths such as "C:/..."
        if (normalized.length >= 2 && normalized[1] == ':' && normalized[0].isLetter()) {
            throw SecurityException("Zip-Slip detected (drive path): $rawName")
        }

        val segments = normalized.split('/')
        val cleanSegments = mutableListOf<String>()
        for (segment in segments) {
            when (segment) {
                "", "." -> continue
                ".." -> throw SecurityException("Zip-Slip detected (parent traversal): $rawName")
                else -> cleanSegments.add(segment)
            }
        }

        if (cleanSegments.isEmpty()) return null
        return cleanSegments.joinToString(File.separator)
    }

    private fun extractTarEntries(
        tarStream: TarArchiveInputStream,
        stagingDir: File,
        countingStream: CountingInputStream,
        totalBytes: Long,
        decompressGzipEntries: Boolean,
        expectedSha256ByFile: Map<String, String>,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val canonicalStaging = stagingDir.canonicalPath
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var entry: TarArchiveEntry? = tarStream.nextEntry
        while (entry != null) {
            if (isCancelled()) {
                throw CancellationException("Model installation cancelled")
            }
            if (entry.isSymbolicLink || entry.isLink) {
                throw SecurityException("Tar archive contains disallowed link entry: ${entry.name}")
            }

            val sanitizedRelativePath = validateAndNormalizeEntryName(entry.name)
            if (sanitizedRelativePath != null) {
                extractSingleTarEntry(
                    tarStream = tarStream,
                    entry = entry,
                    stagingDir = stagingDir,
                    canonicalStaging = canonicalStaging,
                    sanitizedRelativePath = sanitizedRelativePath,
                    decompressGzipEntries = decompressGzipEntries,
                    expectedSha256ByFile = expectedSha256ByFile,
                    buffer = buffer,
                    isCancelled = isCancelled,
                )
            }

            if (totalBytes > 0L) {
                val fraction =
                    (countingStream.bytesRead.toFloat() / totalBytes.toFloat())
                        .coerceIn(0f, MAX_INTERMEDIATE_PROGRESS)
                onProgress(fraction)
            }
            entry = tarStream.nextEntry
        }
    }

    @Suppress("LongParameterList")
    private fun extractSingleTarEntry(
        tarStream: TarArchiveInputStream,
        entry: TarArchiveEntry,
        stagingDir: File,
        canonicalStaging: String,
        sanitizedRelativePath: String,
        decompressGzipEntries: Boolean,
        expectedSha256ByFile: Map<String, String>,
        buffer: ByteArray,
        isCancelled: () -> Boolean,
    ) {
        val isGzEntry = decompressGzipEntries && !entry.isDirectory && sanitizedRelativePath.endsWith(GZ_SUFFIX)
        val outputRelativePath =
            if (isGzEntry) {
                sanitizedRelativePath.removeSuffix(GZ_SUFFIX)
            } else {
                sanitizedRelativePath
            }
        val outFile = File(stagingDir, outputRelativePath)
        val canonicalOut = outFile.canonicalPath
        if (canonicalOut != canonicalStaging &&
            !canonicalOut.startsWith(canonicalStaging + File.separator)
        ) {
            throw SecurityException("Zip-Slip detected for entry: ${entry.name}")
        }

        if (entry.isDirectory) {
            if (!outFile.exists() && !outFile.mkdirs()) {
                throw IOException("Failed to create directory: $outFile")
            }
            return
        }

        val parent = outFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create parent directory: $parent")
        }

        if (isGzEntry) {
            val baseName = sanitizedRelativePath.substringAfterLast(File.separator)
            val expectedSha = expectedSha256ByFile[baseName]
            val digest = MessageDigest.getInstance("SHA-256")
            val digestStream = DigestInputStream(NonClosingInputStream(tarStream), digest)
            decompressGzipStream(
                compressedStream = digestStream,
                outFile = outFile,
                countingStream = null,
                totalBytes = -1L,
                onProgress = {},
                isCancelled = isCancelled,
            )
            drainStream(digestStream)
            if (!expectedSha.isNullOrBlank()) {
                verifySha256(actualHex = toHexString(digest.digest()), expectedHex = expectedSha, label = baseName)
            }
        } else {
            FileOutputStream(outFile).use { fos ->
                while (true) {
                    if (isCancelled()) {
                        throw CancellationException("Model installation cancelled")
                    }
                    val read = tarStream.read(buffer)
                    if (read == -1) break
                    fos.write(buffer, 0, read)
                }
            }
        }
    }

    private fun decompressGzipStream(
        compressedStream: InputStream,
        outFile: File,
        countingStream: CountingInputStream?,
        totalBytes: Long,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        GZIPInputStream(NonClosingInputStream(compressedStream)).use { gzip ->
            FileOutputStream(outFile).use { fos ->
                while (true) {
                    if (isCancelled()) {
                        throw CancellationException("Model installation cancelled")
                    }
                    val read = gzip.read(buffer)
                    if (read == -1) break
                    fos.write(buffer, 0, read)
                    if (countingStream != null && totalBytes > 0L) {
                        val fraction =
                            (countingStream.bytesRead.toFloat() / totalBytes.toFloat())
                                .coerceIn(0f, MAX_INTERMEDIATE_PROGRESS)
                        onProgress(fraction)
                    }
                }
            }
        }
    }

    private fun drainStream(stream: InputStream) {
        val sink = ByteArray(COPY_BUFFER_SIZE)
        while (stream.read(sink) != -1) {
            // Drain any unread trailing bytes so SHA-256 covers the full input.
        }
    }

    private fun peekIsGzip(buffered: BufferedInputStream): Boolean {
        buffered.mark(HEADER_PEEK_BYTES)
        val b0 = buffered.read()
        val b1 = buffered.read()
        buffered.reset()
        return b0 == GZIP_MAGIC_BYTE_0 && b1 == GZIP_MAGIC_BYTE_1
    }

    private fun ensureModelsRoot(modelsRootDir: File) {
        if (!modelsRootDir.exists() && !modelsRootDir.mkdirs()) {
            throw IOException("Failed to create models directory: ${modelsRootDir.absolutePath}")
        }
    }

    private fun createStagingDir(
        modelsRootDir: File,
        modelId: String,
    ): File {
        val stagingDir = File(modelsRootDir, ".tmp-$modelId-${UUID.randomUUID()}")
        if (!stagingDir.mkdirs()) {
            throw IOException("Failed to create staging directory: ${stagingDir.absolutePath}")
        }
        return stagingDir
    }

    private fun promoteStagingDir(
        stagingDir: File,
        targetDir: File,
    ) {
        val normalizedSource = unwrapSingleRootDirectory(stagingDir)
        if (targetDir.exists() && !targetDir.deleteRecursively()) {
            throw IOException("Failed to clear existing model directory: $targetDir")
        }
        if (!normalizedSource.renameTo(targetDir)) {
            normalizedSource.copyRecursively(targetDir, overwrite = true)
        }
    }

    private fun unwrapSingleRootDirectory(stagingDir: File): File {
        val children = stagingDir.listFiles().orEmpty()
        if (children.size == 1 && children[0].isDirectory) {
            return children[0]
        }
        return stagingDir
    }

    private fun toHexString(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and HEX_MASK
            chars[i * 2] = HEX_ALPHABET[v ushr HEX_SHIFT]
            chars[i * 2 + 1] = HEX_ALPHABET[v and HEX_NIBBLE_MASK]
        }
        return String(chars)
    }

    private class NonClosingInputStream(
        input: InputStream,
    ) : FilterInputStream(input) {
        override fun close() {
            // Intentionally keep the underlying stream open for digest draining or tar iteration.
        }
    }

    private class CountingInputStream(
        input: InputStream,
    ) : FilterInputStream(input) {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val value = super.read()
            if (value != -1) bytesRead++
            return value
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            val count = super.read(b, off, len)
            if (count > 0) bytesRead += count
            return count
        }
    }
}
