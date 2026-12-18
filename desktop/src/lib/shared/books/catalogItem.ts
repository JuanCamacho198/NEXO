/**
 * Does this library row hold the catalog item `catalogId`? Discover and torrent
 * imports record it as `sourceItemId`; older Discover downloads used the catalog
 * id as the row id itself.
 */
export function isCatalogItem(
  book: { id: string; sourceItemId?: string | null },
  catalogId: string,
): boolean {
  return book.sourceItemId === catalogId || book.id === catalogId;
}
