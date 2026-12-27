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
import java.util.UUID
import java.util.concurrent.CancellationException

/**
 * Extracts `.tar.bz2` model archives into `modelsRootDir/<modelId>/` with strict
 * Zip-Slip path traversal protection and single-root-directory normalization.
 */
object ModelArchiveExtractor {
    private const val COPY_BUFFER_SIZE = 32 * 1024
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
        if (!modelsRootDir.exists() && !modelsRootDir.mkdirs()) {
            throw IOException("Failed to create models directory: ${modelsRootDir.absolutePath}")
        }

        val stagingDir = File(modelsRootDir, ".tmp-$modelId-${UUID.randomUUID()}")
        if (!stagingDir.mkdirs()) {
            throw IOException("Failed to create staging directory: ${stagingDir.absolutePath}")
        }

        val targetDir = File(modelsRootDir, modelId)
        val canonicalStaging = stagingDir.canonicalPath

        try {
            val countingStream = CountingInputStream(BufferedInputStream(inputStream))
            BZip2CompressorInputStream(countingStream).use { bz2Stream ->
                TarArchiveInputStream(bz2Stream).use { tarStream ->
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
                            val outFile = File(stagingDir, sanitizedRelativePath)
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
                            } else {
                                val parent = outFile.parentFile
                                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                                    throw IOException("Failed to create parent directory: $parent")
                                }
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

                        if (totalBytes > 0L) {
                            val fraction = (countingStream.bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f)
                            onProgress(fraction)
                        }

                        entry = tarStream.nextEntry
                    }
                }
            }

            val normalizedSource = unwrapSingleRootDirectory(stagingDir)
            if (targetDir.exists() && !targetDir.deleteRecursively()) {
                throw IOException("Failed to clear existing model directory: $targetDir")
            }

            if (!normalizedSource.renameTo(targetDir)) {
                normalizedSource.copyRecursively(targetDir, overwrite = true)
            }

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

    private fun unwrapSingleRootDirectory(stagingDir: File): File {
        val children = stagingDir.listFiles().orEmpty()
        if (children.size == 1 && children[0].isDirectory) {
            return children[0]
        }
        return stagingDir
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
