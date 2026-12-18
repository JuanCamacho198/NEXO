// Dynamic imports keep `lottie-web` and the unused splash JSON variant out of
// the initial `index.js` bundle: returning users never parse the intro JSON,
// and neither asset inflates the steady-state startup chunk.
// The light SVG build avoids `eval`, which the app CSP (no 'unsafe-eval') blocks.
import type { LottiePlayer } from 'lottie-web';
import type { SplashVariant } from '$lib/features/splash/launchSplash';

export async function loadSplashPlayer(): Promise<LottiePlayer> {
  const mod = await import('lottie-web/build/player/esm/lottie_light.min.js');
  return mod.default;
}

export async function loadSplashAnimationData(variant: SplashVariant): Promise<unknown> {
  if (variant === 'intro') {
    const mod = await import('$lib/features/splash/assets/nexo-splash-intro.json');
    return mod.default;
  }
  const mod = await import('$lib/features/splash/assets/nexo-splash-short.json');
  return mod.default;
}
