import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';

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

import { SupabaseProgressSync } from '$lib/shared/sync/SupabaseProgressSync';
import {
  recordServerDate,
  resetClockOffsetForTest,
  correctedNowIso,
} from '$lib/shared/stores/clockOffset.svelte';

const row = (id: string, syncedAt: string) => ({
  id,
  user_id: 'u1',
  book_id: 'b',
  updated_at: '2020-01-01T00:00:00Z',
  synced_at: syncedAt,
});

describe('SupabaseProgressSync.fetchChangesSince', () => {
  beforeEach(() => {
    queries.length = 0;
    for (const k of Object.keys(pages)) delete pages[k];
  });

  it('pulls a row with an old updated_at by synced_at, ordered by (synced_at, id)', async () => {
    pages['bookmarks'] = [[row('bm1', '2026-12-10T10:00:00+00:00')]];

    const changes = await new SupabaseProgressSync('u1').fetchChangesSince('1970-01-01T00:00:00Z');

    expect(changes?.bookmarks).toHaveLength(1);
    expect(changes?.syncedUntil).toBe('2026-12-10T10:00:00+00:00');
    for (const table of ['reading_progress', 'bookmarks', 'highlights', 'reading_sessions']) {
      const q = queries.find((x) => x.table === table)!;
      expect(q.gt).toEqual([['synced_at', '1970-01-01T00:00:00Z']]);
      expect(q.order).toEqual(['synced_at', 'id']);
    }
  });

  it('breaks a synced_at tie with the id in the next page filter', async () => {
    const full = Array.from({ length: 1000 }, (_, i) =>
      row(`h${String(i).padStart(4, '0')}`, '2026-12-10T10:00:00.000001+00:00'),
    );
    pages['highlights'] = [full, [row('h-last', '2026-12-10T10:00:00.000001+00:00')]];

    const changes = await new SupabaseProgressSync('u1').fetchChangesSince('1970-01-01T00:00:00Z');

    expect(changes?.highlights).toHaveLength(1001);
    const hl = queries.filter((q) => q.table === 'highlights');
    expect(hl).toHaveLength(2);
    expect(hl[1].or[0]).toContain('synced_at.gt."2026-12-10T10:00:00.000001Z"');
    expect(hl[1].or[0]).toContain('and(synced_at.eq."2026-12-10T10:00:00.000001Z",id.gt."h0999")');
  });

  it('reports no cursor when nothing came back', async () => {
    const changes = await new SupabaseProgressSync('u1').fetchChangesSince('1970-01-01T00:00:00Z');
    expect(changes?.syncedUntil).toBeNull();
  });
});

describe('reading data stamps use the corrected clock', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(Date.parse('2026-12-10T12:00:00.000Z'));
    resetClockOffsetForTest();
  });
  afterEach(() => {
    resetClockOffsetForTest();
    vi.useRealTimers();
  });

  it('shifts the stamp by the measured device offset', () => {
    const now = Date.now();
    recordServerDate(new Date(now - 3_600_000).toUTCString(), now, now);
    expect(Date.parse(correctedNowIso())).toBeCloseTo(now - 3_600_000, -4);
  });
});
