package com.nexo.presentation.feature.auth

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.domain.auth.AuthFailureKind
import com.nexo.domain.auth.AuthUiState
import com.nexo.domain.auth.EMAIL_CODE_LENGTH
import com.nexo.domain.auth.EmailCodePurpose
import com.nexo.domain.auth.EmailCodeRequest
import com.nexo.feature.auth.R
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.tags.AuthTags
import kotlinx.coroutines.delay

/**
 * The emailed code and, in a recovery, the new password that follows it.
 *
 * Leaving only goes through [onLeave]: it clears the pending request, and with no
 * request and no session the screen reports [onClosed].
 */
@Composable
fun EmailCodeScreenContent(
    uiState: AuthUiState,
    onAuthenticated: () -> Unit,
    onClosed: () -> Unit,
    onConfirm: (code: String) -> Unit,
    onResend: () -> Unit,
    onSavePassword: (password: String) -> Unit,
    onClearError: () -> Unit,
    onLeave: () -> Unit,
) {
    val request = uiState.emailCode
    LaunchedEffect(uiState.currentSession, request == null) {
        if (uiState.currentSession != null) {
            onAuthenticated()
        } else if (request == null) {
            onClosed()
        }
    }
    BackHandler(enabled = request != null, onBack = onLeave)

    // Keeps its content while it fades out, when the request is already gone.
    var shown by remember { mutableStateOf(request) }
    if (request != null) shown = request
    val current = shown ?: return
    if (current.choosingPassword) {
        NewPasswordContent(uiState, current, onSavePassword, onClearError, onLeave)
    } else {
        CodeContent(uiState, current, onConfirm, onResend, onClearError, onLeave)
    }
}

@Composable
private fun CodeContent(
    uiState: AuthUiState,
    request: EmailCodeRequest,
    onConfirm: (String) -> Unit,
    onResend: () -> Unit,
    onClearError: () -> Unit,
    onLeave: () -> Unit,
) {
    var code by rememberSaveable { mutableStateOf("") }
    var wrongCodesSeen by rememberSaveable { mutableIntStateOf(request.wrongCodes) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val animate = rememberSystemAnimationsEnabled()
    val shake = remember { Animatable(0f) }
    val complete = code.length == EMAIL_CODE_LENGTH
    val confirm = { if (complete && !uiState.isLoading) onConfirm(code) }

    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    LaunchedEffect(request.wrongCodes) {
        if (request.wrongCodes <= wrongCodesSeen) return@LaunchedEffect
        wrongCodesSeen = request.wrongCodes
        code = ""
        focusRequester.requestFocus()
        keyboard?.show()
        if (animate) shake.animateTo(0f, ShakeSpec)
    }

    AuthScreenScaffold(title = stringResource(R.string.auth_code_title), subtitle = codeSubtitle(request), showBackArrow = true, onNavigateBack = onLeave, opensTyping = true) {
        Spacer(modifier = Modifier.height(24.dp))
        AuthCodeField(
            code = code,
            onCodeChange = { typed ->
                if (!uiState.isLoading) {
                    val completed = typed.length == EMAIL_CODE_LENGTH
                    code = typed
                    if (uiState.errorMessage != null) onClearError()
                    if (completed) onConfirm(typed)
                }
            },
            onDone = confirm,
            errorMessage = uiState.errorMessage.takeIf { uiState.failureKind == AuthFailureKind.WRONG_CODE },
            modifier = Modifier.focusRequester(focusRequester).graphicsLayer { translationX = shake.value.dp.toPx() },
        )
        AuthErrorText(uiState)
        Spacer(modifier = Modifier.height(18.dp))
        AuthPillButton(
            label = stringResource(R.string.auth_code_action),
            onClick = confirm,
            enabled = complete && !uiState.isLoading,
            loading = complete && uiState.isLoading,
            trailingIcon = NexoIcons.ChevronRight,
            modifier = Modifier.testTag(AuthTags.CONFIRM_CODE),
        )
        Spacer(modifier = Modifier.height(14.dp))
        ResendCode(request, onResend)
        TextButton(
            onClick = onLeave,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.heightIn(min = 48.dp).testTag(AuthTags.OTHER_EMAIL),
        ) {
            Text(text = stringResource(R.string.auth_code_other_email), style = AuthText.Footer, fontWeight = FontWeight.Medium, color = AuthLinkOrange)
        }
    }
}

@Composable
private fun codeSubtitle(request: EmailCodeRequest): String =
    stringResource(
        when (request.purpose) {
            EmailCodePurpose.SIGN_UP -> R.string.auth_code_subtitle_sign_up
            EmailCodePurpose.UNCONFIRMED_SIGN_IN -> R.string.auth_code_subtitle_unconfirmed
            EmailCodePurpose.RECOVERY -> R.string.auth_code_subtitle_recovery
        },
        EMAIL_CODE_LENGTH,
        request.email,
    )

@Composable
private fun ResendCode(
    request: EmailCodeRequest,
    onResend: () -> Unit,
) {
    val seconds = rememberResendSeconds(request)
    Box(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        if (seconds > 0) {
            Text(text = stringResource(R.string.auth_code_resend_in, seconds), style = AuthText.Footer, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            AuthFooterLink(
                prefix = stringResource(R.string.auth_code_resend_prefix),
                link = stringResource(R.string.auth_code_resend),
                onClick = onResend,
                modifier = Modifier.testTag(AuthTags.RESEND_CODE),
            )
        }
    }
}

/** Counts by the clock, so rotating the phone or reading the email does not stop it. */
@Composable
private fun rememberResendSeconds(request: EmailCodeRequest): Int {
    var now by remember(request.resendAtMillis) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(request.resendAtMillis) {
        while (request.resendInSeconds(now) > 0) {
            delay(CLOCK_TICK_MS)
            now = System.currentTimeMillis()
        }
    }
    return request.resendInSeconds(now)
}

@Composable
private fun NewPasswordContent(
    uiState: AuthUiState,
    request: EmailCodeRequest,
    onSavePassword: (String) -> Unit,
    onClearError: () -> Unit,
    onLeave: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val form = rememberAuthFormState()
    val submit = {
        if (!uiState.isLoading) {
            form.submit(newPasswordFormErrors(password)) {
                focusManager.clearFocus()
                onSavePassword(password)
            }
        }
    }
    LaunchedEffect(Unit) { form.focusRequester(AuthField.PASSWORD).requestFocus() }
    AuthScreenScaffold(
        title = stringResource(R.string.auth_new_password_title),
        subtitle = stringResource(R.string.auth_new_password_subtitle, request.email),
        showBackArrow = true,
        onNavigateBack = onLeave,
        opensTyping = true,
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        PasswordTextField(
            value = password,
            onValueChange = {
                password = it
                form.clear(AuthField.PASSWORD)
                if (uiState.errorMessage != null) onClearError()
            },
            label = stringResource(R.string.auth_new_password_label),
            hint = stringResource(R.string.auth_password_hint),
            contentType = ContentType.NewPassword,
            onDone = submit,
            errorMessage = form.errorFor(AuthField.PASSWORD)?.let { stringResource(it) },
            modifier = Modifier.focusRequester(form.focusRequester(AuthField.PASSWORD)),
        )
        Spacer(modifier = Modifier.height(15.dp))
        AuthPillButton(
            label = stringResource(R.string.auth_new_password_action),
            onClick = submit,
            enabled = !uiState.isLoading,
            loading = uiState.isLoading,
            trailingIcon = NexoIcons.ChevronRight,
            modifier = Modifier.testTag(AuthTags.SAVE_PASSWORD),
        )
        AuthErrorText(uiState)
    }
}

private const val CLOCK_TICK_MS = 250L

/** Horizontal offsets in dp. */
private val ShakeSpec =
    keyframes<Float> {
        durationMillis = 320
        -9f at 50
        8f at 110
        -6f at 170
        4f at 230
        -2f at 280
    }
