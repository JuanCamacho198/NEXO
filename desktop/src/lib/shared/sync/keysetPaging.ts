/** Last row seen by a keyset page, ordered by (updated_at, id). */
export interface KeysetCursor {
  updatedAt: string;
  id: string;
}

/**
 * Pages with `(updated_at, id) > cursor` instead of OFFSET: every page is an index
 * seek, and a row updated mid-pull moves to the end instead of shifting the rows
 * after it past an offset that already skipped them.
 */
export async function collectKeysetPages<T>(
  pageSize: number,
  cursorOf: (row: T) => KeysetCursor,
  fetchPage: (cursor: KeysetCursor | null) => Promise<T[]>,
): Promise<T[]> {
  const rows: T[] = [];
  let cursor: KeysetCursor | null = null;
  for (;;) {
    const page = await fetchPage(cursor);
    rows.push(...page);
    if (page.length < pageSize) return rows;
    cursor = cursorOf(page[page.length - 1]);
  }
}

function quotePostgrestValue(value: string): string {
  return `"${value.replace(/\\/g, '\\\\').replace(/"/g, '\\"')}"`;
}

/** PostgREST `or=` body for `(updated_at, id) > cursor`. Microseconds are kept as sent. */
export function keysetAfterFilter(
  cursor: KeysetCursor,
  column = 'updated_at',
  idColumn = 'id',
): string {
  const updatedAt = quotePostgrestValue(cursor.updatedAt.replace(/\+00:?00$/, 'Z'));
  const id = quotePostgrestValue(cursor.id);
  return `${column}.gt.${updatedAt},and(${column}.eq.${updatedAt},${idColumn}.gt.${id})`;
}

const COMPOSITE_SEPARATOR = '|';

/** Cursor id for a row keyed by (a, b): `a|b`. `a` must not contain the separator (uuid). */
export function compositeCursorId(a: string, b: string): string {
  return `${a}${COMPOSITE_SEPARATOR}${b}`;
}

/**
 * PostgREST `or=` body for `(updated_at, a, b) > cursor`, for tables keyed by a pair
 * (collection_books: collection_id, user_book_id) that have no single `id` column.
 */
export function compositeKeysetAfterFilter(
  cursor: KeysetCursor,
  columnA: string,
  columnB: string,
  column = 'updated_at',
): string {
  const at = cursor.id.indexOf(COMPOSITE_SEPARATOR);
  const a = quotePostgrestValue(cursor.id.slice(0, at));
  const b = quotePostgrestValue(cursor.id.slice(at + 1));
  const updatedAt = quotePostgrestValue(cursor.updatedAt.replace(/\+00:?00$/, 'Z'));
  return [
    `${column}.gt.${updatedAt}`,
    `and(${column}.eq.${updatedAt},${columnA}.gt.${a})`,
    `and(${column}.eq.${updatedAt},${columnA}.eq.${a},${columnB}.gt.${b})`,
  ].join(',');
}
