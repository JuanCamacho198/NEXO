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
export function keysetAfterFilter(cursor: KeysetCursor): string {
  const updatedAt = quotePostgrestValue(cursor.updatedAt.replace(/\+00:?00$/, 'Z'));
  const id = quotePostgrestValue(cursor.id);
  return `updated_at.gt.${updatedAt},and(updated_at.eq.${updatedAt},id.gt.${id})`;
}
