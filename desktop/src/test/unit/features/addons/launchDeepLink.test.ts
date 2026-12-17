import { describe, expect, it } from 'vitest';
import { createLaunchLinkGate, takeLaunchUrls } from '$lib/features/addons/launchDeepLink';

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

describe('createLaunchLinkGate', () => {
  it('delivers the cold-start link once when both the launch read and the event carry it', () => {
    const gate = createLaunchLinkGate(memoryStorage(), () => 0);
    expect(gate.fromLaunch([LINK])).toEqual([LINK]);
    expect(gate.fromOpenUrl([LINK])).toEqual([]);
  });

  it('also when the event comes before the launch read', () => {
    const gate = createLaunchLinkGate(memoryStorage(), () => 0);
    expect(gate.fromOpenUrl([LINK])).toEqual([LINK]);
    expect(gate.fromLaunch([LINK])).toEqual([]);
  });

  it('delivers every later click on the same link', () => {
    const gate = createLaunchLinkGate(memoryStorage(), () => 0);
    expect(gate.fromLaunch([LINK])).toEqual([LINK]);
    expect(gate.fromOpenUrl([LINK])).toEqual([]);
    expect(gate.fromOpenUrl([LINK])).toEqual([LINK]);
    expect(gate.fromOpenUrl([LINK])).toEqual([LINK]);
  });

  it('a click long after the launch is a new click even if no duplicate came', () => {
    let now = 0;
    const gate = createLaunchLinkGate(memoryStorage(), () => now);
    expect(gate.fromLaunch([LINK])).toEqual([LINK]);
    now = 60_000;
    expect(gate.fromOpenUrl([LINK])).toEqual([LINK]);
  });

  it('a webview reload does not deliver the launch link again', () => {
    const storage = memoryStorage();
    expect(createLaunchLinkGate(storage, () => 0).fromLaunch([LINK])).toEqual([LINK]);
    expect(createLaunchLinkGate(storage, () => 0).fromLaunch([LINK])).toEqual([]);
  });
});
