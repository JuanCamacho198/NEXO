import { canonicalBookName } from '$lib/shared/protocol/DriveCatalogContract';
import type { SupabaseUserBookRow } from '$lib/shared/sync/SupabaseBookCatalogSync';
import type { AvailableDriveBook } from './downloadableCatalog.svelte';

const TECHNICAL_TITLE_SUFFIX_PATTERNS: readonly RegExp[] = [
  // Trailing UUID from readable Drive names (e.g. `Title – <uuid>`, `Title -- <uuid> (1)`, `Title_<uuid>`).
  /\s*[-–—_]+\s*[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(?:\s*\(\d+\))?$/i,
  // Trailing torrent hash from readable Drive names (e.g. `Title – torrentdac59051...`).
  /\s*[-–—_]+\s*torrent[:_-]?[0-9a-f]{12,}(?:\s*\(\d+\))?$/i,
];

/**
 * Strips trailing technical Drive/torrent identifiers (UUIDs, torrent hashes)
 * from a cloud book title while preserving normal titles and bare-UUID fallbacks.
 */
export function sanitizeCloudBookTitle(rawTitle: string): string {
  const trimmed = rawTitle.trim();
  if (!trimmed) return '';
  let cleaned = trimmed;
  for (const pattern of TECHNICAL_TITLE_SUFFIX_PATTERNS) {
    cleaned = cleaned.replace(pattern, '').trim();
  }
  return cleaned.length > 0 ? cleaned : trimmed;
}

/**
 * Cloud books known to the account catalog but absent from this device, for a
 * reader who has not connected Drive yet. The `remoteName` is a best guess: the
 * real Drive name is resolved by re-listing Drive once it is connected.
 */
export function listCatalogOnlyBooks(
  rows: readonly SupabaseUserBookRow[],
  localIds: ReadonlySet<string>,
): AvailableDriveBook[] {
  const seen = new Set<string>();
  const books: AvailableDriveBook[] = [];
  for (const row of rows) {
    if (row.deletedAt || row.lifecycle === 'deleted' || row.lifecycle === 'unavailable') continue;
    if (localIds.has(row.id) || seen.has(row.id)) continue;
    seen.add(row.id);
    const ext = row.format.toLowerCase();
    const rawTitle = row.title.trim().length > 0 ? row.title : row.id;
    books.push({
      id: row.id,
      ext,
      remoteName: row.remoteName ?? canonicalBookName(row.id, ext),
      displayTitle: sanitizeCloudBookTitle(rawTitle),
      author: row.author,
      coverUrl: row.coverUrl,
      ...(row.description ? { description: row.description } : {}),
      ...(row.totalPages != null && row.totalPages > 0 ? { totalPages: row.totalPages } : {}),
      ...(row.sourceDevice ? { sourceDevice: row.sourceDevice } : {}),
      ...(row.progressPercentage != null ? { progressPercentage: row.progressPercentage } : {}),
      ...(row.currentPage != null ? { currentPage: row.currentPage } : {}),
      ...(row.progressUpdatedAt ? { progressUpdatedAt: row.progressUpdatedAt } : {}),
    });
  }
  return books;
}
