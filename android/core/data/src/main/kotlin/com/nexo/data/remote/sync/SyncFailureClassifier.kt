package com.nexo.data.remote.sync

import com.google.api.client.http.HttpResponseException
import io.github.jan.supabase.exceptions.RestException
import java.io.IOException

/** Why a push of an outbox row failed, as far as the retry policy cares. */
enum class SyncFailureKind {
    /** Network, timeout, 5xx, 429: the server never judged the row. Never counted. */
    Transient,

    /** 401/403: counted as before; the session gate decides when to try again. */
    Auth,

    /** The server (or the payload) rejected the row: 400, 409, 422, or an unknown error. */
    Rejected,
}

private const val MAX_CAUSE_DEPTH = 8

/**
 * Walks the cause chain so a network failure wrapped by a caller still reads
 * as transient. Ktor's request/connect/socket timeouts and Supabase's
 * [io.github.jan.supabase.exceptions.HttpRequestException] all extend [IOException].
 * Drive's [HttpResponseException] is an [IOException] too, so its status is read first.
 */
fun classifySyncFailure(cause: Throwable): SyncFailureKind {
    var current: Throwable? = cause
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH) {
        when (current) {
            is RestException -> return classifyHttpStatus(current.statusCode)
            is HttpResponseException -> return classifyHttpStatus(current.statusCode)
            is IOException -> return SyncFailureKind.Transient
        }
        current = current.cause
        depth++
    }
    return SyncFailureKind.Rejected
}

/**
 * True when Supabase refused the access token itself (401, or PostgREST's
 * "JWT expired"), the one auth failure a session refresh can fix. Drive's 401
 * is a different token and is left out.
 */
fun isExpiredSessionFailure(cause: Throwable): Boolean {
    var current: Throwable? = cause
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH) {
        if (current is RestException && current.statusCode == 401) return true
        if (current.message?.contains("JWT expired", ignoreCase = true) == true) return true
        current = current.cause
        depth++
    }
    return false
}

internal fun classifyHttpStatus(status: Int): SyncFailureKind =
    when (status) {
        401, 403 -> SyncFailureKind.Auth
        408, 429 -> SyncFailureKind.Transient
        in 400..499 -> SyncFailureKind.Rejected
        else -> SyncFailureKind.Transient
    }
