package com.nexo.domain.error

object AuthErrorCodes {
    const val NETWORK = "AUTH_NETWORK"
    const val RATE_LIMIT = "AUTH_EMAIL_RATE_LIMIT"
    const val EMAIL_ALREADY_REGISTERED = "AUTH_EMAIL_ALREADY_REGISTERED"
    const val INVALID_CREDENTIALS = "AUTH_INVALID_CREDENTIALS"
    const val EMAIL_NOT_CONFIRMED = "AUTH_EMAIL_NOT_CONFIRMED"
    const val EMAIL_NOT_SENT = "AUTH_EMAIL_NOT_SENT"

    /** Wrong or expired: the server answers the same for both. */
    const val OTP_EXPIRED = "AUTH_OTP_EXPIRED"
    const val WEAK_PASSWORD = "AUTH_WEAK_PASSWORD"
    const val SAME_PASSWORD = "AUTH_SAME_PASSWORD"
    const val FAILED = "AUTH_FAILED"
    const val SIGNUP_STALE_SESSION = "SIGNUP_STALE_SESSION"
    const val SIGNUP_CONFIRMATION_PENDING = "SIGNUP_EMAIL_CONFIRMATION_PENDING"
}
