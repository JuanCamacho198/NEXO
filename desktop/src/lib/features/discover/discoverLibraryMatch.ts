import { isCatalogItem } from '$lib/shared/books/catalogItem';
import type { ReaderBook } from '$lib/shared/types';

/**
 * The library row that satisfies Discover's "already in your library" state.
 *
 * A visible library row can still have an empty `filePath` when the stored file
 * is missing; such a row must not flip the detail to the in-library state,
 * because "Open book" would point at a file that cannot open and the Download
 * CTA would be hidden. Only a usable, non-empty path counts.
 *
 * Scope note: this is a path-presence guard, not a filesystem check, so it does
 * not detect a file deleted after the library row was loaded.
 */
export function openableCatalogBook(
  books: readonly ReaderBook[],
  catalogId: string,
): ReaderBook | null {
  return (
    books.find((book) => isCatalogItem(book, catalogId) && book.filePath.trim().length > 0) ?? null
  );
}
