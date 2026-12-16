import { describe, it, expect, vi } from 'vitest';

const queries: { table: string; gt: [string, string][]; or: string[]; order: string[] }[] = [];
const pages: Record<string, Record<string, unknown>[][]> = {};

function builder(table: string) {
  const q = { table, gt: [] as [string, string][], or: [] as string[], order: [] as string[] };
  queries.push(q);
  const b: Record<string, unknown> = {};
  b.select = () => b;
  b.eq = () => b;
  b.gt = (c: string, v: string) => (q.gt.push([c, v]), b);
  b.or = (f: string) => (q.or.push(f), b);
  b.order = (c: string) => (q.order.push(c), b);
  b.limit = async () => ({ data: pages[table]?.shift() ?? [], error: null });
  return b;
}

vi.mock('$lib/services/supabase', () => ({
  getSessionClient: () => ({ from: builder }),
  hasLiveSession: () => true,
}));

vi.mock('$lib/shared/stores/AuthState.svelte', () => ({ authState: { userId: 'u1' } }));

import { SupabaseUserStateSync } from '$lib/shared/sync/SupabaseUserStateSync';

const row = (id: string, syncedAt: string) => ({
  id,
  updated_at: '2020-01-01T00:00:00Z',
  synced_at: syncedAt,
});

describe('SupabaseUserStateSync.fetchChangesSince', () => {
  it('filters, orders and pages by synced_at and reports the max server stamp', async () => {
    queries.length = 0;
    const full = Array.from({ length: 500 }, (_, i) =>
      row(`b${String(i).padStart(3, '0')}`, '2026-12-10T10:00:00.000001+00:00'),
    );
    pages['user_books'] = [full, [row('z', '2026-12-10T10:00:02.5+00:00')]];
    pages['collections'] = [[row('c1', '2026-12-10T10:00:01+00:00')]];
    pages['collection_books'] = [
      [
        {
          collection_id: 'c1',
          user_book_id: 'b1',
          updated_at: '2030-01-01T00:00:00Z',
          synced_at: '2026-12-10T09:00:00+00:00',
        },
      ],
    ];

    const changes = await new SupabaseUserStateSync('u1').fetchChangesSince('1970-01-01T00:00:00Z');

    expect(changes?.syncedUntil).toBe('2026-12-10T10:00:02.5+00:00');
    const userBooks = queries.filter((q) => q.table === 'user_books');
    expect(userBooks).toHaveLength(2);
    expect(userBooks[0].gt).toEqual([['synced_at', '1970-01-01T00:00:00Z']]);
    expect(userBooks[0].order).toEqual(['synced_at', 'id']);
    expect(userBooks[1].or[0]).toContain('synced_at.gt."2026-12-10T10:00:00.000001Z"');
    expect(userBooks[1].or[0]).toContain('id.gt."b499"');
    const members = queries.find((q) => q.table === 'collection_books');
    expect(members?.order).toEqual(['synced_at', 'collection_id', 'user_book_id']);
    expect(members?.gt[0][0]).toBe('synced_at');
  });

  it('never filters or orders by the client updated_at', async () => {
    expect(queries.flatMap((q) => [...q.gt.map((g) => g[0]), ...q.order])).not.toContain(
      'updated_at',
    );
  });

  it('parses wire ratings 3, "3.0" and 4.5 and drops out-of-range ones with their stamp', async () => {
    const stamped = (id: string, rating: unknown) => ({
      ...row(id, '2026-12-10T10:00:00+00:00'),
      rating,
      rating_updated_at: '2026-12-10T09:00:00+00:00',
    });
    pages['user_books'] = [
      [stamped('a', 3), stamped('b', '3.0'), stamped('c', 4.5), stamped('d', 6), stamped('e', 0)],
    ];
    pages['collections'] = [[]];
    pages['collection_books'] = [[]];
    const changes = await new SupabaseUserStateSync('u1').fetchChangesSince('1970-01-01T00:00:00Z');
    const byId = Object.fromEntries((changes?.books ?? []).map((b) => [b.bookId, b]));
    expect(byId['a'].rating).toBe(3);
    expect(byId['b'].rating).toBe(3);
    expect(byId['c'].rating).toBe(4.5);
    expect(byId['d']).toMatchObject({ rating: null, ratingUpdatedAt: null });
    expect(byId['e']).toMatchObject({ rating: null, ratingUpdatedAt: null });
  });
});
