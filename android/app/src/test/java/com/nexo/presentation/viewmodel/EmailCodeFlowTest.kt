package com.nexo.presentation.viewmodel

import androidx.lifecycle.SavedStateHandle
import com.nexo.data.remote.sync.SyncOrchestrator
import com.nexo.domain.auth.AuthFailureKind
import com.nexo.domain.auth.EmailCodePurpose
import com.nexo.domain.error.AppError
import com.nexo.domain.error.AuthErrorCodes
import com.nexo.domain.error.EmailSentRecently
import com.nexo.domain.error.ErrorCategory
import com.nexo.domain.model.AuthSession
import com.nexo.domain.repository.AuthRepository
import com.nexo.domain.repository.EmailCodeAuth
import com.nexo.testutil.FakeStringResolver
import com.nexo.testutil.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Navigation opens the app on any non-null `currentSession`, so these tests watch exactly that. */
@OptIn(ExperimentalCoroutinesApi::class)
class EmailCodeFlowTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val session = AuthSession(userId = "ana", email = EMAIL)
    private val codes = FakeCodes(session)
    private val repository =
        mockk<AuthRepository> {
            coEvery { getCurrentSession() } returns Result.success(null)
            coEvery { signUp(any(), any(), any()) } returns failure(AuthErrorCodes.SIGNUP_CONFIRMATION_PENDING)
            coEvery { signIn(any(), any()) } returns failure(AuthErrorCodes.EMAIL_NOT_CONFIRMED)
            coEvery { resetPassword(any()) } returns Result.success(Unit)
        }

    private fun viewModel(saved: SavedStateHandle = SavedStateHandle()) =
        AuthViewModel(
            authRepository = repository,
            syncOrchestrator = mockk<SyncOrchestrator>(relaxed = true),
            isAuthConfigured = true,
            hasAuthWiringIssue = false,
            stringResolver = FakeStringResolver(fallback = "copy"),
            emailCodeAuth = codes,
            savedState = saved,
        )

    @Test
    fun signUp_waitsForTheCode_thenSignsInKeepingTheTypedPassword() =
        runTest {
            val viewModel = viewModel()
            viewModel.signUp(EMAIL, "second-pass1", "Ana")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertNull(state.currentSession)
            assertNull(state.errorMessage)
            assertFalse(state.isLoading)
            assertEquals(EmailCodePurpose.SIGN_UP, state.emailCode?.purpose)

            viewModel.emailCodes.confirm("123456")
            advanceUntilIdle()

            assertEquals(session, viewModel.uiState.value.currentSession)
            assertNull(viewModel.uiState.value.emailCode)
            assertEquals(listOf("second-pass1"), codes.signUpPasswords)
        }

    @Test
    fun signInWithAnUnconfirmedAddress_sendsACodeAndDoesNotTouchThePassword() =
        runTest {
            val viewModel = viewModel()
            viewModel.signIn(EMAIL, "pass1234")
            advanceUntilIdle()

            assertEquals(
                EmailCodePurpose.UNCONFIRMED_SIGN_IN,
                viewModel.uiState.value.emailCode
                    ?.purpose,
            )
            assertEquals(1, codes.resends)
            assertNull(viewModel.uiState.value.currentSession)

            viewModel.emailCodes.confirm("123456")
            advanceUntilIdle()
            assertEquals(listOf<String?>(null), codes.signUpPasswords)
        }

    @Test
    fun signInWithAnUnconfirmedAddress_opensTheScreenWithTheReason_whenTheEmailFails() =
        runTest {
            codes.resendResult = failure(AuthErrorCodes.EMAIL_NOT_SENT)
            val viewModel = viewModel()
            viewModel.signIn(EMAIL, "pass1234")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals("copy", state.errorMessage)
            assertEquals(0, state.emailCode?.resendInSeconds(System.currentTimeMillis()))
        }

    @Test
    fun recovery_isNotSignedIn_untilTheNewPasswordIsSaved() =
        runTest {
            val viewModel = viewModel()
            viewModel.resetPassword(EMAIL)
            advanceUntilIdle()
            viewModel.emailCodes.confirm("123456")
            advanceUntilIdle()

            assertEquals(
                true,
                viewModel.uiState.value.emailCode
                    ?.choosingPassword,
            )
            assertNull(viewModel.uiState.value.currentSession)

            codes.finishResult = failure(AuthErrorCodes.SAME_PASSWORD)
            viewModel.emailCodes.savePassword("old-pass1")
            advanceUntilIdle()
            assertEquals(
                true,
                viewModel.uiState.value.emailCode
                    ?.choosingPassword,
            )
            assertNull(viewModel.uiState.value.currentSession)

            codes.finishResult = Result.success(session)
            viewModel.emailCodes.savePassword("new-pass1")
            advanceUntilIdle()
            assertEquals(session, viewModel.uiState.value.currentSession)
            assertNull(viewModel.uiState.value.emailCode)
        }

    @Test
    fun leavingHalfwayThroughARecovery_dropsIt() =
        runTest {
            val viewModel = viewModel()
            viewModel.resetPassword(EMAIL)
            advanceUntilIdle()
            viewModel.emailCodes.confirm("123456")
            advanceUntilIdle()
            viewModel.emailCodes.leave()
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.emailCode)
            assertNull(viewModel.uiState.value.currentSession)
            assertFalse(codes.recoveryOpen)
        }

    @Test
    fun leavingWhileTheNewPasswordIsBeingSaved_doesNotSignInLater() =
        runTest {
            val viewModel = viewModel()
            viewModel.resetPassword(EMAIL)
            advanceUntilIdle()
            viewModel.emailCodes.confirm("123456")
            advanceUntilIdle()
            val answer = CompletableDeferred<Unit>()
            codes.finishGate = answer
            viewModel.emailCodes.savePassword("new-pass1")
            viewModel.emailCodes.leave()
            answer.complete(Unit)
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.currentSession)
            assertFalse(viewModel.uiState.value.isLoading)
        }

    @Test
    fun processDeath_keepsWaitingForTheCode_butForgetsAVerifiedRecovery() =
        runTest {
            val saved = SavedStateHandle()
            val viewModel = viewModel(saved)
            viewModel.resetPassword(EMAIL)
            advanceUntilIdle()
            assertEquals(viewModel.uiState.value.emailCode, viewModel(saved).uiState.value.emailCode)

            viewModel.emailCodes.confirm("123456")
            advanceUntilIdle()
            val restored = viewModel(saved)
            advanceUntilIdle()
            assertNull(restored.uiState.value.emailCode)
            assertNull(restored.uiState.value.currentSession)
        }

    @Test
    fun wrongCode_isCountedSoTheScreenReacts_andOtherErrorsAreNot() =
        runTest {
            val viewModel = viewModel()
            viewModel.resetPassword(EMAIL)
            advanceUntilIdle()

            codes.codeResult = failure(AuthErrorCodes.OTP_EXPIRED)
            repeat(2) {
                viewModel.emailCodes.confirm("000000")
                advanceUntilIdle()
            }
            assertEquals(
                2,
                viewModel.uiState.value.emailCode
                    ?.wrongCodes,
            )
            assertEquals(AuthFailureKind.WRONG_CODE, viewModel.uiState.value.failureKind)

            for (code in listOf(AuthErrorCodes.NETWORK, AuthErrorCodes.RATE_LIMIT)) {
                codes.codeResult = failure(code)
                viewModel.emailCodes.confirm("123456")
                advanceUntilIdle()
                assertEquals(
                    2,
                    viewModel.uiState.value.emailCode
                        ?.wrongCodes,
                )
                assertEquals(AuthFailureKind.UNKNOWN, viewModel.uiState.value.failureKind)
                assertNotNull(viewModel.uiState.value.errorMessage)
            }
        }

    @Test
    fun aRecoveryThatRanOutOfTime_goesBackToAskingForACode() =
        runTest {
            val viewModel = viewModel()
            viewModel.resetPassword(EMAIL)
            advanceUntilIdle()
            viewModel.emailCodes.confirm("123456")
            advanceUntilIdle()
            codes.finishResult = failure(AuthErrorCodes.OTP_EXPIRED)
            viewModel.emailCodes.savePassword("new-pass1")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(false, state.emailCode?.choosingPassword)
            assertEquals(0, state.emailCode?.resendInSeconds(System.currentTimeMillis()))
            assertNotNull(state.errorMessage)
        }

    @Test
    fun anEmailSentMomentsAgo_countsAsSent_withTheServersWait() =
        runTest {
            coEvery { repository.signUp(any(), any(), any()) } returns Result.failure(EmailSentRecently(42))
            val viewModel = viewModel()
            viewModel.signUp(EMAIL, "pass1234", "Ana")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertNull(state.errorMessage)
            assertTrue(state.emailCode!!.resendInSeconds(System.currentTimeMillis()) in 40..42)
        }

    private class FakeCodes(
        private val session: AuthSession,
    ) : EmailCodeAuth {
        var resendResult: Result<Unit> = Result.success(Unit)
        var codeResult: Result<Unit> = Result.success(Unit)
        var finishResult: Result<AuthSession> = Result.success(session)
        var finishGate: CompletableDeferred<Unit>? = null
        var resends = 0
        var recoveryOpen = false
        val signUpPasswords = mutableListOf<String?>()

        override suspend fun resendSignUpCode(email: String) = resendResult.also { resends++ }

        override suspend fun confirmSignUp(
            email: String,
            code: String,
            password: String?,
        ): Result<AuthSession> {
            signUpPasswords += password
            return codeResult.map { session }
        }

        override suspend fun verifyRecoveryCode(
            email: String,
            code: String,
        ) = codeResult.onSuccess { recoveryOpen = true }

        override suspend fun finishRecovery(newPassword: String): Result<AuthSession> {
            finishGate?.await()
            return finishResult
        }

        override fun abandonRecovery() {
            recoveryOpen = false
        }
    }

    private companion object {
        const val EMAIL = "ana@correo.com"

        fun <T> failure(code: String): Result<T> = Result.failure(AppError(ErrorCategory.AUTH, code, code, "test"))
    }
}
