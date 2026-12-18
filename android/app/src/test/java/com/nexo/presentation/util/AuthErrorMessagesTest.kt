package com.nexo.presentation.util

import com.nexo.R
import com.nexo.domain.error.AuthErrorCodes
import org.junit.Assert.assertEquals
import org.junit.Test

class AuthErrorMessagesTest {
    @Test
    fun authErrorMessageRes_mapsEveryKnownCode() {
        val expected =
            mapOf(
                AuthErrorCodes.NETWORK to R.string.auth_error_network,
                AuthErrorCodes.RATE_LIMIT to R.string.auth_error_rate_limit,
                AuthErrorCodes.EMAIL_ALREADY_REGISTERED to R.string.auth_error_email_already_registered,
                AuthErrorCodes.INVALID_CREDENTIALS to R.string.auth_error_invalid_credentials,
                AuthErrorCodes.OTP_EXPIRED to R.string.auth_error_otp_expired,
                AuthErrorCodes.SIGNUP_STALE_SESSION to R.string.auth_error_signup_stale_session,
                AuthErrorCodes.EMAIL_NOT_SENT to R.string.auth_error_email_not_sent,
                AuthErrorCodes.WEAK_PASSWORD to R.string.auth_error_weak_password,
                AuthErrorCodes.SAME_PASSWORD to R.string.auth_error_same_password,
                AuthErrorCodes.FAILED to R.string.auth_error_generic,
            )
        expected.forEach { (code, res) -> assertEquals(code, res, authErrorMessageRes(code)) }
    }

    @Test
    fun authErrorMessageRes_fallsBackToGeneric_forUnknownOrNullCode() {
        assertEquals(R.string.auth_error_generic, authErrorMessageRes("SOMETHING_ELSE"))
        assertEquals(R.string.auth_error_generic, authErrorMessageRes(null))
    }
}
