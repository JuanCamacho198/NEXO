import { canonicalBookName } from '$lib/shared/protocol/DriveCatalogContract';
import type { SupabaseUserBookRow } from '$lib/shared/sync/SupabaseBookCatalogSync';
import type { AvailableDriveBook } from './downloadableCatalog.svelte';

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
    books.push({
      id: row.id,
      ext,
      remoteName: row.remoteName ?? canonicalBookName(row.id, ext),
      displayTitle: row.title.trim().length > 0 ? row.title : row.id,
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
