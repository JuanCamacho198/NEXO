package com.nexo.data.repository

import android.util.Log
import com.nexo.domain.error.AppError
import com.nexo.domain.error.AuthErrorCodes
import com.nexo.domain.error.EmailSentRecently
import com.nexo.domain.error.ErrorCategory
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import java.io.IOException

private const val TAG = "SupabaseAuth"
private const val SUPABASE_HTTP_FAILURE = "HttpRequestException"

internal fun Throwable.isNetworkFailure(): Boolean =
    generateSequence(this) { it.cause }.take(MAX_CAUSE_DEPTH).any {
        it is IOException || it is HttpRequestTimeoutException || it.javaClass.simpleName == SUPABASE_HTTP_FAILURE
    }

private const val MAX_CAUSE_DEPTH = 8

/**
 * Maps any auth failure to an [AppError] with a stable code. The raw exception
 * message embeds request URLs and must never be shown, so it only goes to Logcat.
 * Network failures are detected by exception type; the remaining codes come from
 * Supabase's error codes, which the SDK only exposes through the message.
 */
internal fun toAuthError(error: Throwable): AppError {
    if (error is AppError) return error
    runCatching { Log.w(TAG, "Auth call failed", error) }
    val raw = error.message.orEmpty().lowercase()
    val (code, category) =
        when {
            error.isNetworkFailure() -> AuthErrorCodes.NETWORK to ErrorCategory.NETWORK
            "over_email_send_rate_limit" in raw || "email rate limit" in raw || "error sending" in raw || "email_address_not_authorized" in raw ->
                AuthErrorCodes.EMAIL_NOT_SENT to ErrorCategory.AUTH
            "over_request_rate_limit" in raw || "rate limit" in raw ->
                AuthErrorCodes.RATE_LIMIT to ErrorCategory.AUTH
            "already registered" in raw || "user_already_exists" in raw ->
                AuthErrorCodes.EMAIL_ALREADY_REGISTERED to ErrorCategory.AUTH
            "invalid login credentials" in raw || "invalid_credentials" in raw ->
                AuthErrorCodes.INVALID_CREDENTIALS to ErrorCategory.AUTH
            "email_not_confirmed" in raw || "email not confirmed" in raw ->
                AuthErrorCodes.EMAIL_NOT_CONFIRMED to ErrorCategory.AUTH
            "otp_expired" in raw || "has expired or is invalid" in raw || "link is invalid or has expired" in raw ->
                AuthErrorCodes.OTP_EXPIRED to ErrorCategory.AUTH
            "same_password" in raw || "should be different from the old password" in raw ->
                AuthErrorCodes.SAME_PASSWORD to ErrorCategory.AUTH
            "weak_password" in raw || "password should" in raw ->
                AuthErrorCodes.WEAK_PASSWORD to ErrorCategory.AUTH
            else -> AuthErrorCodes.FAILED to ErrorCategory.AUTH
        }
    return AppError(
        category = category,
        code = code,
        message = code,
        component = SupabaseAuthRepository.COMPONENT,
    )
}

private val RetryAfter = Regex("""only request this after (\d+) second""", RegexOption.IGNORE_CASE)

/** "For security purposes, you can only request this after 42 seconds." */
internal fun emailSentRecently(error: Throwable): EmailSentRecently? = RetryAfter.find(error.message.orEmpty())?.let { match -> EmailSentRecently(match.groupValues[1].toInt()) }

/** Fails with an [AppError], or with [EmailSentRecently] when the last email is still good. */
internal inline fun <T> authResult(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(emailSentRecently(e) ?: toAuthError(e))
    }
