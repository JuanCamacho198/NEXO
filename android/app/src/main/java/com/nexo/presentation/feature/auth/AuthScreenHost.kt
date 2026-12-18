package com.nexo.presentation.feature.auth

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.presentation.viewmodel.AuthViewModel

// Filename is AuthScreenHost, not AuthScreen: the module declares its own
// AuthScreen.kt in this same package, and two files of the same name in one
// package both generate an AuthScreenKt class - legal for the Kotlin compiler,
// fatal for D8 when the two modules are merged.
//
// AuthViewModel is a :app Hilt type shared by MainActivity, DebugPanel,
// AuthNavGraph, SettingsNavGraph and ViewModelProviders, so it cannot move into
// :feature:auth. Only the state-bound `*Content` composables live in the
// module; these thin entry points bind the ViewModel to them.

@Composable
fun AuthScreen(
    viewModel: AuthViewModel,
    onAuthenticated: () -> Unit,
    onContinueLocal: () -> Unit,
    onNavigateToRegister: () -> Unit,
    onNavigateToForgot: () -> Unit,
    onCodeRequested: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LoginScreenContent(
        uiState = uiState,
        onAuthenticated = onAuthenticated,
        onContinueLocal = onContinueLocal,
        onNavigateToRegister = onNavigateToRegister,
        onNavigateToForgot = onNavigateToForgot,
        onCodeRequested = onCodeRequested,
        onGoogleIdToken = viewModel::handleGoogleIdToken,
        onSetError = viewModel::setError,
        onSignIn = viewModel::signIn,
    )
}

@Composable
fun RegisterScreen(
    viewModel: AuthViewModel,
    onAuthenticated: () -> Unit,
    onNavigateBack: () -> Unit,
    onCodeRequested: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    RegisterScreenContent(
        uiState = uiState,
        onAuthenticated = onAuthenticated,
        onNavigateBack = onNavigateBack,
        onCodeRequested = onCodeRequested,
        onGoogleIdToken = viewModel::handleGoogleIdToken,
        onSetError = viewModel::setError,
        onSignUp = viewModel::signUp,
    )
}

@Composable
fun ForgotScreen(
    viewModel: AuthViewModel,
    onAuthenticated: () -> Unit,
    onNavigateBack: () -> Unit,
    onCodeRequested: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    ForgotScreenContent(
        uiState = uiState,
        onAuthenticated = onAuthenticated,
        onNavigateBack = onNavigateBack,
        onCodeRequested = onCodeRequested,
        onSendCode = viewModel::resetPassword,
    )
}

@Composable
fun EmailCodeScreen(
    viewModel: AuthViewModel,
    onAuthenticated: () -> Unit,
    onClosed: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    EmailCodeScreenContent(
        uiState = uiState,
        onAuthenticated = onAuthenticated,
        onClosed = onClosed,
        onConfirm = viewModel.emailCodes::confirm,
        onResend = viewModel.emailCodes::resend,
        onSavePassword = viewModel.emailCodes::savePassword,
        onClearError = viewModel::clearError,
        onLeave = viewModel.emailCodes::leave,
    )
}
