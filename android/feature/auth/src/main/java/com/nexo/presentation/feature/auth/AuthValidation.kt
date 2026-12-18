package com.nexo.presentation.feature.auth

import com.nexo.domain.auth.AuthFailureKind
import com.nexo.feature.auth.R

/** Minimum password length enforced client-side on the register screen (SCEN-3). */
const val MIN_PASSWORD_LENGTH = 8

/** The rule `auth_password_hint` states: long enough, with letters and numbers. */
fun isPasswordValid(password: String): Boolean = password.length >= MIN_PASSWORD_LENGTH && password.any(Char::isLetter) && password.any(Char::isDigit)

private val EmailShape = Regex("""[^\s@]+@[^\s@.]+(\.[^\s@.]+)+""")

/** Wrong fields in the order the form shows them, each with the message that says how to fix it. */
internal fun registerFormErrors(
    fullName: String,
    email: String,
    password: String,
): Map<AuthField, Int> =
    fieldErrors(
        AuthField.NAME to R.string.auth_field_name_required.takeIf { fullName.isBlank() },
        AuthField.EMAIL to emailError(email),
        AuthField.PASSWORD to newPasswordError(password),
    )

/** An existing password is not held to [isPasswordValid]: the account may predate it. */
internal fun loginFormErrors(
    email: String,
    password: String,
): Map<AuthField, Int> = fieldErrors(AuthField.EMAIL to emailError(email), AuthField.PASSWORD to passwordMissing(password))

internal fun newPasswordFormErrors(password: String): Map<AuthField, Int> = fieldErrors(AuthField.PASSWORD to newPasswordError(password))

internal fun forgotFormErrors(email: String): Map<AuthField, Int> = fieldErrors(AuthField.EMAIL to emailError(email))

private fun emailError(email: String): Int? =
    when {
        email.isBlank() -> R.string.auth_field_email_required
        !EmailShape.matches(email) -> R.string.auth_field_email_invalid
        else -> null
    }

private fun newPasswordError(password: String): Int? = passwordMissing(password) ?: R.string.auth_field_password_weak.takeIf { !isPasswordValid(password) }

private fun passwordMissing(password: String): Int? = R.string.auth_field_password_required.takeIf { password.isEmpty() }

private fun fieldErrors(vararg checks: Pair<AuthField, Int?>): Map<AuthField, Int> = buildMap { checks.forEach { (field, message) -> if (message != null) put(field, message) } }

fun authFailureMessageTemplateRes(failureKind: AuthFailureKind?): Int? =
    when (failureKind) {
        AuthFailureKind.CONFIG_ERROR -> R.string.auth_failure_config_error_with_details
        AuthFailureKind.WIRING_ERROR -> R.string.auth_failure_wiring_error_with_details
        else -> null
    }
