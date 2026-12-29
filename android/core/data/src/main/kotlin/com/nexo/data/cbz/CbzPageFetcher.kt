package com.nexo.data.cbz

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import okio.Buffer
import java.io.File

/**
 * Coil 3 model representing a single page inside a local `.cbz` archive.
 *
 * Paired with [CbzPageKeyer] and [CbzPageFetcher.Factory] so Coil decodes the image
 * directly from the ZIP archive with automatic target-size downsampling (anti-OOM on
 * high-resolution 4K scans) and caches the decoded bitmap in memory.
 */
data class CbzPageRequest(
    val filePath: String,
    val pageIndex: Int,
    val fileModifiedMs: Long = 0L,
)

/** Stable Coil memory-cache key for [CbzPageRequest]. */
class CbzPageKeyer : Keyer<CbzPageRequest> {
    override fun key(
        data: CbzPageRequest,
        options: Options,
    ): String = "cbz:${data.filePath}:${data.fileModifiedMs}:${data.pageIndex}"
}

/**
 * Small thread-safe LRU pool of open [CbzArchive] handles so scrolling or swiping through
 * a comic does not reopen the central directory of the ZIP on every page turn.
 */
object CbzArchivePool {
    private const val MAX_OPEN_ARCHIVES = 3

    private val lock = Any()
    private val cache =
        object : LinkedHashMap<String, CbzArchive>(MAX_OPEN_ARCHIVES + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CbzArchive>): Boolean {
                if (size > MAX_OPEN_ARCHIVES) {
                    eldest.value.close()
                    return true
                }
                return false
            }
        }

    fun getOrOpen(filePath: String): CbzArchive =
        synchronized(lock) {
            cache[filePath] ?: CbzArchive.open(File(filePath)).also { archive ->
                cache[filePath] = archive
            }
        }

    fun evict(filePath: String?) {
        if (filePath.isNullOrBlank()) return
        synchronized(lock) {
            cache.remove(filePath)?.close()
        }
    }

    fun clear() {
        synchronized(lock) {
            cache.values.forEach { it.close() }
            cache.clear()
        }
    }
}

/**
 * Coil 3 [Fetcher] that streams page bytes straight from [CbzArchive] into an [ImageSource]
 * so Coil's decoder pipeline applies `options.size` downsampling automatically.
 */
class CbzPageFetcher(
    private val data: CbzPageRequest,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val archive = CbzArchivePool.getOrOpen(data.filePath)
        val entry = archive.pages[data.pageIndex]
        val bytes = archive.readPageBytes(data.pageIndex)
        val buffer = Buffer().apply { write(bytes) }
        return SourceFetchResult(
            source = ImageSource(source = buffer, fileSystem = options.fileSystem),
            mimeType = entry.mimeType,
            dataSource = DataSource.DISK,
        )
    }

    class Factory : Fetcher.Factory<CbzPageRequest> {
        override fun create(
            data: CbzPageRequest,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = CbzPageFetcher(data, options)
    }
}
