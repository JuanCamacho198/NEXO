import { beforeEach, describe, expect, it, vi } from 'vitest';

interface Query {
  table: string;
  gt: [string, string][];
  or: string[];
  order: string[];
  upsert: unknown;
  upsertOptions: unknown;
}

const queries: Query[] = [];
const pages: Record<string, Record<string, unknown>[][]> = {};
let live = true;
let authUserId: string | null = 'u1';

function builder(table: string) {
  const q: Query = {
    table,
    gt: [],
    or: [],
    order: [],
    upsert: undefined,
    upsertOptions: undefined,
  };
  queries.push(q);
  const b: Record<string, unknown> = {};
  b.select = () => b;
  b.eq = () => b;
  b.gt = (column: string, value: string) => (q.gt.push([column, value]), b);
  b.or = (filter: string) => (q.or.push(filter), b);
  b.order = (column: string) => (q.order.push(column), b);
  b.limit = async () => ({ data: pages[table]?.shift() ?? [], error: null });
  b.upsert = (payload: unknown, options: unknown) => {
    q.upsert = payload;
    q.upsertOptions = options;
    return Promise.resolve({ error: null });
  };
  return b;
}

vi.mock('$lib/services/supabase', () => ({
  getSessionClient: () => ({ from: builder }),
  hasLiveSession: () => live,
}));

vi.mock('$lib/shared/stores/AuthState.svelte', () => ({
  authState: {
    get userId(): string | null {
      return authUserId;
    },
  },
}));

vi.mock('$lib/shared/logger/Logger', () => ({
  logger: { debug: vi.fn(), info: vi.fn(), warn: vi.fn(), error: vi.fn() },
}));

import {
  addonPushStats,
  SupabaseAddonSync,
  type AddonPush,
} from '$lib/shared/sync/SupabaseAddonSync';

const remoteRow = (addonId: string, syncedAt: string) => ({
  user_id: 'u1',
  addon_id: addonId,
  url: `https://${addonId}.example/m.json`,
  manifest_json: { id: addonId },
  enabled: true,
  position: 1,
  stream_consent: true,
  library_meta_consent: false,
  updated_at: '2026-12-16T09:00:00.000Z',
  deleted_at: null,
  synced_at: syncedAt,
});

const push: AddonPush = {
  addonId: 'addon-1',
  url: 'https://example.com/manifest.json',
  manifestJson: '{"id":"my-addon"}',
  enabled: true,
  position: 2,
  streamConsent: true,
  libraryMetaConsent: false,
  updatedAt: '2026-12-16T10:00:00.000Z',
  deletedAt: null,
};

beforeEach(() => {
  queries.length = 0;
  for (const key of Object.keys(pages)) delete pages[key];
  live = true;
  authUserId = 'u1';
  addonPushStats.droppedMalformedManifest = 0;
});

describe('SupabaseAddonSync.pushAddon', () => {
  it('upserts the full row keyed (user_id, addon_id) and never sends synced_at', async () => {
    await new SupabaseAddonSync('u1').pushAddon(push);

    expect(queries).toHaveLength(1);
    expect(queries[0].table).toBe('user_addons');
    expect(queries[0].upsertOptions).toEqual({ onConflict: 'user_id,addon_id' });
    expect(queries[0].upsert).toEqual({
      user_id: 'u1',
      addon_id: 'addon-1',
      url: 'https://example.com/manifest.json',
      manifest_json: { id: 'my-addon' },
      enabled: true,
      position: 2,
      stream_consent: true,
      library_meta_consent: false,
      updated_at: '2026-12-16T10:00:00.000Z',
      deleted_at: null,
    });
    expect(queries[0].upsert).not.toHaveProperty('synced_at');
  });

  it('pushes configured addon rows with the configured url and manifest snapshot', async () => {
    const manifest = {
      id: 'my-addon',
      behaviorHints: { configurable: true, configurationRequired: false },
      nexo: { configure: 'https://example.com/settings' },
    };
    await new SupabaseAddonSync('u1').pushAddon({
      ...push,
      addonId: '634505df4347f9d6',
      url: 'https://example.com/config123/manifest.json',
      manifestJson: JSON.stringify(manifest),
    });

    expect(queries[0].upsert).toMatchObject({
      addon_id: '634505df4347f9d6',
      url: 'https://example.com/config123/manifest.json',
      manifest_json: manifest,
    });
  });

  it('drops a payload whose stored manifest text is not a JSON object and counts it', async () => {
    const result = await new SupabaseAddonSync('u1').pushAddon({
      ...push,
      manifestJson: 'not json',
    });
    expect(result).toBe(false);
    expect(queries).toHaveLength(0);
    expect(addonPushStats.droppedMalformedManifest).toBe(1);

    const arrayResult = await new SupabaseAddonSync('u1').pushAddon({
      ...push,
      manifestJson: '[1,2]',
    });
    expect(arrayResult).toBe(false);
    expect(addonPushStats.droppedMalformedManifest).toBe(2);
  });

  it('pushes tombstones with deleted_at populated', async () => {
    await new SupabaseAddonSync('u1').pushAddon({
      ...push,
      deletedAt: '2026-12-16T11:00:00.000Z',
    });
    expect(queries[0].upsert).toMatchObject({ deleted_at: '2026-12-16T11:00:00.000Z' });
  });

  it('is gated by live session and matching user', async () => {
    live = false;
    expect(await new SupabaseAddonSync('u1').pushAddon(push)).toBe(false);
    live = true;
    authUserId = 'u2';
    expect(await new SupabaseAddonSync('u1').pushAddon(push)).toBe(false);
    expect(queries).toHaveLength(0);
  });
});

describe('SupabaseAddonSync.fetchChangesSince', () => {
  it('keyset-pages by (synced_at, addon_id), maps rows and reports max synced_at', async () => {
    const fullPage = Array.from({ length: 500 }, (_, i) =>
      remoteRow(`a${String(i).padStart(3, '0')}`, '2026-12-16T10:00:00.000001+00:00'),
    );
    pages.user_addons = [fullPage, [remoteRow('z-last', '2026-12-16T10:00:02.5+00:00')]];

    const changes = await new SupabaseAddonSync('u1').fetchChangesSince('2026-12-16T09:00:00Z');

    expect(changes?.syncedUntil).toBe('2026-12-16T10:00:02.5+00:00');
    expect(changes?.rows).toHaveLength(501);
    expect(changes?.rows[500]).toEqual({
      addonId: 'z-last',
      url: 'https://z-last.example/m.json',
      manifestJson: { id: 'z-last' },
      enabled: true,
      position: 1,
      streamConsent: true,
      libraryMetaConsent: false,
      updatedAt: '2026-12-16T09:00:00.000Z',
      deletedAt: null,
    });
    const addonQueries = queries.filter((q) => q.table === 'user_addons');
    expect(addonQueries).toHaveLength(2);
    expect(addonQueries[0].gt).toEqual([['synced_at', '2026-12-16T09:00:00Z']]);
    expect(addonQueries[0].order).toEqual(['synced_at', 'addon_id']);
    expect(addonQueries[1].or[0]).toContain('synced_at.gt."2026-12-16T10:00:00.000001Z"');
    expect(addonQueries[1].or[0]).toContain('addon_id.gt."a499"');
  });

  it('keeps configured urls and manifest snapshots when mapping pull rows', async () => {
    const manifest = {
      id: 'my-addon',
      behaviorHints: { configurable: true, configurationRequired: false },
      nexo: { configure: 'https://example.com/settings' },
    };
    pages.user_addons = [
      [
        {
          ...remoteRow('634505df4347f9d6', '2026-12-16T10:00:01+00:00'),
          url: 'https://example.com/config123/manifest.json',
          manifest_json: manifest,
        },
      ],
    ];

    const changes = await new SupabaseAddonSync('u1').fetchChangesSince('2026-12-16T09:00:00Z');

    expect(changes?.rows[0]).toMatchObject({
      addonId: '634505df4347f9d6',
      url: 'https://example.com/config123/manifest.json',
      manifestJson: manifest,
    });
  });

  it('returns null when the live-session gate fails', async () => {
    live = false;
    expect(await new SupabaseAddonSync('u1').fetchChangesSince('1970-01-01T00:00:00Z')).toBe(null);
    expect(queries).toHaveLength(0);
  });
});
