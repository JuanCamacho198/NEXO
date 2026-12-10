/**
 * How far this device's clock is from the server's, read from the HTTP `Date`
 * header of the Supabase responses the app already receives.
 *
 * The offset drives the last-write-wins stamps (`correctedNowIso`): stamps stay client-side, so an
 * old offline edit never beats a fresher one, but they are shifted onto the server's timeline so a
 * wrong device clock cannot make a newer edit lose.
 */

/** The `Date` header has 1 s resolution plus network latency; two minutes clears both. */
export const CLOCK_WARN_THRESHOLD_MS = 2 * 60 * 1000;
export const MAX_SAMPLE_ROUND_TRIP_MS = 5000;
export const OFFSET_SAMPLE_COUNT = 5;
export const CLOCK_OFFSET_STORAGE_KEY = 'sync.clockOffsetSamples';

function loadSamples(): number[] {
  try {
    const parsed: unknown = JSON.parse(
      globalThis.localStorage?.getItem(CLOCK_OFFSET_STORAGE_KEY) ?? '[]',
    );
    if (!Array.isArray(parsed)) return [];
    return parsed
      .filter((n): n is number => typeof n === 'number' && Number.isFinite(n))
      .slice(-OFFSET_SAMPLE_COUNT);
  } catch {
    return [];
  }
}

function persistSamples(values: number[]): void {
  try {
    globalThis.localStorage?.setItem(CLOCK_OFFSET_STORAGE_KEY, JSON.stringify(values));
  } catch {
    // storage unavailable: the in-memory estimate still works for this session
  }
}

function median(values: number[]): number {
  const sorted = [...values].sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 === 1 ? sorted[mid] : Math.round((sorted[mid - 1] + sorted[mid]) / 2);
}

/** Recent device-minus-server samples, oldest first; restored from the last run. */
let samples = $state<number[]>(loadSamples());

/** Device minus server, in ms; positive when the device is ahead. Null until a response is seen. */
const offsetMs = $derived(samples.length === 0 ? null : median(samples));

export function parseHttpDate(value: string | null | undefined): number | null {
  if (!value) return null;
  const millis = Date.parse(value);
  return Number.isFinite(millis) ? millis : null;
}

/**
 * The server's `Date` was read somewhere between request start and response end, so the device
 * clock at that instant is taken as their midpoint. Slow round trips are too imprecise to use.
 */
export function recordServerDate(
  dateHeader: string | null | undefined,
  responseEnd: number = Date.now(),
  requestStart: number = responseEnd,
): void {
  const serverMillis = parseHttpDate(dateHeader);
  if (serverMillis === null) return;
  if (responseEnd - requestStart > MAX_SAMPLE_ROUND_TRIP_MS) return;
  const deviceMidpoint = requestStart + (responseEnd - requestStart) / 2;
  samples = [...samples, Math.round(deviceMidpoint - serverMillis)].slice(-OFFSET_SAMPLE_COUNT);
  persistSamples(samples);
}

export function clockOffsetMs(): number | null {
  return offsetMs;
}

export function isClockOff(offset: number | null): boolean {
  return offset !== null && Math.abs(offset) > CLOCK_WARN_THRESHOLD_MS;
}

/** Whole minutes the clock is off, for the warning text. */
export function clockOffsetMinutes(offset: number): number {
  return Math.round(Math.abs(offset) / 60_000);
}

/** A fetch for supabase-js `global.fetch` that feeds every response's `Date` header in. */
export function createClockTrackingFetch(base?: typeof fetch): typeof fetch {
  return async (input, init) => {
    const requestStart = Date.now();
    const response = await (base ?? fetch)(input, init);
    recordServerDate(response.headers.get('date'), Date.now(), requestStart);
    return response;
  };
}

/** What to add to the device clock to get server time; 0 while unknown. */
export function serverOffsetMs(): number {
  return offsetMs === null ? 0 : -offsetMs;
}

/** The one source of last-write-wins stamps: device time shifted onto the server's timeline. */
export function correctedNowMs(): number {
  return Date.now() + serverOffsetMs();
}

export function correctedNowIso(): string {
  return new Date(correctedNowMs()).toISOString();
}

/** Tests only. */
export function resetClockOffsetForTest(): void {
  samples = [];
  persistSamples([]);
}
