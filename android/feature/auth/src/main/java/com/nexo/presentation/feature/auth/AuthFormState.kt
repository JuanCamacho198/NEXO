package com.nexo.presentation.feature.auth

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester

internal enum class AuthField { NAME, EMAIL, PASSWORD }

/** Which fields of an auth form are wrong, and how to take the user to them. */
@Stable
internal class AuthFormState {
    private val focusRequesters = AuthField.entries.associateWith { FocusRequester() }
    private var errors by mutableStateOf(emptyMap<AuthField, Int>())

    @StringRes
    fun errorFor(field: AuthField): Int? = errors[field]

    fun focusRequester(field: AuthField): FocusRequester = focusRequesters.getValue(field)

    fun clear(field: AuthField) {
        errors = errors - field
    }

    /** Shows [found] and returns the first field to fix, or null when the form can be sent. */
    fun check(found: Map<AuthField, Int>): AuthField? {
        errors = found
        return found.keys.firstOrNull()
    }

    fun submit(
        found: Map<AuthField, Int>,
        send: () -> Unit,
    ) {
        val toFix = check(found)
        if (toFix == null) send() else focusRequester(toFix).requestFocus()
    }
}

@Composable
internal fun rememberAuthFormState(): AuthFormState = remember { AuthFormState() }
