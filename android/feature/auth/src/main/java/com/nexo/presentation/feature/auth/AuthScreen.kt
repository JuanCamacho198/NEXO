package com.nexo.presentation.feature.auth

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.nexo.domain.auth.AuthFailureKind
import com.nexo.domain.auth.AuthUiState
import com.nexo.feature.auth.R
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.tags.AuthTags

private const val AUTH_SCREEN_TAG = "AuthScreen"

@Composable
fun LoginScreenContent(
    uiState: AuthUiState,
    onAuthenticated: () -> Unit,
    onContinueLocal: () -> Unit,
    onNavigateToRegister: () -> Unit,
    onNavigateToForgot: () -> Unit,
    onGoogleIdToken: (String) -> Unit,
    onSetError: (String) -> Unit,
    onSignIn: (email: String, password: String) -> Unit,
) {
    val buttonDisabledReason = resolveGoogleButtonDisabledReason(uiState)
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var emailFormExpanded by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    BackHandler(enabled = emailFormExpanded) {
        focusManager.clearFocus()
        emailFormExpanded = false
    }
    LaunchedEffect(uiState.currentSession) {
        if (uiState.currentSession != null) onAuthenticated()
    }
    LaunchedEffect(buttonDisabledReason, uiState.failureKind) {
        Log.d(AUTH_SCREEN_TAG, "Google diagnostics: $buttonDisabledReason, configured=${uiState.isConfigured}, wiring=${uiState.hasWiringIssue}, loading=${uiState.isLoading}, failure=${uiState.failureKind}")
    }
    AuthScreenScaffold(title = stringResource(R.string.auth_welcome_title), subtitle = stringResource(R.string.auth_login_subtitle), showBackArrow = false, onNavigateBack = {}) {
        AuthConfigError(uiState)
        GoogleSignInButton(uiState = uiState, onGoogleIdToken = onGoogleIdToken, onSetError = onSetError)
        Spacer(modifier = Modifier.height(AuthButtonGap))
        // The toggle gives way to the form it opens, instead of lingering as a
        // second button that no longer does anything.
        AnimatedVisibility(visible = !emailFormExpanded, modifier = Modifier.glowBleed(), enter = fadeIn() + expandVertically(expandFrom = Alignment.Top), exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top)) {
            AuthPillButton(
                label = stringResource(R.string.auth_continue_with_email),
                onClick = { emailFormExpanded = true },
                enabled = !uiState.isLoading,
                leadingIcon = { Icon(imageVector = NexoIcons.Email, contentDescription = null, modifier = Modifier.size(26.dp)) },
                trailingIcon = NexoIcons.ChevronRight,
                modifier = Modifier.glowBleedPadding().testTag(AuthTags.EMAIL_TOGGLE),
            )
        }
        AnimatedVisibility(visible = emailFormExpanded, modifier = Modifier.glowBleed(), enter = fadeIn() + expandVertically(expandFrom = Alignment.Top), exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top)) {
            Column(modifier = Modifier.fillMaxWidth().glowBleedPadding()) {
                AuthOrDivider(text = stringResource(R.string.auth_or_login_with))
                Spacer(modifier = Modifier.height(16.dp))
                AuthTextField(value = email, onValueChange = { email = it }, label = stringResource(R.string.auth_email_label), leadingIcon = AuthFieldIcons.Mail, imeAction = ImeAction.Next, modifier = Modifier.testTag(AuthTags.EMAIL))
                Spacer(modifier = Modifier.height(AuthFieldGap))
                PasswordTextField(value = password, onValueChange = { password = it }, label = stringResource(R.string.auth_password_label))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = onNavigateToForgot,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(start = 12.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag(AuthTags.FORGOT_LINK),
                    ) {
                        Text(text = stringResource(R.string.auth_forgot_password), style = AuthText.Footer, fontWeight = FontWeight.Medium, color = AuthLinkOrange)
                    }
                }
                AuthPillButton(label = stringResource(R.string.auth_login_action), onClick = { onSignIn(email, password) }, enabled = !uiState.isLoading, trailingIcon = NexoIcons.ChevronRight, modifier = Modifier.testTag(AuthTags.SIGNIN))
            }
        }
        AuthDevBypass(onContinueLocal)
        AuthErrorText(uiState)
        Spacer(modifier = Modifier.height(21.dp))
        AuthFooterLink(prefix = stringResource(R.string.auth_register_footer_prefix), link = stringResource(R.string.auth_register_footer_link), onClick = onNavigateToRegister, modifier = Modifier.testTag(AuthTags.REGISTER_LINK))
        Spacer(modifier = Modifier.height(11.dp))
        AuthLegalNotice()
    }
}

private val AuthButtonGap = 15.dp
private val AuthFieldGap = 12.dp

@Composable
fun RegisterScreenContent(
    uiState: AuthUiState,
    onAuthenticated: () -> Unit,
    onNavigateBack: () -> Unit,
    onGoogleIdToken: (String) -> Unit,
    onSetError: (String) -> Unit,
    onSignUp: (email: String, password: String, fullName: String) -> Unit,
) {
    var fullName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    LaunchedEffect(uiState.currentSession) { if (uiState.currentSession != null) onAuthenticated() }
    LaunchedEffect(uiState.failureKind) { if (uiState.failureKind == AuthFailureKind.CONFIRMATION_PENDING) onNavigateBack() }
    AuthScreenScaffold(title = stringResource(R.string.auth_register_title), showBackArrow = true, onNavigateBack = onNavigateBack) {
        Spacer(modifier = Modifier.height(24.dp))
        AuthTextField(value = fullName, onValueChange = { fullName = it }, label = stringResource(R.string.auth_full_name_label), placeholder = stringResource(R.string.auth_full_name_placeholder), leadingIcon = AuthFieldIcons.Person, imeAction = ImeAction.Next, modifier = Modifier.testTag(AuthTags.FULLNAME))
        Spacer(modifier = Modifier.height(AuthFieldGap))
        AuthTextField(value = email, onValueChange = { email = it }, label = stringResource(R.string.auth_email_label), leadingIcon = AuthFieldIcons.Mail, imeAction = ImeAction.Next, modifier = Modifier.testTag(AuthTags.EMAIL))
        Spacer(modifier = Modifier.height(AuthFieldGap))
        PasswordTextField(value = password, onValueChange = { password = it }, label = stringResource(R.string.auth_password_label), hint = stringResource(R.string.auth_password_hint))
        Spacer(modifier = Modifier.height(16.dp))
        AuthPillButton(label = stringResource(R.string.auth_register_action), onClick = { if (isPasswordValid(password)) onSignUp(email, password, fullName) }, enabled = !uiState.isLoading, modifier = Modifier.testTag(AuthTags.SIGNUP))
        Spacer(modifier = Modifier.height(24.dp))
        AuthOrDivider(text = stringResource(R.string.auth_or_register_with))
        Spacer(modifier = Modifier.height(16.dp))
        GoogleSignInButton(uiState = uiState, onGoogleIdToken = onGoogleIdToken, onSetError = onSetError)
        AuthErrorText(uiState)
        Spacer(modifier = Modifier.height(24.dp))
        AuthFooterLink(prefix = stringResource(R.string.auth_login_footer_prefix), link = stringResource(R.string.auth_login_footer_link), onClick = onNavigateBack, modifier = Modifier.testTag(AuthTags.LOGIN_LINK))
    }
}

@Composable
fun ForgotScreenContent(
    uiState: AuthUiState,
    onAuthenticated: () -> Unit,
    onNavigateBack: () -> Unit,
    onResetPassword: (email: String) -> Unit,
) {
    var email by remember { mutableStateOf("") }
    LaunchedEffect(uiState.currentSession) { if (uiState.currentSession != null) onAuthenticated() }
    AuthScreenScaffold(title = stringResource(R.string.auth_forgot_title), subtitle = stringResource(R.string.auth_forgot_subtitle), showBackArrow = true, onNavigateBack = onNavigateBack) {
        Spacer(modifier = Modifier.height(24.dp))
        AuthTextField(value = email, onValueChange = { email = it }, label = stringResource(R.string.auth_email_label), leadingIcon = AuthFieldIcons.Mail, imeAction = ImeAction.Done, modifier = Modifier.testTag(AuthTags.EMAIL))
        Spacer(modifier = Modifier.height(16.dp))
        AuthPillButton(label = stringResource(R.string.auth_send_reset_email), onClick = { onResetPassword(email) }, enabled = !uiState.isLoading, modifier = Modifier.testTag(AuthTags.SEND_RESET))
        AuthErrorText(uiState)
    }
}
