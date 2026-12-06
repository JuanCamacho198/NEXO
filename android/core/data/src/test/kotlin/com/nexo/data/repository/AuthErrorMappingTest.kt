package com.nexo.data.repository

import com.nexo.domain.error.AppError
import com.nexo.domain.error.AuthErrorCodes
import com.nexo.domain.error.ErrorCategory
import io.ktor.client.plugins.HttpRequestTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class AuthErrorMappingTest {
    private val leakyUrl = "https://x.supabase.co/auth/v1/token?grant_type=id_token"

    @Test
    fun toAuthError_mapsNetworkExceptionsByType() {
        listOf(
            HttpRequestTimeoutException(leakyUrl, 10_000L),
            UnknownHostException("x.supabase.co"),
            SocketTimeoutException("timeout"),
            ConnectException("refused"),
            RuntimeException("wrapped", UnknownHostException("x")),
        ).forEach { error ->
            val mapped = toAuthError(error)
            assertEquals(error.toString(), AuthErrorCodes.NETWORK, mapped.code)
            assertEquals(ErrorCategory.NETWORK, mapped.category)
            assertFalse(mapped.message.contains("supabase"))
        }
    }

    @Test
    fun toAuthError_mapsSupabaseCodes() {
        assertEquals(AuthErrorCodes.RATE_LIMIT, toAuthError(Exception("over_email_send_rate_limit")).code)
        assertEquals(AuthErrorCodes.EMAIL_ALREADY_REGISTERED, toAuthError(Exception("User already registered")).code)
        assertEquals(AuthErrorCodes.INVALID_CREDENTIALS, toAuthError(Exception("Invalid login credentials")).code)
        assertEquals(AuthErrorCodes.OTP_EXPIRED, toAuthError(Exception("otp_expired")).code)
    }

    @Test
    fun toAuthError_fallsBackToGeneric_withoutLeakingRawMessage() {
        val mapped = toAuthError(IllegalStateException("secret $leakyUrl"))
        assertEquals(AuthErrorCodes.FAILED, mapped.code)
        assertFalse(mapped.message.contains("secret"))
    }

    @Test
    fun toAuthError_keepsExistingAppErrorUntouched() {
        val pending =
            AppError(
                ErrorCategory.AUTH,
                AuthErrorCodes.SIGNUP_CONFIRMATION_PENDING,
                "pending",
                SupabaseAuthRepository.COMPONENT,
            )
        assertSame(pending, toAuthError(pending))
    }

    @Test
    fun authResult_mapsTimeoutOnGoogleAndEmailPaths() {
        val google = authResult<Unit> { throw HttpRequestTimeoutException(leakyUrl, 10_000L) }
        val email = authResult<Unit> { throw UnknownHostException("x.supabase.co") }
        assertEquals(AuthErrorCodes.NETWORK, (google.exceptionOrNull() as AppError).code)
        assertEquals(AuthErrorCodes.NETWORK, (email.exceptionOrNull() as AppError).code)
        assertTrue(authResult { 1 }.isSuccess)
    }
}
