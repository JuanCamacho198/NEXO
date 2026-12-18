package com.nexo.presentation.feature.auth

import com.nexo.feature.auth.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AuthFormStateTest {
    @Test
    fun registerReportsEveryProblemInTheOrderOfTheForm() {
        assertEquals(
            listOf(
                AuthField.NAME to R.string.auth_field_name_required,
                AuthField.EMAIL to R.string.auth_field_email_required,
                AuthField.PASSWORD to R.string.auth_field_password_required,
            ),
            registerFormErrors(fullName = "  ", email = "", password = "").toList(),
        )
    }

    @Test
    fun registerHoldsThePasswordToTheRuleInTheHint() {
        listOf("abc1234", "abcdefgh", "12345678").forEach {
            assertEquals(it, mapOf(AuthField.PASSWORD to R.string.auth_field_password_weak), registerFormErrors("Ana", "ana@mail.com", it))
        }
        listOf("abcd1234", "ñandú 2026").forEach {
            assertEquals(it, emptyMap<AuthField, Int>(), registerFormErrors("Ana", "ana@mail.com", it))
        }
    }

    @Test
    fun loginAsksForAPasswordButDoesNotJudgeItsLength() {
        assertEquals(mapOf(AuthField.PASSWORD to R.string.auth_field_password_required), loginFormErrors("ana@mail.com", ""))
        assertEquals(emptyMap<AuthField, Int>(), loginFormErrors("ana@mail.com", "old"))
    }

    @Test
    fun emailNeedsANameADomainAndADot() {
        listOf("ana", "ana@", "@mail.com", "ana@mail", "ana@mail.", "a na@mail.com", "ana@@mail.com").forEach {
            assertEquals(it, mapOf(AuthField.EMAIL to R.string.auth_field_email_invalid), forgotFormErrors(it))
        }
        listOf("ana@mail.com", "ana.g+nexo@mail.co.uk", "ñandú@correo.es").forEach {
            assertEquals(it, emptyMap<AuthField, Int>(), forgotFormErrors(it))
        }
        assertEquals(mapOf(AuthField.EMAIL to R.string.auth_field_email_required), forgotFormErrors(""))
    }

    @Test
    fun checkPointsAtTheFirstFieldToFixAndTypingClearsOnlyItsError() {
        val form = AuthFormState()

        assertEquals(AuthField.EMAIL, form.check(registerFormErrors("Ana", "ana", "short")))
        assertNull(form.errorFor(AuthField.NAME))
        assertEquals(R.string.auth_field_email_invalid, form.errorFor(AuthField.EMAIL))

        form.clear(AuthField.EMAIL)
        assertNull(form.errorFor(AuthField.EMAIL))
        assertEquals(R.string.auth_field_password_weak, form.errorFor(AuthField.PASSWORD))

        assertNull(form.check(registerFormErrors("Ana", "ana@mail.com", "long enough 1")))
        assertNull(form.errorFor(AuthField.PASSWORD))
    }
}
