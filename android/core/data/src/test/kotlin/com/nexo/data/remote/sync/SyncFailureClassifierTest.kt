package com.nexo.data.remote.sync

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
}
