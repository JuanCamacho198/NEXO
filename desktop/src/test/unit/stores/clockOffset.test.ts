import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  CLOCK_WARN_THRESHOLD_MS,
  clockOffsetMinutes,
  clockOffsetMs,
  createClockTrackingFetch,
  isClockOff,
  parseHttpDate,
  recordServerDate,
  resetClockOffsetForTest,
} from '$lib/shared/stores/clockOffset.svelte';

const SERVER_DATE = 'Sat, 05 Dec 2026 14:26:44 GMT';
const SERVER_MS = Date.UTC(2026, 11, 5, 14, 26, 44);

describe('clock offset', () => {
  beforeEach(() => resetClockOffsetForTest());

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
});
