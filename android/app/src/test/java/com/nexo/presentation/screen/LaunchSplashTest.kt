package com.nexo.presentation.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchSplashTest {
    @Test
    fun launchSplashVariant_firstLaunch_playsFullIntro() {
        assertEquals(LaunchSplashVariant.INTRO, launchSplashVariant(hasSeenIntro = false))
    }

    @Test
    fun launchSplashVariant_afterIntroSeen_playsShortVersion() {
        assertEquals(LaunchSplashVariant.SHORT, launchSplashVariant(hasSeenIntro = true))
    }

    @Test
    fun isSplashAnimationDone_whilePlaying_isFalse() {
        assertFalse(isSplashAnimationDone(reachedEnd = false, skipped = false, loadFailed = false))
    }

    @Test
    fun isSplashAnimationDone_whenTapped_isTrue() {
        assertTrue(isSplashAnimationDone(reachedEnd = false, skipped = true, loadFailed = false))
    }

    @Test
    fun isSplashAnimationDone_whenAssetFailsToLoad_isTrue() {
        assertTrue(isSplashAnimationDone(reachedEnd = false, skipped = false, loadFailed = true))
    }

    @Test
    fun shouldDismissSplash_animationDoneButSessionStillRestoring_holdsLogo() {
        assertFalse(shouldDismissSplash(animationDone = true, isAppReady = false))
    }

    @Test
    fun shouldDismissSplash_appReadyButAnimationPlaying_waitsForAnimation() {
        assertFalse(shouldDismissSplash(animationDone = false, isAppReady = true))
    }

    @Test
    fun shouldDismissSplash_bothDone_dismisses() {
        assertTrue(shouldDismissSplash(animationDone = true, isAppReady = true))
    }
}
