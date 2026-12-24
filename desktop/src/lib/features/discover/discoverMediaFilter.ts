import type { CatalogBook } from '$lib/shared/services/catalog';

export type DiscoverMediaFilter = 'all' | 'book' | 'audiobook';

export const ALL_MEDIA: DiscoverMediaFilter = 'all';

export function isAudiobookBook(book: CatalogBook): boolean {
  return book.mediaType === 'audiobook';
}

/** True when a catalog book satisfies the selected media-type filter. */
export function matchesMediaType(book: CatalogBook, filter: DiscoverMediaFilter): boolean {
  if (filter === ALL_MEDIA) return true;
  if (filter === 'audiobook') return isAudiobookBook(book);
  return !isAudiobookBook(book);
}
