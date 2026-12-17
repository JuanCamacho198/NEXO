/**
 * Desktop-local addon response cache with per-response cache hints and
 * stale-while-revalidate. Mirrors the protocol defaults (catalog 5 min, meta
 * 30 min, stream 10 min) and Android's hint semantics:
 *
 * - `cacheMaxAge` (seconds, clamped by the protocol): overrides the default
 *   TTL; `0` stores nothing and drops any earlier entry for the key.
 * - `staleRevalidate` (seconds, clamped): extends an expired entry into a
 *   stale window; a stale hit is served immediately while one background
 *   refresh per key runs. A failed refresh keeps the stale entry until the
 *   window ends; past the window the read is a miss.
 */
import { MAX_CACHE_HINT_SECONDS, readCacheHints } from '@nexo/addon-protocol';
export interface CachedAddonResponse {
  status: number;
  body: unknown;
}
export type AddonResponseLookup<T> = { state: 'fresh' | 'stale'; value: T } | null;
/** Protocol default TTLs in milliseconds, per resource. */
export const ADDON_RESPONSE_DEFAULT_TTL_MS = {
  catalog: 300_000,
  meta: 1_800_000,
  stream: 600_000,
} as const;
export const DEFAULT_ADDON_RESPONSE_TTL_MS = ADDON_RESPONSE_DEFAULT_TTL_MS.catalog;
const DEFAULT_MAX_ENTRIES = 500;
interface CacheEntry<T> {
  value: T;
  expiresAt: number;
  staleUntil: number;
}
/**
 * Routed URLs carry the resource as a path segment (`/catalog/`, `/meta/`,
 * `/stream/`). Tier-B template URLs have no marker and fall back to the
 * catalog default; an explicit hint always overrides this.
 */
export function defaultAddonResponseTtlMs(url: string): number {
  try {
    const segments = new URL(url).pathname.split('/').filter((segment) => segment.length > 0);
    for (let index = segments.length - 1; index >= 0; index -= 1) {
      const segment = segments[index];
      if (segment === 'meta') return ADDON_RESPONSE_DEFAULT_TTL_MS.meta;
      if (segment === 'stream') return ADDON_RESPONSE_DEFAULT_TTL_MS.stream;
      if (segment === 'catalog') return ADDON_RESPONSE_DEFAULT_TTL_MS.catalog;
    }
  } catch {
    // Unparseable URL: use the catalog default.
  }
  return DEFAULT_ADDON_RESPONSE_TTL_MS;
}
export interface AddonCachePolicy {
  ttlMs: number;
  staleWindowMs: number;
}
function secondsToMs(seconds: number): number {
  return seconds > 0 ? seconds * 1000 : 0;
}
/** Top-level response hints → effective TTL + stale window in milliseconds. */
export function cachePolicyForBody(raw: unknown, defaultTtlMs: number): AddonCachePolicy {
  const hints = readCacheHints(raw);
  const maxAge =
    hints.cacheMaxAge === null ? null : Math.min(hints.cacheMaxAge, MAX_CACHE_HINT_SECONDS);
  const stale =
    hints.staleRevalidate === null ? null : Math.min(hints.staleRevalidate, MAX_CACHE_HINT_SECONDS);
  return {
    ttlMs: maxAge === null ? defaultTtlMs : secondsToMs(maxAge),
    staleWindowMs: stale === null ? 0 : secondsToMs(stale),
  };
}
export class AddonResponseCache<T> {
  private readonly now: () => number;
  private readonly maxEntries: number;
  private readonly entries = new Map<string, CacheEntry<T>>();
  constructor(options: { now?: () => number; maxEntries?: number } = {}) {
    this.now = options.now ?? Date.now;
    this.maxEntries = Math.max(1, Math.trunc(options.maxEntries ?? DEFAULT_MAX_ENTRIES));
  }
  lookup(key: string): AddonResponseLookup<T> {
    const entry = this.entries.get(key);
    if (entry === undefined) return null;
    const current = this.now();
    if (entry.expiresAt > current) {
      this.entries.delete(key);
      this.entries.set(key, entry);
      return { state: 'fresh', value: entry.value };
    }
    if (entry.staleUntil > current) return { state: 'stale', value: entry.value };
    this.entries.delete(key);
    return null;
  }
  /** A non-positive ttl stores nothing and drops any stale value for the key. */
  set(key: string, value: T, ttlMs: number, staleWindowMs = 0): void {
    this.entries.delete(key);
    if (!(ttlMs > 0)) return;
    if (this.entries.size >= this.maxEntries) {
      this.purgeExpired();
      while (this.entries.size >= this.maxEntries) {
        const oldest = this.entries.keys().next();
        if (oldest.done === true) break;
        this.entries.delete(oldest.value);
      }
    }
    const current = this.now();
    const expiresAt = current + ttlMs;
    const windowMs = Math.max(0, staleWindowMs);
    const staleUntil =
      windowMs > Number.MAX_SAFE_INTEGER - expiresAt
        ? Number.MAX_SAFE_INTEGER
        : expiresAt + windowMs;
    this.entries.set(key, { value, expiresAt, staleUntil });
  }
  delete(key: string): void {
    this.entries.delete(key);
  }
  clear(): void {
    this.entries.clear();
  }
  size(): number {
    return this.entries.size;
  }
  private purgeExpired(): void {
    const current = this.now();
    for (const [key, entry] of this.entries) {
      if (entry.staleUntil <= current) this.entries.delete(key);
    }
  }
}
