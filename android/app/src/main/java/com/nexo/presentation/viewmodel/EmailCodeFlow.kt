package com.nexo.presentation.viewmodel

import androidx.lifecycle.SavedStateHandle
import com.nexo.domain.auth.AuthFailureKind
import com.nexo.domain.auth.AuthUiState
import com.nexo.domain.auth.EMAIL_CODE_RESEND_SECONDS
import com.nexo.domain.auth.EmailCodePurpose
import com.nexo.domain.auth.EmailCodeRequest
import com.nexo.domain.error.AppError
import com.nexo.domain.error.AuthErrorCodes
import com.nexo.domain.error.EmailSentRecently
import com.nexo.domain.model.AuthSession
import com.nexo.domain.repository.EmailCodeAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What [EmailCodeFlow] needs from its ViewModel to send mail and to word things. */
interface EmailCodeHost {
    suspend fun sendRecoveryCode(email: String): Result<Unit>

    suspend fun notifyCodeSent(alreadySent: Boolean)

    fun failed(
        state: AuthUiState,
        error: Throwable?,
    ): AuthUiState
}

/**
 * The part of the auth state between "we emailed you a code" and being signed in.
 *
 * [AuthUiState.currentSession] is what opens the app, so it is only set here once the
 * sign-up code is confirmed or the new password saved. The pending request survives
 * process death, since reading the email means leaving the app; a verified recovery
 * does not, because its session only exists in memory.
 */
class EmailCodeFlow(
    private val state: MutableStateFlow<AuthUiState>,
    private val scope: CoroutineScope,
    private val auth: EmailCodeAuth,
    private val saved: SavedStateHandle,
    private val host: EmailCodeHost,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var job: Job? = null

    /** In memory only; see [EmailCodeAuth.confirmSignUp]. */
    private var signUpPassword: String? = null

    init {
        restore()?.let { request -> state.update { it.copy(emailCode = request) } }
    }

    /** Opens the code screen for a code just emailed, or emailed moments ago ([recent]). */
    fun codeSent(
        email: String,
        purpose: EmailCodePurpose,
        recent: EmailSentRecently? = null,
        signUpPassword: String? = null,
    ) {
        this.signUpPassword = signUpPassword
        open(EmailCodeRequest(email, purpose, nextResendAt(recent)), error = null)
    }

    /**
     * Sign-in with the right password but an unconfirmed address. The screen opens
     * even if the email fails, with the reason and the resend link at hand.
     */
    suspend fun confirmBeforeSignIn(email: String) {
        val error = auth.resendSignUpCode(email).exceptionOrNull()
        val sent = error == null || error is EmailSentRecently
        signUpPassword = null
        open(
            EmailCodeRequest(email, EmailCodePurpose.UNCONFIRMED_SIGN_IN, if (sent) nextResendAt(error as? EmailSentRecently) else now()),
            error.takeUnless { sent },
        )
    }

    fun confirm(code: String) =
        run { request ->
            if (request.purpose == EmailCodePurpose.RECOVERY) {
                auth.verifyRecoveryCode(request.email, code).fold(
                    onSuccess = { open(request.copy(choosingPassword = true), error = null) },
                    onFailure = { codeRejected(request, it) },
                )
            } else {
                auth.confirmSignUp(request.email, code, signUpPassword).fold(
                    onSuccess = ::signedIn,
                    onFailure = { codeRejected(request, it) },
                )
            }
        }

    fun savePassword(password: String) =
        run { request ->
            auth.finishRecovery(password).fold(
                onSuccess = ::signedIn,
                onFailure = { error ->
                    // The recovery ran out of time: back to the code, free to ask for another.
                    val over = error.code() == AuthErrorCodes.OTP_EXPIRED
                    open(if (over) request.copy(choosingPassword = false, resendAtMillis = now()) else request, error)
                },
            )
        }

    fun resend() =
        run { request ->
            val result = if (request.purpose == EmailCodePurpose.RECOVERY) host.sendRecoveryCode(request.email) else auth.resendSignUpCode(request.email)
            val error = result.exceptionOrNull()
            if (error == null || error is EmailSentRecently) {
                open(request.copy(resendAtMillis = nextResendAt(error as? EmailSentRecently)), error = null)
                host.notifyCodeSent(alreadySent = error != null)
            } else {
                open(request, error)
            }
        }

    /** "Use another email", back, or the ViewModel going away. */
    fun leave() {
        job?.cancel()
        signUpPassword = null
        auth.abandonRecovery()
        save(null)
        state.update { it.copy(emailCode = null, isLoading = false, errorMessage = null, failureKind = AuthFailureKind.NONE) }
    }

    private fun run(action: suspend (EmailCodeRequest) -> Unit) {
        val request = state.value.emailCode ?: return
        if (state.value.isLoading) return
        state.update { it.copy(isLoading = true, errorMessage = null, failureKind = AuthFailureKind.NONE) }
        job = scope.launch { action(request) }
    }

    private fun codeRejected(
        request: EmailCodeRequest,
        error: Throwable,
    ) {
        val wrong = error.code() == AuthErrorCodes.OTP_EXPIRED
        open(if (wrong) request.copy(wrongCodes = request.wrongCodes + 1) else request, error)
    }

    private fun signedIn(session: AuthSession) {
        signUpPassword = null
        save(null)
        state.update { it.copy(emailCode = null, currentSession = session, isLoading = false, errorMessage = null, failureKind = AuthFailureKind.NONE) }
    }

    private fun open(
        request: EmailCodeRequest,
        error: Throwable?,
    ) {
        save(request.takeUnless { it.choosingPassword })
        state.update { host.failed(it.copy(emailCode = request, isLoading = false), error) }
    }

    private fun save(request: EmailCodeRequest?) {
        saved[KEY_EMAIL] = request?.email
        saved[KEY_PURPOSE] = request?.purpose?.name
        saved[KEY_RESEND_AT] = request?.resendAtMillis
    }

    private fun restore(): EmailCodeRequest? {
        val email = saved.get<String>(KEY_EMAIL) ?: return null
        val purpose = EmailCodePurpose.entries.firstOrNull { it.name == saved.get<String>(KEY_PURPOSE) } ?: return null
        return EmailCodeRequest(email, purpose, saved.get<Long>(KEY_RESEND_AT) ?: 0L)
    }

    private fun nextResendAt(recent: EmailSentRecently? = null) = now() + (recent?.retryInSeconds ?: EMAIL_CODE_RESEND_SECONDS) * MILLIS

    private fun Throwable.code() = (this as? AppError)?.code

    private companion object {
        const val KEY_EMAIL = "emailCode.email"
        const val KEY_PURPOSE = "emailCode.purpose"
        const val KEY_RESEND_AT = "emailCode.resendAt"
        const val MILLIS = 1_000L
    }
}
