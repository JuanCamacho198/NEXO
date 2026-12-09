package com.nexo.presentation.screen

import androidx.annotation.RawRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition
import com.nexo.R
import com.nexo.data.session.SplashPreferences

/**
 * The launch animation: the full intro the first time NEXO opens on this install,
 * a short entrance of the name on every later launch. A tap jumps to the end.
 * It never hides the app before [isAppReady], and holds the finished logo until then.
 */
enum class LaunchSplashVariant(
    @RawRes val rawRes: Int,
) {
    INTRO(R.raw.nexo_splash_intro),
    SHORT(R.raw.nexo_splash_short),
}

internal fun launchSplashVariant(hasSeenIntro: Boolean): LaunchSplashVariant = if (hasSeenIntro) LaunchSplashVariant.SHORT else LaunchSplashVariant.INTRO

/** A composition that failed to load counts as finished, so a bad asset never blocks launch. */
internal fun isSplashAnimationDone(
    reachedEnd: Boolean,
    skipped: Boolean,
    loadFailed: Boolean,
): Boolean = reachedEnd || skipped || loadFailed

internal fun shouldDismissSplash(
    animationDone: Boolean,
    isAppReady: Boolean,
): Boolean = animationDone && isAppReady

private const val SPLASH_ASPECT_RATIO = 1100f / 560f
private const val SPLASH_FADE_OUT_MS = 250
private val SplashMaxWidth = 560.dp
private val SplashHorizontalPadding = 32.dp

@Composable
fun LaunchSplash(
    isAppReady: Boolean,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val prefs = remember { SplashPreferences(context) }
    val variant = remember { launchSplashVariant(prefs.hasSeenIntro()) }
    val compositionResult = rememberLottieComposition(LottieCompositionSpec.RawRes(variant.rawRes))
    val animation = animateLottieCompositionAsState(compositionResult.value)
    var skipped by remember { mutableStateOf(false) }

    val animationDone = isSplashAnimationDone(animation.isAtEnd, skipped, compositionResult.isFailure)
    LaunchedEffect(animationDone) {
        if (animationDone && variant == LaunchSplashVariant.INTRO) prefs.markIntroSeen()
    }

    val visible = !shouldDismissSplash(animationDone, isAppReady)
    val alpha = remember { Animatable(1f) }
    val currentOnFinished by rememberUpdatedState(onFinished)
    LaunchedEffect(visible) {
        if (visible) {
            alpha.snapTo(1f)
        } else {
            alpha.animateTo(0f, tween(SPLASH_FADE_OUT_MS))
            currentOnFinished()
        }
    }

    val appName = stringResource(R.string.app_name)
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .graphicsLayer { this.alpha = alpha.value }
                .background(colorResource(R.color.splash_background))
                .clickable(
                    enabled = visible,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { skipped = true }
                .semantics { contentDescription = appName },
        contentAlignment = Alignment.Center,
    ) {
        LottieAnimation(
            composition = compositionResult.value,
            progress = { if (skipped) 1f else animation.value },
            modifier =
                Modifier
                    .widthIn(max = SplashMaxWidth)
                    .fillMaxWidth()
                    .padding(horizontal = SplashHorizontalPadding)
                    .aspectRatio(SPLASH_ASPECT_RATIO),
        )
    }
}
