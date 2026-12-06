/**
 * How far this device's clock is from the server's, read from the HTTP `Date`
 * header of the Supabase responses the app already receives.
 *
 * Detection only: last-write-wins still compares device timestamps, so a clock
 * running ahead lets older edits win. Nothing here adjusts a timestamp.
 */

/** The `Date` header has 1 s resolution plus network latency; two minutes clears both. */
export const CLOCK_WARN_THRESHOLD_MS = 2 * 60 * 1000;

/** Device minus server, in ms; positive when the device is ahead. Null until a response is seen. */
let offsetMs = $state<number | null>(null);

export function parseHttpDate(value: string | null | undefined): number | null {
  if (!value) return null;
  const millis = Date.parse(value);
  return Number.isFinite(millis) ? millis : null;
}

export function recordServerDate(
  dateHeader: string | null | undefined,
  deviceNow: number = Date.now(),
): void {
  const serverMillis = parseHttpDate(dateHeader);
  if (serverMillis === null) return;
  offsetMs = deviceNow - serverMillis;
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
    const response = await (base ?? fetch)(input, init);
    recordServerDate(response.headers.get('date'));
    return response;
  };
}

/** Tests only. */
export function resetClockOffsetForTest(): void {
  offsetMs = null;
}
