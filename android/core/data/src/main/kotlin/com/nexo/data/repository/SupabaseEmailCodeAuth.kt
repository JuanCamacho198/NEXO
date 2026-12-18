@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.nexo.data.repository

import com.nexo.data.remote.supabase.SupabaseClientProvider
import com.nexo.data.session.SessionManager
import com.nexo.domain.error.AppError
import com.nexo.domain.error.AuthErrorCodes
import com.nexo.domain.error.ErrorCategory
import com.nexo.domain.model.AuthSession
import com.nexo.domain.repository.EmailCodeAuth
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.OtpVerifyResult
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Checks every code on a throwaway client from [codeClient]. [appClient], whose
 * session the rest of the app reads and which is saved to disk, only receives one
 * once the user is really in: a recovery in progress is invisible to it.
 */
class SupabaseEmailCodeAuth(
    private val sessionManager: SessionManager,
    private val appClient: () -> SupabaseClient = { SupabaseClientProvider.client },
    private val codeClient: () -> SupabaseClient = { SupabaseClientProvider.createEmailCodeClient() },
) : EmailCodeAuth {
    private var recoveryClient: SupabaseClient? = null

    override suspend fun resendSignUpCode(email: String): Result<Unit> = authResult { appClient().auth.resendEmail(OtpType.Email.SIGNUP, email) }

    override suspend fun confirmSignUp(
        email: String,
        code: String,
        password: String?,
    ): Result<AuthSession> =
        authResult {
            val client = codeClient()
            try {
                val session = client.sessionFor(OtpType.Email.EMAIL, email, code)
                if (password != null) client.keepPassword(password)
                signInWith(session)
            } finally {
                client.closeQuietly()
            }
        }

    override suspend fun verifyRecoveryCode(
        email: String,
        code: String,
    ): Result<Unit> =
        authResult {
            abandonRecovery()
            val client = codeClient()
            var verified = false
            try {
                client.sessionFor(OtpType.Email.RECOVERY, email, code)
                recoveryClient = client
                verified = true
            } finally {
                if (!verified) client.closeQuietly()
            }
        }

    override suspend fun finishRecovery(newPassword: String): Result<AuthSession> =
        authResult {
            val client = recoveryClient ?: throw recoveryOver()
            try {
                client.auth.updateUser { password = newPassword }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw if (RECOVERY_OVER.any { it in e.message.orEmpty() }) recoveryOver() else e
            }
            val session = client.auth.currentSessionOrNull() ?: throw recoveryOver()
            // From here the session belongs to the app: abandoning the recovery must not end it.
            recoveryClient = null
            client.closeQuietly()
            signInWith(session)
        }

    override fun abandonRecovery() {
        val client = recoveryClient ?: return
        recoveryClient = null
        CoroutineScope(Dispatchers.IO).launch {
            // Best effort: on this device the session is already unreachable.
            runCatching { client.auth.signOut() }
            client.closeQuietly()
        }
    }

    private suspend fun SupabaseClient.sessionFor(
        type: OtpType.Email,
        email: String,
        code: String,
    ): UserSession {
        auth.awaitInitialization()
        val result = auth.verifyEmailOtp(type = type, email = email, token = code)
        return (result as? OtpVerifyResult.Authenticated)?.session ?: error("Code accepted without a session")
    }

    private suspend fun SupabaseClient.keepPassword(typed: String) {
        // Normally fails with `same_password`: a first sign-up, nothing to change.
        authResult { auth.updateUser { password = typed } }
    }

    /** Not cancellable: half of it would sign in on the next launch only. */
    private suspend fun signInWith(session: UserSession): AuthSession {
        val authSession = mapToAuthSession(session.user) ?: error("No user info in the session")
        withContext(NonCancellable) {
            appClient().auth.importSession(session)
            sessionManager.setCurrentSession(authSession)
        }
        return authSession
    }

    private suspend fun SupabaseClient.closeQuietly() {
        withContext(NonCancellable) { runCatching { close() } }
    }

    private fun recoveryOver() =
        AppError(
            category = ErrorCategory.AUTH,
            code = AuthErrorCodes.OTP_EXPIRED,
            message = AuthErrorCodes.OTP_EXPIRED,
            component = COMPONENT,
        )

    private companion object {
        const val COMPONENT = "SupabaseEmailCodeAuth"

        /** Server codes for a recovery session that ended and needs a new code. */
        val RECOVERY_OVER = listOf("session_not_found", "session_expired", "bad_jwt")
    }
}
