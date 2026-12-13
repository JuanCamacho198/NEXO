package com.nexo.data.update

import com.nexo.domain.update.UpdateDownloadError
import com.nexo.domain.update.UpdateDownloadState
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.SocketTimeoutException
import java.security.MessageDigest

data class ApkDownloadRequest(
    val url: String,
    val target: File,
    val expectedSize: Long = 0L,
    val sha256: String = "",
)

/**
 * Streams the update APK into a `.part` file next to [ApkDownloadRequest.target]
 * and resumes it with `Range` when the server honours it. Ends with exactly one
 * terminal state: Ready, Stalled or Failed.
 */
class ApkDownloadEngine(
    private val client: HttpClient,
    private val stallMillis: Long = STALL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun download(request: ApkDownloadRequest): Flow<UpdateDownloadState> =
        flow {
            val target = request.target
            target.parentFile?.mkdirs()
            if (isComplete(target, request)) {
                emit(UpdateDownloadState.Ready(target.name))
                return@flow
            }
            val part = File(target.path + PART_SUFFIX)
            var rangeAllowed = true
            var attempt = 0
            while (attempt++ < MAX_ATTEMPTS) {
                val resumeFrom = if (rangeAllowed && part.exists()) part.length() else 0L
                if (resumeFrom == 0L) part.delete()
                val outcome = fetchInto(request, part, resumeFrom)
                if (outcome == Outcome.RangeRejected) {
                    rangeAllowed = false
                    part.delete()
                    continue
                }
                return@flow
            }
            emit(UpdateDownloadState.Failed(UpdateDownloadError.SERVER))
        }

    private enum class Outcome { Finished, RangeRejected }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<UpdateDownloadState>.fetchInto(
        request: ApkDownloadRequest,
        part: File,
        resumeFrom: Long,
    ): Outcome {
        var downloaded = resumeFrom
        var total: Long? = request.expectedSize.takeIf { it > 0 }
        try {
            var outcome = Outcome.Finished
            client
                .prepareGet(request.url) {
                    if (resumeFrom > 0) header(HttpHeaders.Range, "bytes=$resumeFrom-")
                }.execute { response ->
                    val status = response.status
                    if (status == HttpStatusCode.RequestedRangeNotSatisfiable) {
                        outcome = Outcome.RangeRejected
                        return@execute
                    }
                    if (status.value !in HTTP_OK_RANGE) {
                        emit(UpdateDownloadState.Failed(UpdateDownloadError.SERVER, downloaded, total))
                        return@execute
                    }
                    val resumed = status == HttpStatusCode.PartialContent && resumeFrom > 0
                    if (!resumed) downloaded = 0L
                    val length = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    val serverTotal =
                        if (resumed) {
                            response.headers[HttpHeaders.ContentRange]?.substringAfterLast('/')?.toLongOrNull()
                                ?: length?.plus(resumeFrom)
                        } else {
                            length
                        }
                    total = serverTotal ?: total
                    val needed = total?.minus(downloaded)
                    val free = part.parentFile?.usableSpace ?: Long.MAX_VALUE
                    if (needed != null && free < needed + SPACE_MARGIN) {
                        emit(UpdateDownloadState.Failed(UpdateDownloadError.NO_SPACE, downloaded, total))
                        return@execute
                    }
                    emit(UpdateDownloadState.Downloading(downloaded, total))
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(BUFFER_BYTES)
                    var lastEmit = clock()
                    RandomAccessFile(part, "rw").use { file ->
                        if (resumed) file.seek(downloaded) else file.setLength(0)
                        while (true) {
                            val read = withTimeoutOrNull(stallMillis) { channel.readAvailable(buffer, 0, buffer.size) }
                            if (read == null) {
                                emit(UpdateDownloadState.Stalled(downloaded, total))
                                return@execute
                            }
                            if (read < 0) break
                            file.write(buffer, 0, read)
                            downloaded += read
                            val now = clock()
                            if (now - lastEmit >= PROGRESS_INTERVAL_MS) {
                                lastEmit = now
                                emit(UpdateDownloadState.Downloading(downloaded, total))
                            }
                        }
                    }
                    emit(verify(request, part, downloaded, total))
                }
            return outcome
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (timeout: SocketTimeoutException) {
            emit(UpdateDownloadState.Stalled(downloaded, total))
        } catch (err: IOException) {
            val error = if (err.message?.contains("ENOSPC") == true) UpdateDownloadError.NO_SPACE else UpdateDownloadError.OFFLINE
            emit(UpdateDownloadState.Failed(error, downloaded, total))
        } catch (err: Exception) {
            val timedOut = err.javaClass.simpleName.contains("Timeout")
            emit(if (timedOut) UpdateDownloadState.Stalled(downloaded, total) else UpdateDownloadState.Failed(UpdateDownloadError.OFFLINE, downloaded, total))
        }
        return Outcome.Finished
    }

    private fun verify(
        request: ApkDownloadRequest,
        part: File,
        downloaded: Long,
        total: Long?,
    ): UpdateDownloadState {
        val sizeMatches =
            part.length() == downloaded &&
                (total == null || total == downloaded) &&
                (request.expectedSize <= 0 || request.expectedSize == downloaded)
        if (!sizeMatches || !checksumMatches(part, request.sha256)) {
            part.delete()
            return UpdateDownloadState.Failed(UpdateDownloadError.CORRUPT, 0L, total)
        }
        request.target.delete()
        if (!part.renameTo(request.target)) {
            part.delete()
            return UpdateDownloadState.Failed(UpdateDownloadError.NO_SPACE, 0L, total)
        }
        return UpdateDownloadState.Ready(request.target.name)
    }

    private fun isComplete(
        target: File,
        request: ApkDownloadRequest,
    ): Boolean =
        target.isFile &&
            request.expectedSize > 0 &&
            target.length() == request.expectedSize &&
            checksumMatches(target, request.sha256)

    private fun checksumMatches(
        file: File,
        expected: String,
    ): Boolean {
        if (expected.isBlank()) return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.equals(expected.trim(), ignoreCase = true)
    }

    companion object {
        const val STALL_MILLIS = 15_000L
        const val PART_SUFFIX = ".part"
        private const val MAX_ATTEMPTS = 2
        private const val BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 250L
        private const val SPACE_MARGIN = 8L * 1024 * 1024
        private val HTTP_OK_RANGE = 200..299
    }
}
