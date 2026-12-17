import { describe, expect, it } from 'vitest';
import { takeLaunchUrls } from '$lib/features/addons/launchDeepLink';

function memoryStorage(): Pick<Storage, 'getItem' | 'setItem'> {
  const map = new Map<string, string>();
  return {
    getItem: (key) => map.get(key) ?? null,
    setItem: (key, value) => void map.set(key, value),
  };
}

const LINK = 'nexo://install?url=https%3A%2F%2Fexample.com%2Fmanifest.json';

describe('takeLaunchUrls', () => {
  it('hands over the link the app was started with once per window session', () => {
    const storage = memoryStorage();
    expect(takeLaunchUrls([LINK], storage)).toEqual([LINK]);
    // The same launch link read again (a second source, or a webview reload).
    expect(takeLaunchUrls([LINK], storage)).toEqual([]);
  });

  it('hands over nothing when the app was not started from a link', () => {
    expect(takeLaunchUrls(null, memoryStorage())).toEqual([]);
    expect(takeLaunchUrls([], memoryStorage())).toEqual([]);
  });

  it('still works without storage', () => {
    expect(takeLaunchUrls([LINK], undefined)).toEqual([LINK]);
  });
});
