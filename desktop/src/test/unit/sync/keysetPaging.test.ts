import { describe, it, expect } from 'vitest';
import {
  collectKeysetPages,
  keysetAfterFilter,
  type KeysetCursor,
} from '$lib/shared/sync/keysetPaging';

interface Row {
  updatedAt: string;
  id: string;
}

const cursorOf = (row: Row): KeysetCursor => ({ updatedAt: row.updatedAt, id: row.id });

/** In-memory stand-in for `(updated_at, id) > cursor ORDER BY updated_at, id LIMIT n`. */
function server(
  rows: Row[],
  pageSize: number,
  calls: Array<KeysetCursor | null>,
): (cursor: KeysetCursor | null) => Promise<Row[]> {
  const sorted = [...rows].sort((a, b) =>
    a.updatedAt === b.updatedAt ? a.id.localeCompare(b.id) : a.updatedAt.localeCompare(b.updatedAt),
  );
  return async (cursor) => {
    calls.push(cursor);
    return sorted
      .filter(
        (r) =>
          !cursor ||
          r.updatedAt > cursor.updatedAt ||
          (r.updatedAt === cursor.updatedAt && r.id > cursor.id),
      )
      .slice(0, pageSize);
  };
}

describe('collectKeysetPages', () => {
  it('returns every row once, in order, including ties on updated_at across a page boundary', async () => {
    const t1 = '2026-12-08T10:00:00.000001+00:00';
    const t2 = '2026-12-08T10:00:00.000002+00:00';
    const rows = [
      { updatedAt: t1, id: 'a' },
      { updatedAt: t1, id: 'b' },
      { updatedAt: t1, id: 'c' },
      { updatedAt: t2, id: 'a' },
      { updatedAt: t2, id: 'd' },
    ];
    const calls: Array<KeysetCursor | null> = [];

    const result = await collectKeysetPages(2, cursorOf, server(rows, 2, calls));

    expect(result).toEqual(rows);
    expect(calls).toEqual([null, { updatedAt: t1, id: 'b' }, { updatedAt: t2, id: 'a' }]);
  });

  it('stops after one request when the first page is short', async () => {
    const calls: Array<KeysetCursor | null> = [];

    const result = await collectKeysetPages(
      1000,
      cursorOf,
      server([{ updatedAt: 't', id: 'x' }], 1000, calls),
    );

    expect(result).toHaveLength(1);
    expect(calls).toHaveLength(1);
  });
});

describe('keysetAfterFilter', () => {
  it('builds the (updated_at, id) > cursor filter with quoted values and a UTC Z clock', () => {
    expect(keysetAfterFilter({ updatedAt: '2026-12-08T22:25:46.228103+00:00', id: 'hl-1' })).toBe(
      'updated_at.gt."2026-12-08T22:25:46.228103Z",' +
        'and(updated_at.eq."2026-12-08T22:25:46.228103Z",id.gt."hl-1")',
    );
  });

  it('escapes quotes and backslashes inside ids', () => {
    expect(keysetAfterFilter({ updatedAt: 'T', id: 'a"b\\c' })).toContain('id.gt."a\\"b\\\\c"');
  });
});
