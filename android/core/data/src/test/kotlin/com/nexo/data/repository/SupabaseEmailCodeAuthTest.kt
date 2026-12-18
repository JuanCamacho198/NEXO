package com.nexo.data.repository

import com.nexo.data.session.SessionManager
import com.nexo.domain.error.AppError
import com.nexo.domain.error.AuthErrorCodes
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.MemorySessionManager
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.minimalConfig
import io.github.jan.supabase.createSupabaseClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real supabase-kt clients on a mock HTTP engine: what matters is which one ends up with a session. */
class SupabaseEmailCodeAuthTest {
    private class Call(
        val path: String,
        val body: JsonObject,
        val token: String?,
    )

    private val calls = mutableListOf<Call>()
    private val answers = mutableMapOf<String, Pair<HttpStatusCode, String>>()
    private val savedToDisk = MemorySessionManager()
    private val sessionManager = mockk<SessionManager> { coEvery { setCurrentSession(any()) } returns Result.success(Unit) }
    private val app = client(isApp = true)
    private val codes = SupabaseEmailCodeAuth(sessionManager, appClient = { app }, codeClient = { client(isApp = false) })
    private val accounts = SupabaseAuthRepository(sessionManager, emailLanguage = { "en-GB" }, appClient = { app })

    private fun client(isApp: Boolean): SupabaseClient =
        createSupabaseClient("https://test.supabase.co", "anon-key") {
            httpEngine =
                MockEngine { request ->
                    val path = request.url.encodedPath.substringAfterLast('/')
                    val body = (request.body as? TextContent)?.text?.ifBlank { null } ?: "{}"
                    calls += Call(path, Json.parseToJsonElement(body).jsonObject, request.headers[HttpHeaders.Authorization])
                    val (status, answer) = answers[path] ?: (HttpStatusCode.OK to "{}")
                    respond(answer, status, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            install(Auth) {
                minimalConfig()
                if (isApp) {
                    autoSaveToStorage = true
                    sessionManager = savedToDisk
                }
            }
        }

    private fun Call.text(key: String) = body[key]?.jsonPrimitive?.content

    private fun errorCode(result: Result<*>) = (result.exceptionOrNull() as AppError).code

    private suspend fun assertSignedOut() {
        assertNull(app.auth.currentSessionOrNull())
        assertNull(savedToDisk.loadSession())
        coVerify(exactly = 0) { sessionManager.setCurrentSession(any()) }
    }

    @Test
    fun recovery_onlyReachesTheAppOnceThePasswordIsSaved() =
        runBlocking {
            answers["verify"] = HttpStatusCode.OK to SESSION
            answers["user"] = HttpStatusCode.OK to USER

            assertTrue(codes.verifyRecoveryCode(EMAIL, "123456").isSuccess)
            assertEquals("recovery", calls.single().text("type"))
            assertEquals("123456", calls.single().text("token"))
            assertSignedOut()

            val session = codes.finishRecovery("new-pass1").getOrThrow()

            assertEquals("new-pass1", calls.last().text("password"))
            assertEquals("Bearer access-1", calls.last().token)
            assertEquals("user-1", session.userId)
            assertEquals("access-1", app.auth.currentSessionOrNull()?.accessToken)
            assertNotNull(savedToDisk.loadSession())
        }

    @Test
    fun recovery_staysOutAfterARejectedPassword_andCanBeRetried() =
        runBlocking {
            answers["verify"] = HttpStatusCode.OK to SESSION
            answers["user"] = HttpStatusCode.UnprocessableEntity to error("same_password", "New password should be different from the old password.")
            codes.verifyRecoveryCode(EMAIL, "123456").getOrThrow()

            assertEquals(AuthErrorCodes.SAME_PASSWORD, errorCode(codes.finishRecovery("old-pass1")))
            assertSignedOut()

            answers["user"] = HttpStatusCode.OK to USER
            assertTrue(codes.finishRecovery("new-pass1").isSuccess)
        }

    @Test
    fun abandonedRecovery_cannotBeFinished() =
        runBlocking {
            answers["verify"] = HttpStatusCode.OK to SESSION
            codes.verifyRecoveryCode(EMAIL, "123456").getOrThrow()
            codes.abandonRecovery()

            assertEquals(AuthErrorCodes.OTP_EXPIRED, errorCode(codes.finishRecovery("new-pass1")))
            assertTrue(calls.none { it.path == "user" })
            assertSignedOut()
        }

    @Test
    fun leavingOnceThePasswordIsSaved_doesNotEndTheSessionTheAppJustGot() =
        runBlocking {
            answers["verify"] = HttpStatusCode.OK to SESSION
            answers["user"] = HttpStatusCode.OK to USER
            coEvery { sessionManager.setCurrentSession(any()) } coAnswers {
                codes.abandonRecovery()
                Result.success(Unit)
            }
            codes.verifyRecoveryCode(EMAIL, "123456").getOrThrow()

            assertTrue(codes.finishRecovery("new-pass1").isSuccess)
            assertEquals(listOf("verify", "user"), calls.map { it.path })
        }

    @Test
    fun wrongCode_isReportedAndLeavesNoSession() =
        runBlocking {
            answers["verify"] = HttpStatusCode.Forbidden to error("otp_expired", "Token has expired or is invalid")

            assertEquals(AuthErrorCodes.OTP_EXPIRED, errorCode(codes.verifyRecoveryCode(EMAIL, "000000")))
            assertEquals(AuthErrorCodes.OTP_EXPIRED, errorCode(codes.confirmSignUp(EMAIL, "000000", "pass1234")))
            assertEquals(listOf("verify", "verify"), calls.map { it.path })
            assertSignedOut()
        }

    @Test
    fun signUpCode_savesTheTypedPasswordAgain_andIgnoresItBeingTheSame() =
        runBlocking {
            answers["verify"] = HttpStatusCode.OK to SESSION
            answers["user"] = HttpStatusCode.UnprocessableEntity to error("same_password", "New password should be different from the old password.")

            assertTrue(codes.confirmSignUp(EMAIL, "123456", "typed-pass1").isSuccess)

            assertEquals(listOf("verify", "user"), calls.map { it.path })
            assertEquals("email", calls.first().text("type"))
            assertEquals("typed-pass1", calls.last().text("password"))
            assertEquals("access-1", app.auth.currentSessionOrNull()?.accessToken)
        }

    @Test
    fun signUpCode_withoutAKnownPassword_leavesItAlone() =
        runBlocking {
            answers["verify"] = HttpStatusCode.OK to SESSION
            assertTrue(codes.confirmSignUp(EMAIL, "123456", password = null).isSuccess)
            assertEquals(listOf("verify"), calls.map { it.path })
        }

    @Test
    fun resend_asksForASignUpCode() =
        runBlocking {
            codes.resendSignUpCode(EMAIL).getOrThrow()
            assertEquals("signup", calls.single().text("type"))
            assertEquals(EMAIL, calls.single().text("email"))
        }

    @Test
    fun signUp_sendsNameAndLanguage_andWaitsForTheCode() =
        runBlocking {
            answers["signup"] = HttpStatusCode.OK to USER.replace("\"identities\":[]", "\"identities\":null")

            assertEquals(AuthErrorCodes.SIGNUP_CONFIRMATION_PENDING, errorCode(accounts.signUp(EMAIL, "pass1234", "Ana")))

            val data =
                calls
                    .single()
                    .body
                    .getValue("data")
                    .jsonObject
            assertEquals("Ana", data["full_name"]?.jsonPrimitive?.content)
            assertEquals("en", data["locale"]?.jsonPrimitive?.content)
            assertSignedOut()
        }

    @Test
    fun signUp_withATakenAddress_saysSoInsteadOfWaitingForACodeThatNeverComes() =
        runBlocking {
            answers["signup"] = HttpStatusCode.OK to USER
            assertEquals(AuthErrorCodes.SIGNUP_STALE_SESSION, errorCode(accounts.signUp(EMAIL, "pass1234", "Ana")))
        }

    @Test
    fun emailLocale_isEnglishOrElseSpanish() {
        assertEquals(listOf("en", "en", "es", "es", "es", "es"), listOf("en", "EN-us", "es-CO", "fr", "enm", "").map(::emailLocale))
    }

    private companion object {
        const val EMAIL = "ana@correo.com"
        const val USER = """{"id":"user-1","aud":"authenticated","email":"ana@correo.com","identities":[]}"""
        const val SESSION = """{"access_token":"access-1","refresh_token":"refresh-1","expires_in":3600,"token_type":"bearer","user":$USER}"""

        fun error(
            code: String,
            message: String,
        ) = """{"code":403,"error_code":"$code","msg":"$message"}"""
    }
}
