import { describe, expect, it } from 'vitest';
import {
  INTRO_SEEN_KEY,
  chooseVariant,
  isAnimationDone,
  isSkipKey,
  isWaitingOnApp,
  markIntroSeen,
  prefersReducedMotion,
  readIntroSeen,
  shouldDismiss,
} from '$lib/features/splash/launchSplash';

function memoryStorage(initial: Record<string, string> = {}): Pick<Storage, 'getItem' | 'setItem'> {
  const map = new Map(Object.entries(initial));
  return {
    getItem: (key: string): string | null => map.get(key) ?? null,
    setItem: (key: string, value: string): void => {
      map.set(key, value);
    },
  };
}

const throwingStorage: Pick<Storage, 'getItem' | 'setItem'> = {
  getItem: (): string | null => {
    throw new Error('blocked');
  },
  setItem: (): void => {
    throw new Error('quota');
  },
};

describe('launch splash variant', () => {
  it('plays the intro on the first launch and the short cut afterwards', () => {
    const storage = memoryStorage();
    expect(chooseVariant(readIntroSeen(storage))).toBe('intro');
    markIntroSeen(storage);
    expect(storage.getItem(INTRO_SEEN_KEY)).toBe('1');
    expect(chooseVariant(readIntroSeen(storage))).toBe('short');
  });

  it('treats unreadable or missing storage as a first launch', () => {
    expect(readIntroSeen(throwingStorage)).toBe(false);
    expect(readIntroSeen(undefined)).toBe(false);
    expect(readIntroSeen(memoryStorage({ [INTRO_SEEN_KEY]: 'yes' }))).toBe(false);
  });

  it('never throws when storage refuses the write', () => {
    expect(() => markIntroSeen(throwingStorage)).not.toThrow();
    expect(() => markIntroSeen(undefined)).not.toThrow();
  });
});

describe('launch splash timing', () => {
  it('is done only on the last frame', () => {
    expect(isAnimationDone(0, 162)).toBe(false);
    expect(isAnimationDone(160.9, 162)).toBe(false);
    expect(isAnimationDone(161, 162)).toBe(true);
    expect(isAnimationDone(0, 0)).toBe(true);
  });

  it('dismisses only when the animation is done and the app is ready', () => {
    expect(shouldDismiss({ animationDone: false, appReady: false })).toBe(false);
    expect(shouldDismiss({ animationDone: true, appReady: false })).toBe(false);
    expect(shouldDismiss({ animationDone: false, appReady: true })).toBe(false);
    expect(shouldDismiss({ animationDone: true, appReady: true })).toBe(true);
  });

  it('skips on Enter, Space and Escape only', () => {
    for (const key of ['Enter', ' ', 'Escape']) expect(isSkipKey(key)).toBe(true);
    for (const key of ['a', 'Tab', 'ArrowDown']) expect(isSkipKey(key)).toBe(false);
  });

  it('reads the reduced-motion preference defensively', () => {
    const media = (matches: boolean): Pick<Window, 'matchMedia'> => ({
      matchMedia: (() => ({ matches })) as unknown as Window['matchMedia'],
    });
    expect(prefersReducedMotion(media(true))).toBe(true);
    expect(prefersReducedMotion(media(false))).toBe(false);
    expect(prefersReducedMotion(undefined)).toBe(false);
  });
});

describe('isWaitingOnApp', () => {
  it('is true only once the animation ended while the app is not ready', () => {
    expect(isWaitingOnApp({ animationDone: true, appReady: false })).toBe(true);
    expect(isWaitingOnApp({ animationDone: false, appReady: false })).toBe(false);
    expect(isWaitingOnApp({ animationDone: true, appReady: true })).toBe(false);
  });
});
