package com.nexo.domain.auth

/** Must match "Email OTP length" in the Supabase project. */
const val EMAIL_CODE_LENGTH = 6

/** The server sends one email per address and minute. */
const val EMAIL_CODE_RESEND_SECONDS = 60

enum class EmailCodePurpose {
    SIGN_UP,

    /** Sign-in with the right password for an address that was never confirmed. */
    UNCONFIRMED_SIGN_IN,

    RECOVERY,
}

/**
 * An emailed code the app is waiting for.
 *
 * @property resendAtMillis Wall-clock time from which another code may be asked for.
 * @property wrongCodes Grows with every rejected code, so the screen can react to each one.
 * @property choosingPassword The recovery code was accepted and only the new password is
 *   missing. Not signed in yet.
 */
data class EmailCodeRequest(
    val email: String,
    val purpose: EmailCodePurpose,
    val resendAtMillis: Long,
    val wrongCodes: Int = 0,
    val choosingPassword: Boolean = false,
) {
    /** Never more than [EMAIL_CODE_RESEND_SECONDS], even if the device clock moved back. */
    fun resendInSeconds(nowMillis: Long): Int = ((resendAtMillis - nowMillis + MILLIS - 1) / MILLIS).coerceIn(0, EMAIL_CODE_RESEND_SECONDS.toLong()).toInt()

    private companion object {
        const val MILLIS = 1_000L
    }
}

/**
 * The code after the user edits the field from [previous] to [typed]. Separators
 * are dropped, and a whole code pasted over a half-typed one replaces it.
 */
fun nextEmailCode(
    previous: String,
    typed: String,
): String {
    val digits = typed.filter { it in '0'..'9' }
    val inserted = digits.removePrefix(previous)
    return (if (inserted.length >= EMAIL_CODE_LENGTH) inserted else digits).take(EMAIL_CODE_LENGTH)
}
