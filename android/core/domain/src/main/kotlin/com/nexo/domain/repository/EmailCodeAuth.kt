package com.nexo.domain.repository

import com.nexo.domain.model.AuthSession

/** Signing in with a code typed from an email. A wrong or expired code fails with `AuthErrorCodes.OTP_EXPIRED`. */
interface EmailCodeAuth {
    /** Emails another sign-up code to an address that is not confirmed yet. */
    suspend fun resendSignUpCode(email: String): Result<Unit>

    /**
     * Confirms the address with the emailed [code] and signs in.
     *
     * @param password The one typed at sign-up, when known. Signing up again with an
     *   unconfirmed address keeps its first password on the server; this makes the last
     *   one typed the one that works.
     */
    suspend fun confirmSignUp(
        email: String,
        code: String,
        password: String?,
    ): Result<AuthSession>

    /**
     * Checks a recovery [code]. Success does NOT sign in: it only allows
     * [finishRecovery], until [abandonRecovery] or the end of the process.
     */
    suspend fun verifyRecoveryCode(
        email: String,
        code: String,
    ): Result<Unit>

    /** Saves [newPassword] for the account of the verified recovery code and signs in. */
    suspend fun finishRecovery(newPassword: String): Result<AuthSession>

    /** Forgets a verified recovery code. Safe to call when there is none. */
    fun abandonRecovery()
}
