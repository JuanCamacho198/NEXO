package com.nexo.domain.auth

import org.junit.Assert.assertEquals
import org.junit.Test

class EmailCodeTest {
    @Test
    fun typingPastingAndBackspace() {
        assertEquals("12", nextEmailCode("1", "12"))
        assertEquals("1", nextEmailCode("12", "1"))
        assertEquals("12", nextEmailCode("12", "12a"))
        assertEquals("123456", nextEmailCode("", "123 456"))
        assertEquals("123456", nextEmailCode("", " 123-456\n"))
        assertEquals("123456", nextEmailCode("12345", "1234567").take(EMAIL_CODE_LENGTH))
        assertEquals("a whole code replaces a half-typed one", "654321", nextEmailCode("12", "12654321"))
        assertEquals("123456", nextEmailCode("123456", "1234567"))
    }

    @Test
    fun resendCountdownRoundsUpAndStaysWithinAMinute() {
        val request = EmailCodeRequest("ana@correo.com", EmailCodePurpose.SIGN_UP, resendAtMillis = 100_000)
        assertEquals(60, request.resendInSeconds(40_000))
        assertEquals(1, request.resendInSeconds(99_999))
        assertEquals(0, request.resendInSeconds(100_000))
        assertEquals(0, request.resendInSeconds(500_000))
        assertEquals("clock moved back", 60, request.resendInSeconds(0))
    }
}
