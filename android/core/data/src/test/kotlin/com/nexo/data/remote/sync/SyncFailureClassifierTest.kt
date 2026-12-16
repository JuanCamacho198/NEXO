package com.nexo.data.remote.sync

import com.google.api.client.http.HttpHeaders
import com.google.api.client.http.HttpResponseException
import com.nexo.domain.error.AppError
import com.nexo.domain.error.ErrorCategory
import io.github.jan.supabase.exceptions.RestException
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class SyncFailureClassifierTest {
    private fun rest(status: Int): RestException = mockk(relaxed = true) { every { statusCode } returns status }

    @Test
    fun networkFailures_areTransient() {
        listOf(
            IOException("offline"),
            UnknownHostException("no dns"),
            SocketTimeoutException("read timeout"),
            ConnectTimeoutException("connect timeout", null),
            HttpRequestTimeoutException("https://x", 1_000L, null),
        ).forEach { assertEquals(it.toString(), SyncFailureKind.Transient, classifySyncFailure(it)) }
    }

    @Test
    fun wrappedNetworkFailure_isTransient() {
        val wrapped = IllegalStateException("push failed", RuntimeException("inner", UnknownHostException("x")))
        assertEquals(SyncFailureKind.Transient, classifySyncFailure(wrapped))
    }

    @Test
    fun serverAndRateLimitStatuses_areTransient() {
        listOf(408, 429, 500, 502, 503, 504).forEach {
            assertEquals("status $it", SyncFailureKind.Transient, classifySyncFailure(rest(it)))
        }
    }

    @Test
    fun authStatuses_areAuth() {
        assertEquals(SyncFailureKind.Auth, classifySyncFailure(rest(401)))
        assertEquals(SyncFailureKind.Auth, classifySyncFailure(rest(403)))
    }

    @Test
    fun dataErrors_areRejected() {
        listOf(400, 404, 409, 422).forEach {
            assertEquals("status $it", SyncFailureKind.Rejected, classifySyncFailure(rest(it)))
        }
        assertEquals(SyncFailureKind.Rejected, classifySyncFailure(SerializationException("bad payload")))
        assertEquals(SyncFailureKind.Rejected, classifySyncFailure(RuntimeException("unknown")))
    }

    private fun drive(status: Int): HttpResponseException = HttpResponseException.Builder(status, null, HttpHeaders()).build()

    private fun driveError(cause: Throwable): AppError = AppError(ErrorCategory.WIRING_ERROR, "GOOGLE_DRIVE_UPLOAD_FAILED", "upload failed", "test").apply { initCause(cause) }

    @Test
    fun driveFailures_wrappedInAppError_areClassifiedByCause() {
        assertEquals(SyncFailureKind.Transient, classifySyncFailure(driveError(UnknownHostException("www.googleapis.com"))))
        assertEquals(SyncFailureKind.Transient, classifySyncFailure(driveError(SocketTimeoutException("read timeout"))))
        listOf(429, 500, 503).forEach {
            assertEquals("drive status $it", SyncFailureKind.Transient, classifySyncFailure(driveError(drive(it))))
        }
        assertEquals(SyncFailureKind.Auth, classifySyncFailure(driveError(drive(401))))
        listOf(400, 404).forEach {
            assertEquals("drive status $it", SyncFailureKind.Rejected, classifySyncFailure(driveError(drive(it))))
        }
    }

    @Test
    fun driveError_withoutCause_staysRejected() {
        val bare = AppError(ErrorCategory.WIRING_ERROR, "SYNC_LOCAL_FILE_MISSING", "missing", "test")
        assertEquals(SyncFailureKind.Rejected, classifySyncFailure(bare))
    }
}
