/**
 * Manifest refresh policy helpers: TTL, bounded concurrency and error codes.
 * Pure functions so the registry and its tests share one definition.
 */
export const MANIFEST_REFRESH_TTL_MS = 24 * 60 * 60 * 1000;
export const MANIFEST_REFRESH_CONCURRENCY = 3;
export const ADDON_REFRESH_ERROR_TIMEOUT = 'TIMEOUT';
export const ADDON_REFRESH_ERROR_NETWORK = 'NETWORK';
export const ADDON_REFRESH_ERROR_MANIFEST_ID_CHANGED = 'MANIFEST_ID_CHANGED';
export interface AddonRefreshSummary {
  /** Installed rows examined (after an optional `addonId` filter). */
  total: number;
  /** Rows due for a check (or all rows when forced). */
  attempted: number;
  /** 2xx with a valid, changed manifest persisted. */
  updated: number;
  /** 304 or a 2xx whose manifest did not change. */
  notModified: number;
  /** Timeout, network, HTTP status, invalid or mismatched-id manifest. */
  failed: number;
  /** Rows skipped because their last check is still inside the TTL. */
  skipped: number;
}
export interface AddonRefreshOptions {
  /** Ignore the manifest TTL and check every selected addon. */
  force?: boolean;
  /** Restrict the refresh to one addon (used by per-row retry). */
  addonId?: string;
}
export function isManifestRefreshDue(
  checkedAt: number | null | undefined,
  now: number,
  force: boolean,
): boolean {
  if (force) return true;
  const checked = checkedAt ?? 0;
  return checked <= 0 || now - checked >= MANIFEST_REFRESH_TTL_MS;
}
export async function runWithConcurrency<T, R>(
  items: readonly T[],
  limit: number,
  worker: (item: T, index: number) => Promise<R>,
): Promise<R[]> {
  const results = new Array<R>(items.length);
  if (items.length === 0) return results;
  const workerCount = Math.min(Math.max(1, Math.floor(limit)), items.length);
  let cursor = 0;
  const runners = Array.from({ length: workerCount }, async () => {
    for (;;) {
      const index = cursor;
      cursor += 1;
      if (index >= items.length) return;
      results[index] = await worker(items[index] as T, index);
    }
  });
  await Promise.all(runners);
  return results;
}
/** Stable local error code for a failed manifest refresh. */
export function refreshErrorCode(error: unknown): string {
  if (typeof error === 'object' && error !== null && 'code' in error) {
    const code = (error as { code?: unknown }).code;
    if (typeof code === 'string' && code.length > 0) return code;
  }
  const name =
    typeof error === 'object' && error !== null && 'name' in error
      ? String((error as { name?: unknown }).name)
      : '';
  if (name === 'TimeoutError' || name === 'AbortError') return ADDON_REFRESH_ERROR_TIMEOUT;
  return ADDON_REFRESH_ERROR_NETWORK;
}
