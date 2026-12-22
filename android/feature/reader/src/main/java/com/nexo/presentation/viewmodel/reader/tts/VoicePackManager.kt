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
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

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
 * - Atomic `manifest.json` commit protocol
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

    fun refreshStatuses() {
        val map = LinkedHashMap<String, VoicePackStatus>(catalog.size)
        for (pack in catalog) {
            val current = _statuses.value[pack.id]
            map[pack.id] =
                when {
                    pack.isBuiltIn -> VoicePackStatus.Installed
                    current is VoicePackStatus.Downloading || current is VoicePackStatus.Verifying -> current
                    File(packDir(pack.id), MANIFEST_FILE_NAME).isFile -> VoicePackStatus.Installed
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
                val finalArchive = File(dir, ARCHIVE_FINAL_FILE_NAME)
                val manifestTmp = File(dir, MANIFEST_TMP_FILE_NAME)
                val manifestFile = File(dir, MANIFEST_FILE_NAME)

                try {
                    dir.mkdirs()
                    if (partFile.exists()) partFile.delete()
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

                    if (finalArchive.exists()) finalArchive.delete()
                    if (!partFile.renameTo(finalArchive)) {
                        partFile.copyTo(finalArchive, overwrite = true)
                        partFile.delete()
                    }

                    val manifestJson =
                        JSONObject().apply {
                            put("id", pack.id)
                            put("engine", pack.engine.wireId)
                            put("sha256", actualSha256)
                            put("sizeBytes", finalArchive.length())
                            put("installedAtEpochMs", System.currentTimeMillis())
                        }
                    manifestTmp.writeText(manifestJson.toString())
                    if (manifestFile.exists()) manifestFile.delete()
                    if (!manifestTmp.renameTo(manifestFile)) {
                        manifestTmp.copyTo(manifestFile, overwrite = true)
                        manifestTmp.delete()
                    }

                    updateStatus(packId, VoicePackStatus.Installed)
                    _totalStorageBytes.value = computeTotalStorageBytes()
                } catch (cancelled: CancellationException) {
                    runCatching { partFile.delete() }
                    runCatching { manifestTmp.delete() }
                    updateStatus(
                        packId,
                        if (manifestFile.isFile) VoicePackStatus.Installed else VoicePackStatus.NotInstalled,
                    )
                    _totalStorageBytes.value = computeTotalStorageBytes()
                    throw cancelled
                } catch (err: Throwable) {
                    runCatching { Log.e(TAG, "Failed downloading voice pack $packId", err) }
                    runCatching { partFile.delete() }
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
        runCatching { File(dir, MANIFEST_TMP_FILE_NAME).delete() }
        val manifestExists = File(dir, MANIFEST_FILE_NAME).isFile
        updateStatus(packId, if (manifestExists) VoicePackStatus.Installed else VoicePackStatus.NotInstalled)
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
        private const val ARCHIVE_PART_FILE_NAME = "model.tar.bz2.part"
        private const val ARCHIVE_FINAL_FILE_NAME = "model.tar.bz2"

        fun computeSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(16 * 1024)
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
