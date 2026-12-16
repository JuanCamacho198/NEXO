package com.nexo.presentation.util

import androidx.annotation.StringRes
import com.nexo.R
import com.nexo.domain.error.AuthErrorCodes

@StringRes
internal fun authErrorMessageRes(code: String?): Int =
    when (code) {
        AuthErrorCodes.NETWORK -> R.string.auth_error_network
        AuthErrorCodes.RATE_LIMIT -> R.string.auth_error_rate_limit
        AuthErrorCodes.EMAIL_ALREADY_REGISTERED -> R.string.auth_error_email_already_registered
        AuthErrorCodes.INVALID_CREDENTIALS -> R.string.auth_error_invalid_credentials
        AuthErrorCodes.OTP_EXPIRED -> R.string.auth_error_otp_expired
        AuthErrorCodes.SIGNUP_STALE_SESSION -> R.string.auth_error_signup_stale_session
        AuthErrorCodes.SIGNUP_CONFIRMATION_PENDING -> R.string.auth_error_signup_confirmation_pending
        else -> R.string.auth_error_generic
    }
