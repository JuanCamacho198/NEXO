export type SplashVariant = 'intro' | 'short';

export const INTRO_SEEN_KEY = 'nexo.splash.introSeen';
export const SPLASH_FADE_MS = 250;
export const SPLASH_STATUS_DELAY_MS = 1500;

const SKIP_KEYS = new Set(['Enter', ' ', 'Spacebar', 'Escape']);

type ReadableStorage = Pick<Storage, 'getItem'>;
type WritableStorage = Pick<Storage, 'setItem'>;

function defaultStorage(): Storage | undefined {
  try {
    return globalThis.localStorage ?? undefined;
  } catch {
    return undefined;
  }
}

export function readIntroSeen(storage: ReadableStorage | undefined = defaultStorage()): boolean {
  try {
    return storage?.getItem(INTRO_SEEN_KEY) === '1';
  } catch {
    return false;
  }
}

export function markIntroSeen(storage: WritableStorage | undefined = defaultStorage()): void {
  try {
    storage?.setItem(INTRO_SEEN_KEY, '1');
  } catch {
    // Storage full or blocked: the intro simply plays again next launch.
  }
}

export function chooseVariant(introSeen: boolean): SplashVariant {
  return introSeen ? 'short' : 'intro';
}

export function isAnimationDone(currentFrame: number, totalFrames: number): boolean {
  return totalFrames <= 0 || currentFrame >= totalFrames - 1;
}

export function shouldDismiss(state: { animationDone: boolean; appReady: boolean }): boolean {
  return state.animationDone && state.appReady;
}

export function isWaitingOnApp(state: { animationDone: boolean; appReady: boolean }): boolean {
  return state.animationDone && !state.appReady;
}

export function isSkipKey(key: string): boolean {
  return SKIP_KEYS.has(key);
}

export function prefersReducedMotion(
  win: Pick<Window, 'matchMedia'> | undefined = globalThis.window,
): boolean {
  try {
    return win?.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;
  } catch {
    return false;
  }
}
