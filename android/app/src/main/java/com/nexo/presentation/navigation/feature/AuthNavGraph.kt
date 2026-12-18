package com.nexo.presentation.navigation.feature

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.nexo.data.repository.ReadingGoalRepository
import com.nexo.presentation.feature.auth.AuthScreen
import com.nexo.presentation.feature.auth.EmailCodeScreen
import com.nexo.presentation.feature.auth.ForgotScreen
import com.nexo.presentation.feature.auth.RegisterScreen
import com.nexo.presentation.navigation.NexoDestination
import com.nexo.presentation.navigation.ReadingGoalGate
import com.nexo.presentation.viewmodel.AuthViewModel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Feature NavGraph for auth: 4 routes (auth, auth/register, auth/forgot, auth/code).
 *
 * Receives the host-scoped [authViewModel] and the [readingGoalRepository] the
 * landing-route decision reads.
 * Never calls viewModel() inside composable — VM scoping stays host-owned.
 * Preserves NexoDestination strings and popUpTo(Auth){inclusive=true}
 * verbatim from the monolith.
 */
fun NavGraphBuilder.authGraph(
    navController: NavController,
    authViewModel: AuthViewModel,
    readingGoalRepository: ReadingGoalRepository,
) {
    @Composable
    fun onAuthenticated(): () -> Unit {
        val scope = rememberCoroutineScope()
        return { scope.launch { navigateAfterAuthentication(navController, readingGoalRepository, authViewModel) } }
    }

    val onCodeRequested: () -> Unit = { navController.navigate(NexoDestination.AuthCode.route) { launchSingleTop = true } }

    composable(
        route = NexoDestination.Auth.route,
        enterTransition = { fadeIn() },
        exitTransition = { if (staysInAuth()) ExitTransition.KeepUntilTransitionsFinished else fadeOut() },
        popEnterTransition = { if (staysInAuth()) EnterTransition.None else fadeIn() },
        popExitTransition = { fadeOut() },
    ) {
        AuthScreen(
            viewModel = authViewModel,
            onAuthenticated = onAuthenticated(),
            onContinueLocal = {
                authViewModel.continueLocally()
                // Decision D5: the anonymous/local session owns nothing, so it
                // never has a persisted goal and always runs the goal step.
                navController.navigate(NexoDestination.OnboardingGoal.route) {
                    popUpTo(NexoDestination.Auth.route) { inclusive = true }
                }
            },
            onNavigateToRegister = {
                authViewModel.clearError()
                navController.navigate(NexoDestination.AuthRegister.route) {
                    launchSingleTop = true
                }
            },
            onNavigateToForgot = {
                authViewModel.clearError()
                navController.navigate(NexoDestination.AuthForgot.route) {
                    launchSingleTop = true
                }
            },
            onCodeRequested = onCodeRequested,
        )
    }

    composable(
        route = NexoDestination.AuthRegister.route,
        enterTransition = { fadeIn() },
        exitTransition = { if (staysInAuth()) ExitTransition.KeepUntilTransitionsFinished else fadeOut() },
        popEnterTransition = { if (staysInAuth()) EnterTransition.None else fadeIn() },
        popExitTransition = { fadeOut() },
    ) {
        RegisterScreen(
            viewModel = authViewModel,
            onAuthenticated = onAuthenticated(),
            onNavigateBack = {
                authViewModel.clearError()
                navController.popBackStack()
            },
            onCodeRequested = onCodeRequested,
        )
    }

    composable(
        route = NexoDestination.AuthForgot.route,
        enterTransition = { fadeIn() },
        exitTransition = { if (staysInAuth()) ExitTransition.KeepUntilTransitionsFinished else fadeOut() },
        popEnterTransition = { if (staysInAuth()) EnterTransition.None else fadeIn() },
        popExitTransition = { fadeOut() },
    ) {
        ForgotScreen(
            viewModel = authViewModel,
            onAuthenticated = onAuthenticated(),
            onNavigateBack = {
                authViewModel.clearError()
                navController.popBackStack()
            },
            onCodeRequested = onCodeRequested,
        )
    }

    composable(
        route = NexoDestination.AuthCode.route,
        enterTransition = { fadeIn() },
        exitTransition = { fadeOut() },
        popExitTransition = { fadeOut() },
    ) {
        EmailCodeScreen(
            viewModel = authViewModel,
            onAuthenticated = onAuthenticated(),
            onClosed = { navController.popBackStack(NexoDestination.AuthCode.route, inclusive = true) },
        )
    }
}

private val authRoutes = setOf(NexoDestination.Auth.route, NexoDestination.AuthRegister.route, NexoDestination.AuthForgot.route, NexoDestination.AuthCode.route)

/**
 * The auth screens share their backdrop. Between them only the screen on top
 * fades, over the other one still opaque, so the backdrop holds steady.
 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.staysInAuth() = initialState.destination.route in authRoutes && targetState.destination.route in authRoutes

/**
 * Navigates a freshly authenticated account to its landing route: onboarding
 * when it has no goal yet, Home otherwise (REQ-daily-reading-goal-2).
 *
 * ## Why this waits instead of reading a value
 *
 * The account id is read from the session the auth flow just published, NOT from
 * [com.nexo.domain.session.ActiveUserProvider]. The provider is written by
 * `SessionSyncEffect`, which reacts to the same auth-state change as the
 * `onAuthenticated` callback; both are `LaunchedEffect`s and their order is not
 * guaranteed, so reading the provider here could resolve the *previous* account
 * and send a returning user through onboarding.
 *
 * Asking the ViewModel directly removes that race, but only if the answer is
 * actually present. The callback can fire one frame before the session lands in
 * `authViewModel.uiState`, and an absent session is indistinguishable from "this
 * account has no goal" — both would route to onboarding, which is the flash this
 * function exists to prevent. So it waits for the session to appear, and
 * navigates from the account it names.
 */
private suspend fun navigateAfterAuthentication(
    navController: NavController,
    readingGoalRepository: ReadingGoalRepository,
    authViewModel: AuthViewModel,
) {
    val userId =
        authViewModel.uiState
            .map { it.currentSession?.userId }
            .filterNotNull()
            .first()
    // T3: resolve across devices, not just the local cache. On a second device
    // the cache is empty and a local-only read would send a returning user
    // through onboarding. The gate answers `false` only when the remote
    // confirmed the account has no goal; an unresolved answer (`null`) means
    // offline-with-empty-cache, and there the local read is the best we have —
    // a genuinely new account still has no cache, so it correctly lands on the
    // goal step.
    val hasGoal = ReadingGoalGate.resolve(readingGoalRepository, userId) ?: false
    val destination = if (hasGoal) NexoDestination.Home.route else NexoDestination.OnboardingGoal.route
    navController.navigate(destination) {
        popUpTo(NexoDestination.Auth.route) { inclusive = true }
    }
}
