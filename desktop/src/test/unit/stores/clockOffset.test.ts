import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  CLOCK_WARN_THRESHOLD_MS,
  clockOffsetMinutes,
  clockOffsetMs,
  correctedNowIso,
  correctedNowMs,
  serverOffsetMs,
  CLOCK_OFFSET_STORAGE_KEY,
  createClockTrackingFetch,
  isClockOff,
  parseHttpDate,
  recordServerDate,
  resetClockOffsetForTest,
} from '$lib/shared/stores/clockOffset.svelte';

const SERVER_DATE = 'Sat, 05 Dec 2026 14:26:44 GMT';
const SERVER_MS = Date.UTC(2026, 11, 5, 14, 26, 44);

describe('clock offset', () => {
  beforeEach(() => {
    const store = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (key: string) => store.get(key) ?? null,
      setItem: (key: string, value: string) => void store.set(key, value),
    });
    resetClockOffsetForTest();
  });

  afterEach(() => vi.unstubAllGlobals());

  it('parses the HTTP Date header and rejects junk', () => {
    expect(parseHttpDate(SERVER_DATE)).toBe(SERVER_MS);
    expect(parseHttpDate('not a date')).toBeNull();
    expect(parseHttpDate(null)).toBeNull();
  });

  it('is unknown until a response carries a Date header', () => {
    expect(clockOffsetMs()).toBeNull();
    recordServerDate(null);
    recordServerDate('garbage');
    expect(clockOffsetMs()).toBeNull();
  });

  it('is device minus server: positive when the device runs ahead', () => {
    recordServerDate(SERVER_DATE, SERVER_MS + 5 * 60_000);
    expect(clockOffsetMs()).toBe(5 * 60_000);

    resetClockOffsetForTest();
    recordServerDate(SERVER_DATE, SERVER_MS - 3 * 60_000);
    expect(clockOffsetMs()).toBe(-3 * 60_000);
  });

  it('warns only beyond two minutes either way, and never when unknown', () => {
    expect(isClockOff(null)).toBe(false);
    expect(isClockOff(CLOCK_WARN_THRESHOLD_MS)).toBe(false);
    expect(isClockOff(-CLOCK_WARN_THRESHOLD_MS)).toBe(false);
    expect(isClockOff(CLOCK_WARN_THRESHOLD_MS + 1)).toBe(true);
    expect(isClockOff(-(CLOCK_WARN_THRESHOLD_MS + 1))).toBe(true);
  });

  it('reports whole minutes regardless of direction', () => {
    expect(clockOffsetMinutes(5 * 60_000 + 20_000)).toBe(5);
    expect(clockOffsetMinutes(-7 * 60_000)).toBe(7);
  });

  it('the fetch hook records the Date header and returns the response untouched', async () => {
    const response = new Response('ok', { headers: { date: SERVER_DATE } });
    const base = vi.fn().mockResolvedValue(response);
    const tracked = createClockTrackingFetch(base);

    const result = await tracked('https://example.test/rest/v1/x', { method: 'GET' });

    expect(result).toBe(response);
    expect(base).toHaveBeenCalledWith('https://example.test/rest/v1/x', { method: 'GET' });
    expect(clockOffsetMs()).not.toBeNull();
  });

  it('a response without a Date header leaves the offset unknown', async () => {
    const tracked = createClockTrackingFetch(vi.fn().mockResolvedValue(new Response('ok')));
    await tracked('https://example.test');
    expect(clockOffsetMs()).toBeNull();
  });

  it('uses the midpoint of the round trip as the device time of the server reading', () => {
    recordServerDate(SERVER_DATE, SERVER_MS + 600, SERVER_MS - 400);
    expect(clockOffsetMs()).toBe(100);
    expect(serverOffsetMs()).toBe(-100);
  });

  it('ignores samples whose round trip exceeds five seconds', () => {
    recordServerDate(SERVER_DATE, SERVER_MS + 6000, SERVER_MS);
    expect(clockOffsetMs()).toBeNull();
  });

  it('smooths with the median of the last five samples', () => {
    for (const skew of [1000, 1000, 1000, 90_000, 1000])
      recordServerDate(SERVER_DATE, SERVER_MS + skew);
    expect(clockOffsetMs()).toBe(1000);
    for (const skew of [2000, 2000, 2000]) recordServerDate(SERVER_DATE, SERVER_MS + skew);
    expect(clockOffsetMs()).toBe(2000);
  });

  it('keeps the last estimate across a restart', async () => {
    recordServerDate(SERVER_DATE, SERVER_MS - 5 * 60_000);
    expect(localStorage.getItem(CLOCK_OFFSET_STORAGE_KEY)).not.toBeNull();
    vi.resetModules();
    const fresh = await import('$lib/shared/stores/clockOffset.svelte');
    expect(fresh.clockOffsetMs()).toBe(-5 * 60_000);
    expect(fresh.serverOffsetMs()).toBe(5 * 60_000);
  });

  it('stamps with device time plus the server offset', () => {
    vi.useFakeTimers();
    try {
      vi.setSystemTime(SERVER_MS - 5 * 60_000);
      recordServerDate(SERVER_DATE, SERVER_MS - 5 * 60_000);
      expect(correctedNowMs()).toBe(SERVER_MS);
      expect(correctedNowIso()).toBe(new Date(SERVER_MS).toISOString());
    } finally {
      vi.useRealTimers();
    }
  });

  it('a device 5 minutes behind that edits after another device still wins', () => {
    vi.useFakeTimers();
    try {
      const otherDeviceStamp = SERVER_MS;
      vi.setSystemTime(SERVER_MS + 60_000 - 5 * 60_000);
      recordServerDate(SERVER_DATE, SERVER_MS - 5 * 60_000);
      const behindUncorrected = new Date(Date.now()).toISOString();
      expect(Date.parse(behindUncorrected)).toBeLessThan(otherDeviceStamp);
      expect(Date.parse(correctedNowIso())).toBeGreaterThan(otherDeviceStamp);
    } finally {
      vi.useRealTimers();
    }
  });
});
