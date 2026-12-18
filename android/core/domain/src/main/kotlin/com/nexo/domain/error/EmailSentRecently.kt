package com.nexo.domain.error

/**
 * The server did not send another email because one went out moments ago. That one
 * still works, so callers treat this as sent, with [retryInSeconds] to wait.
 */
class EmailSentRecently(
    val retryInSeconds: Int,
) : RuntimeException("An email was sent recently")
