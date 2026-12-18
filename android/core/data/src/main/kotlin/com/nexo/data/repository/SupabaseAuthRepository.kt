@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.nexo.data.repository

import com.nexo.data.remote.supabase.SupabaseClientProvider
import com.nexo.data.session.SessionManager
import com.nexo.data.session.SupabaseSessionManager
import com.nexo.data.session.asMetadataString
import com.nexo.domain.error.AppError
import com.nexo.domain.error.AuthErrorCodes
import com.nexo.domain.error.ErrorCategory
import com.nexo.domain.model.AuthSession
import com.nexo.domain.repository.AuthRepository
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.Google
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.providers.builtin.IDToken
import io.github.jan.supabase.auth.user.UserInfo
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * AuthRepository backed by Supabase Auth.
 *
 * Google sign-in flow:
 * 1. UI layer obtains a Google ID token via Credential Manager
 *    ([ActivityResultContracts.GetCredential]).
 * 2. The token is passed to [signInWithGoogleIdToken], which sends it to Supabase
 *    Auth via [IDToken] provider — no browser needed.
 * 3. Session is persisted automatically by supabase-kt's Auth plugin.
 *
 * @param emailLanguage Language tag the app is shown in, for the emails it triggers.
 */
class SupabaseAuthRepository(
    private val sessionManager: SessionManager = SupabaseSessionManager(),
    private val emailLanguage: () -> String = { DEFAULT_EMAIL_LOCALE },
    private val appClient: () -> SupabaseClient = { SupabaseClientProvider.client },
) : AuthRepository {
    private val supabase get() = appClient()

    override suspend fun signInWithGoogleIdToken(idToken: String): Result<AuthSession> =
        authResult {
            supabase.auth.signInWith(IDToken) {
                this.idToken = idToken
                provider = Google
            }
            val session =
                supabase.auth.currentSessionOrNull()
                    ?: throw Exception("No session returned after Google sign-in")
            val authSession =
                mapToAuthSession(session.user)
                    ?: throw Exception("No user info returned after Google sign-in")
            sessionManager.setCurrentSession(authSession)
            authSession
        }

    override suspend fun signIn(
        email: String,
        password: String,
    ): Result<AuthSession> =
        authResult {
            supabase.auth.signInWith(Email) {
                this.email = email
                this.password = password
            }
            val authSession =
                supabase.auth
                    .currentSessionOrNull()
                    ?.user
                    ?.let { mapToAuthSession(it) }
                    ?: throw Exception("No user info returned after sign-in")
            sessionManager.setCurrentSession(authSession)
            authSession
        }

    override suspend fun signUp(
        email: String,
        password: String,
        fullName: String,
    ): Result<AuthSession> =
        authResult {
            val prior = supabase.auth.currentSessionOrNull()
            val created =
                supabase.auth.signUpWith(Email) {
                    this.email = email
                    this.password = password
                    // `full_name` is surfaced back via `userMetadata` (see
                    // mapToAuthSession); the email templates pick their language
                    // from `locale`.
                    data =
                        buildJsonObject {
                            put("full_name", fullName)
                            put("locale", emailLocale(emailLanguage()))
                        }
                }
            val fresh = supabase.auth.currentSessionOrNull()
            if (fresh == null) {
                // No session after signUpWith: the project has "Confirm email"
                // enabled, so the account was created but needs inbox
                // confirmation. That is a normal first step for a NEW address,
                // not a failure: the caller asks for the emailed code.
                // Supabase hides that an address is taken behind a user with no
                // identities: no code goes out, so the code screen would be a dead end.
                if (prior == null && created?.identities?.isEmpty() != true) {
                    throw AppError(
                        category = ErrorCategory.AUTH,
                        code = AuthErrorCodes.SIGNUP_CONFIRMATION_PENDING,
                        message = SIGNUP_CONFIRMATION_PENDING_MESSAGE,
                        component = COMPONENT,
                    )
                }
                throw AppError(
                    category = ErrorCategory.AUTH,
                    code = AuthErrorCodes.SIGNUP_STALE_SESSION,
                    message = SIGNUP_UNIFIED_MESSAGE,
                    component = COMPONENT,
                )
            }
            if (!isSignUpNewSession(prior?.user?.id, fresh.user?.id)) {
                throw AppError(
                    category = ErrorCategory.AUTH,
                    code = AuthErrorCodes.SIGNUP_STALE_SESSION,
                    message = SIGNUP_UNIFIED_MESSAGE,
                    component = COMPONENT,
                )
            }
            val authSession =
                fresh.user?.let { mapToAuthSession(it) }
                    ?: throw Exception("No user info returned after sign-up")
            sessionManager.setCurrentSession(authSession)
            authSession
        }

    override suspend fun resetPassword(email: String): Result<Unit> =
        authResult {
            supabase.auth.resetPasswordForEmail(email, redirectUrl = RESET_PASSWORD_REDIRECT_URL)
        }

    override suspend fun signOut(): Result<Unit> =
        authResult {
            supabase.auth.signOut()
            sessionManager.setCurrentSession(null)
            SupabaseClientProvider.reset()
            Unit
        }

    /**
     * The persisted session, read only after supabase-kt has loaded it.
     *
     * supabase-kt restores the session from storage in the background on a cold
     * start; `currentSessionOrNull()` before that finishes returns null, which
     * reads as "signed out" and sent a signed-in user to the login on some
     * launches (the startup check measured 0 ms: it never waited). Same wait as
     * [com.nexo.data.session.SupabaseSessionManager].
     */
    override suspend fun getCurrentSession(): Result<AuthSession?> =
        authResult {
            // A failed wait still falls through to the read below, as before.
            runCatching { supabase.auth.awaitInitialization() }
            val session = supabase.auth.currentSessionOrNull()
            session?.let { mapToAuthSession(it.user) }
        }

    override suspend fun signInLocally(): Result<AuthSession> =
        authResult {
            supabase.auth.signInAnonymously()
            val session = supabase.auth.currentSessionOrNull()
            AuthSession(
                userId = session?.user?.id ?: "anon-${java.util.UUID.randomUUID()}",
                email = null,
                displayName = null,
                photoUrl = null,
            ).also { sessionManager.setCurrentSession(it) }
        }

    /**
     * Get the Google provider token from the current session.
     * Used by Google Drive sync operations.
     */
    suspend fun getProviderToken(): Result<String?> =
        runCatching {
            supabase.auth.currentSessionOrNull()?.providerToken
        }

    companion object {
        const val COMPONENT = "SupabaseAuthRepository"

        /**
         * Redirect target for [resetPasswordForEmail].
         *
         * It keeps the LEGACY `nextpage` scheme deliberately: the outgoing URL
         * must be present in the Supabase redirect allowlist, which is a project
         * setting this repository cannot migrate, so switching it to the
         * canonical `nexo://` would break password reset for every user until
         * that list is updated out of band. Both schemes are accepted on the way
         * in (see [com.nexo.presentation.navigation.DeepLinkSchemes]).
         */
        const val RESET_PASSWORD_REDIRECT_URL = "nextpage://auth/reset-password"
        const val SIGNUP_STALE_SESSION_CODE = AuthErrorCodes.SIGNUP_STALE_SESSION

        /**
         * Unified failure message for sign-up when no fresh session is created
         * and a previous session is still active. Indistinguishable on purpose:
         * "email already registered" and "confirmation email pending" look the
         * same without an extra call (REQ-auth-email-register-login-3).
         */
        const val SIGNUP_UNIFIED_MESSAGE =
            "This email is already registered or has a pending confirmation — check your inbox or sign in"

        /**
         * Message for a brand-new sign-up when the project requires email
         * confirmation: the account was created, but the user must confirm the
         * email before signing in.
         */
        const val SIGNUP_CONFIRMATION_PENDING_MESSAGE =
            "Account created — check your inbox to confirm your email and activate it."
    }
}

private const val DEFAULT_EMAIL_LOCALE = "es"
private const val ENGLISH_EMAIL_LOCALE = "en"

/** The email templates exist in Spanish and English; anything else gets Spanish. */
internal fun emailLocale(languageTag: String): String = if (languageTag.substringBefore('-').lowercase() == ENGLISH_EMAIL_LOCALE) ENGLISH_EMAIL_LOCALE else DEFAULT_EMAIL_LOCALE

/**
 * Decides whether [signUpWith] produced a NEW account session.
 *
 * A stale persisted session is the failure mode fixed here: supabase-kt keeps
 * the previous session readable after a `signUpWith(Email)` call that did not
 * create a new session (already-registered email, or confirmation-pending
 * sign-up), so reading `currentSessionOrNull()` naively returns the OLD user
 * and the app would navigate a wrong account into Home.
 *
 * @param priorUserId user id of the session captured BEFORE `signUpWith`.
 * @param freshUserId user id of the session read AFTER `signUpWith`.
 * @return `true` only when a fresh session exists AND it differs from (or the
 *   prior was absent) — i.e. sign-up genuinely created a new account.
 */
internal fun isSignUpNewSession(
    priorUserId: String?,
    freshUserId: String?,
): Boolean = freshUserId != null && (priorUserId == null || priorUserId != freshUserId)

internal fun mapToAuthSession(user: UserInfo?): AuthSession? =
    user?.let {
        AuthSession(
            userId = it.id,
            email = it.email,
            displayName =
                it.userMetadata?.get("full_name").asMetadataString()
                    ?: it.userMetadata?.get("name").asMetadataString(),
            photoUrl =
                it.userMetadata?.get("avatar_url").asMetadataString()
                    ?: it.userMetadata?.get("picture").asMetadataString(),
            provider = it.userMetadata?.get("provider").asMetadataString(),
            createdAt = it.createdAt?.toString(),
        )
    }
