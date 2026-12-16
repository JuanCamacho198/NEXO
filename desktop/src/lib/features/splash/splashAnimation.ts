// The light SVG build: the full build evaluates expressions with `eval`, which
// the app CSP (no 'unsafe-eval') blocks.
import lottie from 'lottie-web/build/player/esm/lottie_light.min.js';
import type { LottiePlayer } from 'lottie-web';
import introData from '$lib/features/splash/assets/nexo-splash-intro.json';
import shortData from '$lib/features/splash/assets/nexo-splash-short.json';
import type { SplashVariant } from '$lib/features/splash/launchSplash';

export const splashPlayer: LottiePlayer = lottie;

export function splashAnimationData(variant: SplashVariant): unknown {
  return variant === 'intro' ? introData : shortData;
}
