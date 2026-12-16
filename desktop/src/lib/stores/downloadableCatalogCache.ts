/**
 * Last successful "available from other devices" listing, per account, so the
 * shelf can still show cloud books while the network is unreachable. Purely a
 * display cache: entries are re-filtered against the local library on restore
 * and replaced by the next successful listing.
 */
import type { AvailableDriveBook } from './downloadableCatalog.svelte';

const CACHE_VERSION = 1;

interface CachedListing {
  v: number;
  savedAt: number;
  books: AvailableDriveBook[];
}

export function cachedListingKey(userId: string): string {
  return `downloadableCatalog.lastListing.${userId}`;
}

function isAvailableDriveBook(value: unknown): value is AvailableDriveBook {
  if (value == null || typeof value !== 'object') return false;
  const book = value as Record<string, unknown>;
  return (
    typeof book.id === 'string' &&
    typeof book.ext === 'string' &&
    typeof book.remoteName === 'string' &&
    typeof book.displayTitle === 'string'
  );
}

export function saveCachedListing(userId: string | null, books: AvailableDriveBook[]): void {
  if (!userId || typeof localStorage === 'undefined') return;
  const entry: CachedListing = { v: CACHE_VERSION, savedAt: Date.now(), books };
  try {
    localStorage.setItem(cachedListingKey(userId), JSON.stringify(entry));
  } catch {
    // best-effort: without the cache the offline shelf is simply empty
  }
}

export function readCachedListing(userId: string | null): AvailableDriveBook[] | null {
  if (!userId || typeof localStorage === 'undefined') return null;
  try {
    const raw = localStorage.getItem(cachedListingKey(userId));
    if (!raw) return null;
    const entry = JSON.parse(raw) as Partial<CachedListing> | null;
    if (entry?.v !== CACHE_VERSION || !Array.isArray(entry.books)) return null;
    return entry.books.filter(isAvailableDriveBook);
  } catch {
    return null;
  }
}
