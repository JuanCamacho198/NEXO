/**
 * Response cache hints. Pure, no I/O.
 *
 * `cacheMaxAge` and `staleRevalidate` are top-level numeric fields (seconds) on
 * catalog/meta/stream envelopes. Invalid values are ignored as `null`; values
 * above the cap are clamped. `cacheMaxAge: 0` is valid and means "do not cache".
 */

export type CacheHints = {
  cacheMaxAge: number | null;
  staleRevalidate: number | null;
};

/** 24 hours. */
export const MAX_CACHE_HINT_SECONDS = 86400;

function readHint(value: unknown): number | null {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0) return null;
  return value > MAX_CACHE_HINT_SECONDS ? MAX_CACHE_HINT_SECONDS : value;
}

export function readCacheHints(raw: unknown): CacheHints {
  if (raw === null || typeof raw !== 'object' || Array.isArray(raw)) {
    return { cacheMaxAge: null, staleRevalidate: null };
  }
  const record = raw as Record<string, unknown>;
  const own = (key: string): unknown =>
    Object.prototype.hasOwnProperty.call(record, key) ? record[key] : undefined;
  return {
    cacheMaxAge: readHint(own('cacheMaxAge')),
    staleRevalidate: readHint(own('staleRevalidate')),
  };
}
