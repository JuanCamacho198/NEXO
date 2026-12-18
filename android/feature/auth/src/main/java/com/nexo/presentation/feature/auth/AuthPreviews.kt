package com.nexo.presentation.feature.auth

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import com.nexo.domain.auth.AuthFailureKind
import com.nexo.domain.auth.AuthUiState
import com.nexo.domain.auth.EMAIL_CODE_RESEND_SECONDS
import com.nexo.domain.auth.EmailCodePurpose
import com.nexo.domain.auth.EmailCodeRequest
import com.nexo.ui.theme.NexoTheme
import kotlinx.coroutines.delay

@Preview(showBackground = true)
@Composable
private fun AuthScreenDarkPreview() {
    NexoTheme(darkTheme = true) {
        LoginScreenContent(
            uiState = AuthUiState(currentSession = null, isCheckingSession = false, isConfigured = true, hasWiringIssue = false, isLoading = false, errorMessage = null, failureKind = AuthFailureKind.NONE),
            onAuthenticated = {},
            onContinueLocal = {},
            onNavigateToRegister = {},
            onNavigateToForgot = {},
            onCodeRequested = {},
            onGoogleIdToken = {},
            onSetError = {},
            onSignIn = { _, _ -> },
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun AuthScreenLightPreview() {
    NexoTheme(darkTheme = false) {
        LoginScreenContent(
            uiState = AuthUiState(currentSession = null, isCheckingSession = false, isConfigured = true, hasWiringIssue = false, isLoading = false, errorMessage = null, failureKind = AuthFailureKind.NONE),
            onAuthenticated = {},
            onContinueLocal = {},
            onNavigateToRegister = {},
            onNavigateToForgot = {},
            onCodeRequested = {},
            onGoogleIdToken = {},
            onSetError = {},
            onSignIn = { _, _ -> },
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun RegisterScreenPreview() {
    NexoTheme(darkTheme = false) {
        RegisterScreenContent(
            uiState = AuthUiState(currentSession = null, isCheckingSession = false, isConfigured = true, hasWiringIssue = false, isLoading = false, errorMessage = null, failureKind = AuthFailureKind.NONE),
            onAuthenticated = {},
            onNavigateBack = {},
            onCodeRequested = {},
            onGoogleIdToken = {},
            onSetError = {},
            onSignUp = { _, _, _ -> },
        )
    }
}

@Preview(showBackground = true)
@Composable
internal fun ForgotScreenPreview() {
    ForgotScreenContent(uiState = AuthUiState(isCheckingSession = false), onAuthenticated = {}, onNavigateBack = {}, onCodeRequested = {}, onSendCode = {})
}

@Preview(showBackground = true)
@Composable
internal fun SignUpCodePreview() = CodePreview(EmailCodePurpose.SIGN_UP, resendIn = EMAIL_CODE_RESEND_SECONDS)

@Preview(showBackground = true)
@Composable
internal fun RecoveryCodePreview() = CodePreview(EmailCodePurpose.RECOVERY, resendIn = 0)

@Preview(showBackground = true)
@Composable
internal fun NewPasswordPreview() = CodePreview(EmailCodePurpose.RECOVERY, resendIn = 0, choosingPassword = true)

private const val WRONG_CODE_SAMPLE = "El código no es correcto o ya caducó. Revísalo o pide otro."

/** Every code is wrong here, as the server would answer after a moment. */
@Composable
private fun CodePreview(
    purpose: EmailCodePurpose,
    resendIn: Int,
    choosingPassword: Boolean = false,
) {
    var state by remember {
        val request = EmailCodeRequest("ana.garcia@correo.com", purpose, System.currentTimeMillis() + resendIn * 1_000L, choosingPassword = choosingPassword)
        mutableStateOf(AuthUiState(isCheckingSession = false, emailCode = request))
    }
    LaunchedEffect(state.isLoading) {
        if (!state.isLoading) return@LaunchedEffect
        delay(1_000)
        val request = state.emailCode ?: return@LaunchedEffect
        state = state.copy(isLoading = false, errorMessage = WRONG_CODE_SAMPLE, failureKind = AuthFailureKind.WRONG_CODE, emailCode = request.copy(wrongCodes = request.wrongCodes + 1))
    }
    EmailCodeScreenContent(
        uiState = state,
        onAuthenticated = {},
        onClosed = {},
        onConfirm = { state = state.copy(isLoading = true, errorMessage = null, failureKind = AuthFailureKind.NONE) },
        onResend = { state = state.copy(emailCode = state.emailCode?.copy(resendAtMillis = System.currentTimeMillis() + EMAIL_CODE_RESEND_SECONDS * 1_000L)) },
        onSavePassword = {},
        onClearError = { state = state.copy(errorMessage = null, failureKind = AuthFailureKind.NONE) },
        onLeave = {},
    )
}
