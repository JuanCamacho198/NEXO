package com.nexo.presentation.viewmodel.reader.tts

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

/**
 * Discovered on-disk model files for an installed neural voice pack.
 */
sealed interface InstalledModelFiles {
    data class Kokoro(
        val model: File,
        val voices: File,
        val tokens: File,
        val dataDir: File,
    ) : InstalledModelFiles

    data class Piper(
        val model: File,
        val tokens: File,
        val dataDir: File,
    ) : InstalledModelFiles
}

fun interface VoicePackDownloader {
    suspend fun download(
        url: String,
        targetFile: File,
        expectedBytes: Long,
        onProgress: (bytesDownloaded: Long, totalBytes: Long) -> Unit,
    )
}

/**
 * Default streaming HTTP downloader using [HttpURLConnection] with cooperative
 * coroutine cancellation and progress reporting.
 */
object HttpUrlConnectionVoicePackDownloader : VoicePackDownloader {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 16 * 1024
    private const val PROGRESS_EMIT_STEP_BYTES = 64 * 1024L
    private const val MAX_REDIRECTS = 5

    override suspend fun download(
        url: String,
        targetFile: File,
        expectedBytes: Long,
        onProgress: (bytesDownloaded: Long, totalBytes: Long) -> Unit,
    ) {
        val connection = openFollowingRedirects(url)
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code downloading voice model")
            }
            val contentLength = connection.contentLengthLong.takeIf { it > 0L } ?: expectedBytes
            targetFile.parentFile?.mkdirs()

            val buffer = ByteArray(BUFFER_SIZE)
            var downloaded = 0L
            var lastReported = 0L
            onProgress(0L, contentLength)

            connection.inputStream.use { input ->
                FileOutputStream(targetFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastReported >= PROGRESS_EMIT_STEP_BYTES) {
                            lastReported = downloaded
                            onProgress(downloaded, contentLength)
                        }
                    }
                    output.flush()
                }
            }
            onProgress(downloaded, if (contentLength > 0L) contentLength else downloaded)
        } finally {
            connection.disconnect()
        }
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS) {
            val conn =
                (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                }
            val code = conn.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect without Location header (HTTP $code)")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects downloading voice model")
    }
}

/**
 * Manages on-disk neural voice packs under `<filesDir>/tts-models/<packId>/`
 * following `docs/READ-ALOUD-CONTRACT.md` §3.2–3.4:
 * - `.part` temporary file during download
 * - SHA-256 verification via [MessageDigest]
 * - Real `.tar.bz2` and `.zip` extraction with zip-slip/tar-slip path traversal protection
 * - Atomic `manifest.json` commit protocol
 * - Typed model file discovery (`resolveModelFiles`) for Kokoro and Piper packs
 * - Coroutine cancellation, delete with freed-byte accounting, and total storage tracking.
 */
class VoicePackManager(
    private val modelsRootDir: File,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val catalog: List<VoicePack> = VoicePackCatalog.packs,
    private val downloader: VoicePackDownloader = HttpUrlConnectionVoicePackDownloader,
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
    ) : this(
        modelsRootDir = File(context.applicationContext.filesDir, MODELS_DIR_NAME),
        scope = scope,
    )

    private val _statuses = MutableStateFlow<Map<String, VoicePackStatus>>(emptyMap())
    val statuses: StateFlow<Map<String, VoicePackStatus>> = _statuses.asStateFlow()

    private val _totalStorageBytes = MutableStateFlow(0L)
    val totalStorageBytes: StateFlow<Long> = _totalStorageBytes.asStateFlow()

    private val activeDownloads = ConcurrentHashMap<String, Job>()

    init {
        refreshStatuses()
    }

    fun packDir(packId: String): File = File(modelsRootDir, packId)

    fun isInstalled(packId: String): Boolean {
        val pack = catalog.firstOrNull { it.id == packId } ?: return false
        if (pack.isBuiltIn) return true
        return File(packDir(packId), MANIFEST_FILE_NAME).isFile
    }

    /**
     * Resolves the extracted neural model files for an installed [packId], handling
     * nested archive root folders (e.g. `kokoro-multi-lang-v1_0/` or
     * `vits-piper-es_MX-ald-medium/`). Returns `null` if the pack is not installed,
     * built-in, or missing required files.
     */
    fun resolveModelFiles(packId: String): InstalledModelFiles? {
        val pack = catalog.firstOrNull { it.id == packId } ?: return null
        if (pack.isBuiltIn || !isInstalled(packId)) return null
        val dir = packDir(packId)
        if (!dir.isDirectory) return null

        val allEntries = dir.walkTopDown().toList()
        val files = allEntries.filter { it.isFile }
        val dirs = allEntries.filter { it.isDirectory }

        val onnxFiles = files.filter { it.name.endsWith(".onnx", ignoreCase = true) }
        val modelFile =
            onnxFiles.firstOrNull { it.name.equals("model.int8.onnx", ignoreCase = true) }
                ?: onnxFiles.firstOrNull { it.name.equals("model.onnx", ignoreCase = true) }
                ?: onnxFiles.firstOrNull()
                ?: return null

        val tokensFile = files.firstOrNull { it.name.equals("tokens.txt", ignoreCase = true) } ?: return null
        val dataDir = dirs.firstOrNull { it.name.equals("espeak-ng-data", ignoreCase = true) } ?: return null

        return when (pack.engine) {
            VoicePackEngine.SHERPA_KOKORO -> {
                val voicesFile = files.firstOrNull { it.name.equals("voices.bin", ignoreCase = true) } ?: return null
                InstalledModelFiles.Kokoro(
                    model = modelFile,
                    voices = voicesFile,
                    tokens = tokensFile,
                    dataDir = dataDir,
                )
            }
            VoicePackEngine.SHERPA_PIPER -> {
                InstalledModelFiles.Piper(
                    model = modelFile,
                    tokens = tokensFile,
                    dataDir = dataDir,
                )
            }
            VoicePackEngine.DEVICE -> null
        }
    }

    fun refreshStatuses() {
        val map = LinkedHashMap<String, VoicePackStatus>(catalog.size)
        for (pack in catalog) {
            val current = _statuses.value[pack.id]
            val dir = packDir(pack.id)
            map[pack.id] =
                when {
                    pack.isBuiltIn -> VoicePackStatus.Installed(installedBytes = 0L)
                    current is VoicePackStatus.Downloading || current is VoicePackStatus.Verifying -> current
                    File(dir, MANIFEST_FILE_NAME).isFile ->
                        VoicePackStatus.Installed(installedBytes = directorySizeBytes(dir))
                    else -> VoicePackStatus.NotInstalled
                }
        }
        _statuses.value = map
        _totalStorageBytes.value = computeTotalStorageBytes()
    }

    fun downloadPack(packId: String): Job? {
        val pack = catalog.firstOrNull { it.id == packId } ?: return null
        if (pack.isBuiltIn) return null
        if (activeDownloads[packId]?.isActive == true) return activeDownloads[packId]

        val job =
            scope.launch(ioDispatcher) {
                val dir = packDir(packId)
                val partFile = File(dir, ARCHIVE_PART_FILE_NAME)
                val stagingDir = File(dir, STAGING_DIR_NAME)
                val manifestTmp = File(dir, MANIFEST_TMP_FILE_NAME)
                val manifestFile = File(dir, MANIFEST_FILE_NAME)

                try {
                    dir.mkdirs()
                    if (partFile.exists()) partFile.delete()
                    if (stagingDir.exists()) stagingDir.deleteRecursively()
                    updateStatus(packId, VoicePackStatus.Downloading(0L, pack.sizeBytes))

                    downloader.download(
                        url = pack.downloadUrl,
                        targetFile = partFile,
                        expectedBytes = pack.sizeBytes,
                    ) { downloaded, total ->
                        updateStatus(packId, VoicePackStatus.Downloading(downloaded, total))
                    }

                    currentCoroutineContext().ensureActive()
                    updateStatus(packId, VoicePackStatus.Verifying)

                    val actualSha256 = computeSha256(partFile)
                    if (pack.sha256.isNotBlank() && !actualSha256.equals(pack.sha256, ignoreCase = true)) {
                        partFile.delete()
                        val msg = "Checksum mismatch for ${pack.id}"
                        runCatching { Log.w(TAG, "$msg (expected=${pack.sha256}, actual=$actualSha256)") }
                        updateStatus(packId, VoicePackStatus.Error(msg))
                        return@launch
                    }

                    // Extract into staging dir first with path-traversal protection so partial
                    // or malicious archives never corrupt the pack directory.
                    stagingDir.mkdirs()
                    extractArchive(
                        archiveFile = partFile,
                        destDir = stagingDir,
                        urlHint = pack.downloadUrl,
                    )
                    currentCoroutineContext().ensureActive()

                    // Remove archive after successful extraction to avoid doubling disk footprint.
                    partFile.delete()

                    // Clean any stale previous extracted entries before moving staged files into dir.
                    dir.listFiles()?.forEach { child ->
                        if (child.name != STAGING_DIR_NAME && child.name != MANIFEST_TMP_FILE_NAME) {
                            child.deleteRecursively()
                        }
                    }

                    stagingDir.listFiles()?.forEach { stagedEntry ->
                        val target = File(dir, stagedEntry.name)
                        if (!stagedEntry.renameTo(target)) {
                            stagedEntry.copyRecursively(target, overwrite = true)
                            stagedEntry.deleteRecursively()
                        }
                    }
                    stagingDir.deleteRecursively()

                    val extractedSize = directorySizeBytes(dir)
                    val manifestJson =
                        JSONObject().apply {
                            put("id", pack.id)
                            put("engine", pack.engine.wireId)
                            put("sha256", actualSha256)
                            put("sizeBytes", extractedSize)
                            put("installedAtEpochMs", System.currentTimeMillis())
                        }
                    manifestTmp.writeText(manifestJson.toString())
                    if (manifestFile.exists()) manifestFile.delete()
                    if (!manifestTmp.renameTo(manifestFile)) {
                        manifestTmp.copyTo(manifestFile, overwrite = true)
                        manifestTmp.delete()
                    }

                    val installedBytes = directorySizeBytes(dir)
                    updateStatus(packId, VoicePackStatus.Installed(installedBytes = installedBytes))
                    _totalStorageBytes.value = computeTotalStorageBytes()
                } catch (cancelled: CancellationException) {
                    runCatching { partFile.delete() }
                    runCatching { stagingDir.deleteRecursively() }
                    runCatching { manifestTmp.delete() }
                    updateStatus(
                        packId,
                        if (manifestFile.isFile) {
                            VoicePackStatus.Installed(installedBytes = directorySizeBytes(dir))
                        } else {
                            VoicePackStatus.NotInstalled
                        },
                    )
                    _totalStorageBytes.value = computeTotalStorageBytes()
                    throw cancelled
                } catch (err: Throwable) {
                    runCatching { Log.e(TAG, "Failed downloading voice pack $packId", err) }
                    runCatching { partFile.delete() }
                    runCatching { stagingDir.deleteRecursively() }
                    runCatching { manifestTmp.delete() }
                    updateStatus(
                        packId,
                        VoicePackStatus.Error(err.message ?: "Download failed"),
                    )
                    _totalStorageBytes.value = computeTotalStorageBytes()
                } finally {
                    activeDownloads.remove(packId)
                }
            }

        activeDownloads[packId] = job
        return job
    }

    fun cancelDownload(packId: String) {
        activeDownloads.remove(packId)?.cancel()
        val dir = packDir(packId)
        runCatching { File(dir, ARCHIVE_PART_FILE_NAME).delete() }
        runCatching { File(dir, STAGING_DIR_NAME).deleteRecursively() }
        runCatching { File(dir, MANIFEST_TMP_FILE_NAME).delete() }
        val manifestExists = File(dir, MANIFEST_FILE_NAME).isFile
        updateStatus(
            packId,
            if (manifestExists) {
                VoicePackStatus.Installed(installedBytes = directorySizeBytes(dir))
            } else {
                VoicePackStatus.NotInstalled
            },
        )
        _totalStorageBytes.value = computeTotalStorageBytes()
    }

    /**
     * Deletes an installed voice pack directory and returns the freed bytes.
     */
    suspend fun deletePack(packId: String): Long =
        withContext(ioDispatcher) {
            val pack = catalog.firstOrNull { it.id == packId } ?: return@withContext 0L
            if (pack.isBuiltIn) return@withContext 0L
            activeDownloads.remove(packId)?.cancel()
            val dir = packDir(packId)
            val freed = directorySizeBytes(dir)
            dir.deleteRecursively()
            updateStatus(packId, VoicePackStatus.NotInstalled)
            _totalStorageBytes.value = computeTotalStorageBytes()
            freed
        }

    fun packStorageBytes(packId: String): Long {
        val pack = catalog.firstOrNull { it.id == packId } ?: return 0L
        if (pack.isBuiltIn) return 0L
        return directorySizeBytes(packDir(packId))
    }

    fun computeTotalStorageBytes(): Long {
        if (!modelsRootDir.exists()) return 0L
        return catalog
            .filterNot { it.isBuiltIn }
            .sumOf { directorySizeBytes(packDir(it.id)) }
    }

    private fun updateStatus(
        packId: String,
        status: VoicePackStatus,
    ) {
        _statuses.update { current ->
            current.toMutableMap().apply { put(packId, status) }
        }
    }

    companion object {
        private const val TAG = "VoicePackManager"
        const val MODELS_DIR_NAME = "tts-models"
        const val MANIFEST_FILE_NAME = "manifest.json"
        private const val MANIFEST_TMP_FILE_NAME = "manifest.json.tmp"
        private const val ARCHIVE_PART_FILE_NAME = "model.archive.part"
        private const val STAGING_DIR_NAME = ".extract-staging"
        private const val COPY_BUFFER_SIZE = 16 * 1024

        /**
         * Extracts a `.tar.bz2` or `.zip` voice pack archive into [destDir] with strict
         * path-traversal (Zip-Slip / Tar-Slip) protection. Detects format by magic bytes
         * first, then falls back to [urlHint] file extension.
         */
        internal suspend fun extractArchive(
            archiveFile: File,
            destDir: File,
            urlHint: String = "",
        ) {
            val format = detectArchiveFormat(archiveFile, urlHint)
            when (format) {
                ArchiveFormat.TAR_BZ2 -> extractTarBz2(archiveFile, destDir)
                ArchiveFormat.ZIP -> extractZip(archiveFile, destDir)
            }
        }

        private enum class ArchiveFormat {
            TAR_BZ2,
            ZIP,
        }

        private fun detectArchiveFormat(
            archiveFile: File,
            urlHint: String,
        ): ArchiveFormat {
            val header = ByteArray(4)
            val read =
                FileInputStream(archiveFile).use { input ->
                    input.read(header)
                }
            if (read >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()) {
                return ArchiveFormat.ZIP
            }
            if (read >= 3 &&
                header[0] == 'B'.code.toByte() &&
                header[1] == 'Z'.code.toByte() &&
                header[2] == 'h'.code.toByte()
            ) {
                return ArchiveFormat.TAR_BZ2
            }
            val lowerUrl = urlHint.lowercase()
            return when {
                lowerUrl.endsWith(".zip") -> ArchiveFormat.ZIP
                lowerUrl.endsWith(".tar.bz2") || lowerUrl.endsWith(".tbz2") -> ArchiveFormat.TAR_BZ2
                else -> throw IllegalArgumentException("Unsupported voice pack archive format for ${archiveFile.name}")
            }
        }

        private suspend fun extractTarBz2(
            archiveFile: File,
            destDir: File,
        ) {
            val destCanonical = destDir.canonicalFile
            val buffer = ByteArray(COPY_BUFFER_SIZE)
            FileInputStream(archiveFile).use { fis ->
                BufferedInputStream(fis).use { bis ->
                    BZip2CompressorInputStream(bis).use { bzIn ->
                        TarArchiveInputStream(bzIn).use { tarIn ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val entry = tarIn.nextEntry ?: break
                                if (entry.isSymbolicLink || entry.isLink) {
                                    throw SecurityException("Blocked symlink entry in archive: ${entry.name}")
                                }
                                val target = resolveSafeEntryFile(destCanonical, entry.name)
                                if (entry.isDirectory) {
                                    target.mkdirs()
                                } else {
                                    target.parentFile?.mkdirs()
                                    FileOutputStream(target).use { out ->
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            val n = tarIn.read(buffer)
                                            if (n == -1) break
                                            out.write(buffer, 0, n)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        private suspend fun extractZip(
            archiveFile: File,
            destDir: File,
        ) {
            val destCanonical = destDir.canonicalFile
            val buffer = ByteArray(COPY_BUFFER_SIZE)
            FileInputStream(archiveFile).use { fis ->
                BufferedInputStream(fis).use { bis ->
                    ZipInputStream(bis).use { zipIn ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val entry = zipIn.nextEntry ?: break
                            val target = resolveSafeEntryFile(destCanonical, entry.name)
                            if (entry.isDirectory) {
                                target.mkdirs()
                            } else {
                                target.parentFile?.mkdirs()
                                FileOutputStream(target).use { out ->
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val n = zipIn.read(buffer)
                                        if (n == -1) break
                                        out.write(buffer, 0, n)
                                    }
                                }
                            }
                            zipIn.closeEntry()
                        }
                    }
                }
            }
        }

        private fun resolveSafeEntryFile(
            destCanonical: File,
            rawEntryName: String,
        ): File {
            val normalized = rawEntryName.replace('\\', '/')
            if (normalized.startsWith("/") || normalized.contains("..")) {
                // Canonical check below is the authoritative guard, but also reject obvious
                // traversal/absolute forms upfront for clear diagnostics.
                val candidate = File(destCanonical, normalized).canonicalFile
                val rootPrefix = destCanonical.path + File.separator
                if (candidate != destCanonical && !candidate.path.startsWith(rootPrefix)) {
                    throw SecurityException("Blocked path traversal entry: $rawEntryName")
                }
                if (normalized.startsWith("/")) {
                    throw SecurityException("Blocked absolute path entry: $rawEntryName")
                }
            }
            val target = File(destCanonical, normalized).canonicalFile
            val rootPrefix = destCanonical.path + File.separator
            if (target != destCanonical && !target.path.startsWith(rootPrefix)) {
                throw SecurityException("Blocked path traversal entry: $rawEntryName")
            }
            return target
        }

        fun computeSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(COPY_BUFFER_SIZE)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun directorySizeBytes(dir: File): Long {
            if (!dir.exists()) return 0L
            if (dir.isFile) return dir.length()
            return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }

        fun isMeteredNetwork(context: Context): Boolean =
            runCatching {
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.isActiveNetworkMetered ?: false
            }.getOrDefault(false)
    }
}
