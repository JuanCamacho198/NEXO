import { describe, expect, it, vi } from 'vitest';
import {
  AddonRegistry,
  type AddonFetchResult,
  type AddonRegistryStore,
  type AddonTransport,
  type RegistryStoreRow,
} from '$lib/shared/services/addons/AddonRegistry';
import {
  MANIFEST_REFRESH_CONCURRENCY,
  MANIFEST_REFRESH_TTL_MS,
  type AddonRefreshSummary,
} from '$lib/shared/services/addons/addonRefresh';
import type { AddonManifestV3 } from '@nexo/addon-protocol';
const URL_A = 'https://a.example/manifest.json';
const URL_B = 'https://b.example/manifest.json';
function manifest(id: string, version = '3.0.0', name = 'Addon'): AddonManifestV3 {
  return {
    id,
    version,
    name,
    types: ['book'],
    catalogs: [],
    resources: [{ name: 'catalog' }],
  };
}
function bytesOf(value: unknown): Uint8Array {
  return new TextEncoder().encode(typeof value === 'string' ? value : JSON.stringify(value));
}
function ok(manifestValue: unknown, etag: string | null = '"etag-2"'): AddonFetchResult {
  return {
    status: 200,
    contentType: 'application/json',
    body: bytesOf(manifestValue),
    etag,
  };
}
function makeRow(overrides: Partial<RegistryStoreRow> = {}): RegistryStoreRow {
  const manifestValue = manifest('org.example.a');
  return {
    id: 'aaaaaaaaaaaaaaaa',
    url: URL_A,
    manifestJson: JSON.stringify(manifestValue),
    enabled: true,
    addedAt: 10,
    position: 0,
    updatedAt: 10,
    manifestEtag: null,
    manifestCheckedAt: 0,
    lastErrorCode: null,
    lastErrorAt: 0,
    lastOkAt: 0,
    ...overrides,
  };
}
interface FakeStore extends AddonRegistryStore {
  rows: RegistryStoreRow[];
  checked: Array<{ id: string; etag: string | null; checkedAt: number }>;
  applied: Array<{
    id: string;
    manifestJson: string;
    etag: string | null;
    checkedAt: number;
    updatedAt: number;
  }>;
  health: Array<{ id: string; ok: boolean; code: string | null; at: number }>;
}
function fakeStore(seed: RegistryStoreRow[] = []): FakeStore {
  const rows = seed.map((row) => ({ ...row }));
  const checked: FakeStore['checked'] = [];
  const applied: FakeStore['applied'] = [];
  const health: FakeStore['health'] = [];
  return {
    rows,
    checked,
    applied,
    health,
    async listInstalled(): Promise<RegistryStoreRow[]> {
      return rows.map((row) => ({ ...row }));
    },
    async upsert(row: RegistryStoreRow): Promise<void> {
      const existing = rows.find((candidate) => candidate.id === row.id);
      if (existing) {
        existing.manifestJson = row.manifestJson;
        existing.updatedAt = row.updatedAt;
      } else {
        rows.push({ ...row });
      }
    },
    async setEnabled(id: string, enabled: boolean): Promise<void> {
      const row = rows.find((candidate) => candidate.id === id);
      if (row) row.enabled = enabled;
    },
    async uninstall(id: string): Promise<void> {
      const index = rows.findIndex((candidate) => candidate.id === id);
      if (index >= 0) rows.splice(index, 1);
    },
    async markManifestChecked(id: string, etag: string | null, checkedAt: number): Promise<void> {
      checked.push({ id, etag, checkedAt });
      const row = rows.find((candidate) => candidate.id === id);
      if (row) {
        row.manifestEtag = etag ?? row.manifestEtag;
        row.manifestCheckedAt = checkedAt;
        row.lastOkAt = checkedAt;
      }
    },
    async applyManifestRefresh(
      id: string,
      manifestJson: string,
      etag: string | null,
      checkedAt: number,
      updatedAt: number,
    ): Promise<void> {
      applied.push({ id, manifestJson, etag, checkedAt, updatedAt });
      const row = rows.find((candidate) => candidate.id === id);
      if (row) {
        row.manifestJson = manifestJson;
        row.manifestEtag = etag;
        row.manifestCheckedAt = checkedAt;
        row.lastOkAt = checkedAt;
        row.updatedAt = updatedAt;
      }
    },
    async recordHealth(
      id: string,
      okValue: boolean,
      errorCode: string | null,
      at: number,
    ): Promise<void> {
      health.push({ id, ok: okValue, code: errorCode, at });
      const row = rows.find((candidate) => candidate.id === id);
      if (row) {
        if (okValue) row.lastOkAt = at;
        else {
          row.lastErrorCode = errorCode;
          row.lastErrorAt = at;
        }
      }
    },
  };
}
function scriptedTransport(
  handler: (
    url: string,
    options?: { ifNoneMatch?: string | null },
  ) => AddonFetchResult | Promise<AddonFetchResult>,
): { transport: AddonTransport; calls: Array<{ url: string; ifNoneMatch?: string | null }> } {
  const calls: Array<{ url: string; ifNoneMatch?: string | null }> = [];
  const transport: AddonTransport = async (url, options) => {
    calls.push({ url, ifNoneMatch: options?.ifNoneMatch });
    return handler(url, options);
  };
  return { transport, calls };
}
describe('AddonRegistry.refreshManifests', () => {
  it('304 keeps the manifest, sends the stored etag, updates check/health and skips the outbox', async () => {
    let clock = 1_000_000;
    const row = makeRow({
      manifestEtag: '"etag-1"',
      manifestCheckedAt: 0,
      updatedAt: 55,
      enabled: false,
      position: 3,
    });
    const store = fakeStore([row]);
    const onMutation = vi.fn(async () => {});
    const { transport, calls } = scriptedTransport(() => ({
      status: 304,
      contentType: null,
      body: new Uint8Array(),
      etag: '"etag-1"',
    }));
    const registry = new AddonRegistry({
      store,
      transport,
      now: () => clock,
      onMutation,
    });
    const versions: number[] = [];
    registry.onChanged((version) => versions.push(version));
    const summary: AddonRefreshSummary = await registry.refreshManifests();
    expect(summary).toEqual({
      total: 1,
      attempted: 1,
      updated: 0,
      notModified: 1,
      failed: 0,
      skipped: 0,
    });
    expect(calls).toEqual([{ url: URL_A, ifNoneMatch: '"etag-1"' }]);
    expect(onMutation).not.toHaveBeenCalled();
    const stored = store.rows[0] as RegistryStoreRow;
    expect(stored.manifestJson).toBe(row.manifestJson);
    expect(stored.manifestEtag).toBe('"etag-1"');
    expect(stored.manifestCheckedAt).toBe(clock);
    expect(stored.lastOkAt).toBe(clock);
    expect(stored.updatedAt).toBe(55);
    const [installed] = await registry.listInstalled();
    expect(installed?.health).toBe('ok');
    expect(installed?.enabled).toBe(false);
    expect(installed?.position).toBe(3);
    expect(versions).toEqual([1]);
  });
  it('skips rows inside the 24h TTL and checks them when forced', async () => {
    let clock = 200_000_000;
    const checkedAt = clock - MANIFEST_REFRESH_TTL_MS + 1_000;
    const store = fakeStore([makeRow({ manifestCheckedAt: checkedAt })]);
    const { transport, calls } = scriptedTransport(() => ok(manifest('org.example.a', '3.1.0')));
    const registry = new AddonRegistry({ store, transport, now: () => clock });
    const notDue = await registry.refreshManifests();
    expect(notDue).toEqual({
      total: 1,
      attempted: 0,
      updated: 0,
      notModified: 0,
      failed: 0,
      skipped: 1,
    });
    expect(calls).toHaveLength(0);
    const forced = await registry.refreshManifests({ force: true });
    expect(forced).toEqual({
      total: 1,
      attempted: 1,
      updated: 1,
      notModified: 0,
      failed: 0,
      skipped: 0,
    });
    expect(calls).toHaveLength(1);
    expect(calls[0]).toEqual({ url: URL_A, ifNoneMatch: undefined });
  });
  it('200 changed manifest replaces snapshot, preserves fields and enqueues the outbox once', async () => {
    let clock = 2_000_000;
    const row = makeRow({
      enabled: false,
      position: 4,
      addedAt: 12,
      updatedAt: 20,
      manifestEtag: '"v1"',
      manifestCheckedAt: 0,
    });
    const store = fakeStore([row]);
    const events: unknown[] = [];
    const updatedManifest = manifest('org.example.a', '3.1.0', 'Renamed');
    const { transport } = scriptedTransport(() => ok(updatedManifest, '"v2"'));
    const registry = new AddonRegistry({
      store,
      transport,
      now: () => clock,
      onMutation: async (event) => {
        events.push(event);
      },
      readConsents: async () => ({ stream: true, libraryMeta: false }),
    });
    const summary = await registry.refreshManifests({ force: true });
    expect(summary.updated).toBe(1);
    expect(events).toHaveLength(1);
    expect(events[0]).toMatchObject({
      addonId: row.id,
      url: URL_A,
      manifestJson: JSON.stringify(updatedManifest),
      enabled: false,
      position: 4,
      updatedAt: clock,
      deletedAt: null,
      streamConsent: true,
      libraryMetaConsent: false,
    });
    expect(store.applied).toHaveLength(1);
    const stored = store.rows[0] as RegistryStoreRow;
    expect(stored.manifestJson).toBe(JSON.stringify(updatedManifest));
    expect(stored.manifestEtag).toBe('"v2"');
    expect(stored.manifestCheckedAt).toBe(clock);
    expect(stored.lastOkAt).toBe(clock);
    expect(stored.updatedAt).toBe(clock);
    expect(stored.enabled).toBe(false);
    expect(stored.position).toBe(4);
    expect(stored.addedAt).toBe(12);
  });
  it('200 with the same manifest records a check without bumping updated_at or the outbox', async () => {
    let clock = 2_500_000;
    const row = makeRow({ manifestJson: JSON.stringify(manifest('org.example.a')), updatedAt: 42 });
    const store = fakeStore([row]);
    const onMutation = vi.fn(async () => {});
    const { transport } = scriptedTransport(() => ok(manifest('org.example.a'), '"same"'));
    const registry = new AddonRegistry({ store, transport, now: () => clock, onMutation });
    const summary = await registry.refreshManifests({ force: true });
    expect(summary.notModified).toBe(1);
    expect(summary.updated).toBe(0);
    expect(onMutation).not.toHaveBeenCalled();
    expect(store.applied).toHaveLength(0);
    expect(store.rows[0]?.updatedAt).toBe(42);
    expect(store.rows[0]?.manifestCheckedAt).toBe(clock);
    expect(store.rows[0]?.lastOkAt).toBe(clock);
  });
  it('invalid manifest keeps the old manifest active and records an error code', async () => {
    const clock = 3_000_000;
    const row = makeRow();
    const store = fakeStore([row]);
    const onMutation = vi.fn(async () => {});
    const { transport } = scriptedTransport(() => ({
      status: 200,
      contentType: 'application/json',
      body: bytesOf('{not-json'),
      etag: '"bad"',
    }));
    const registry = new AddonRegistry({ store, transport, now: () => clock, onMutation });
    const summary = await registry.refreshManifests({ force: true });
    expect(summary.failed).toBe(1);
    expect(store.applied).toHaveLength(0);
    expect(onMutation).not.toHaveBeenCalled();
    const stored = store.rows[0] as RegistryStoreRow;
    expect(stored.manifestJson).toBe(row.manifestJson);
    expect(stored.lastErrorCode).toBe('ADDON_FETCH_INVALID_MANIFEST');
    expect(stored.lastErrorAt).toBe(clock);
    const [installed] = await registry.listInstalled();
    expect(installed?.health).toBe('error');
    expect(installed?.lastErrorCode).toBe('ADDON_FETCH_INVALID_MANIFEST');
  });
  it('rejects a manifest whose id changed, keeping the old snapshot', async () => {
    const clock = 3_100_000;
    const row = makeRow();
    const store = fakeStore([row]);
    const { transport } = scriptedTransport(() => ok(manifest('org.example.different'), '"x"'));
    const registry = new AddonRegistry({ store, transport, now: () => clock });
    const summary = await registry.refreshManifests({ force: true });
    expect(summary.failed).toBe(1);
    expect(store.applied).toHaveLength(0);
    expect(store.rows[0]?.manifestJson).toBe(row.manifestJson);
    expect(store.rows[0]?.lastErrorCode).toBe('MANIFEST_ID_CHANGED');
    const [installed] = await registry.listInstalled();
    expect(installed?.health).toBe('error');
  });
  it('isolates network/status/timeout failures and still refreshes the other addons', async () => {
    const clock = 4_000_000;
    const rowA = makeRow({ id: 'aaaaaaaaaaaaaaaa', url: URL_A, position: 0 });
    const rowB = makeRow({
      id: 'bbbbbbbbbbbbbbbb',
      url: URL_B,
      position: 1,
      manifestJson: JSON.stringify(manifest('org.example.b')),
      manifestEtag: '"b1"',
    });
    const store = fakeStore([rowA, rowB]);
    const { transport } = scriptedTransport((url) => {
      if (url === URL_A) throw Object.assign(new Error('timed out'), { name: 'TimeoutError' });
      return { status: 304, contentType: null, body: new Uint8Array(), etag: '"b1"' };
    });
    const registry = new AddonRegistry({ store, transport, now: () => clock });
    const summary = await registry.refreshManifests({ force: true });
    expect(summary).toEqual({
      total: 2,
      attempted: 2,
      updated: 0,
      notModified: 1,
      failed: 1,
      skipped: 0,
    });
    const storedA = store.rows.find((row) => row.id === 'aaaaaaaaaaaaaaaa') as RegistryStoreRow;
    expect(storedA.manifestJson).toBe(rowA.manifestJson);
    expect(storedA.lastErrorCode).toBe('TIMEOUT');
    expect(storedA.lastErrorAt).toBe(clock);
    expect(store.rows.find((row) => row.id === 'bbbbbbbbbbbbbbbb')?.lastOkAt).toBe(clock);
  });
  it('records HTTP status errors with a stable code', async () => {
    const clock = 4_100_000;
    const store = fakeStore([makeRow()]);
    const { transport } = scriptedTransport(() => ({
      status: 503,
      contentType: 'text/html',
      body: bytesOf('down'),
    }));
    const registry = new AddonRegistry({ store, transport, now: () => clock });
    const summary = await registry.refreshManifests({ force: true });
    expect(summary.failed).toBe(1);
    expect(store.rows[0]?.lastErrorCode).toBe('HTTP_503');
    expect(store.rows[0]?.manifestCheckedAt).toBe(0);
  });
  it('bounds refresh concurrency and times out hung addons independently', async () => {
    let clock = 5_000_000;
    const rows = Array.from({ length: MANIFEST_REFRESH_CONCURRENCY + 2 }, (_, index) =>
      makeRow({
        id: `${index}`.padStart(16, '0'),
        url: `https://addon-${index}.example/manifest.json`,
        manifestJson: JSON.stringify(manifest(`org.example.${index}`)),
      }),
    );
    const store = fakeStore(rows);
    let inFlight = 0;
    let peak = 0;
    const { transport } = scriptedTransport(async () => {
      inFlight += 1;
      peak = Math.max(peak, inFlight);
      await new Promise((resolve) => setTimeout(resolve, 10));
      inFlight -= 1;
      return {
        status: 304,
        contentType: null,
        body: new Uint8Array(),
      };
    });
    const registry = new AddonRegistry({ store, transport, now: () => clock });
    const summary = await registry.refreshManifests({ force: true });
    expect(peak).toBeLessThanOrEqual(MANIFEST_REFRESH_CONCURRENCY);
    expect(summary.attempted).toBe(rows.length);
    expect(summary.notModified).toBe(rows.length);

    vi.useFakeTimers();
    try {
      const timeoutStore = fakeStore([makeRow()]);
      const timeoutTransport: AddonTransport = () => new Promise<AddonFetchResult>(() => undefined);
      const timeoutRegistry = new AddonRegistry({
        store: timeoutStore,
        transport: timeoutTransport,
        now: () => clock,
      });
      const pending = timeoutRegistry.refreshManifests({ force: true });
      await vi.advanceTimersByTimeAsync(8_000);
      const timedOut = await pending;
      expect(timedOut.failed).toBe(1);
      expect(timeoutStore.rows[0]?.lastErrorCode).toBe('TIMEOUT');
    } finally {
      vi.useRealTimers();
    }
  });
  it('refreshes only the requested addon when addonId is provided', async () => {
    const clock = 6_000_000;
    const rowA = makeRow({ id: 'aaaaaaaaaaaaaaaa', url: URL_A });
    const rowB = makeRow({
      id: 'bbbbbbbbbbbbbbbb',
      url: URL_B,
      manifestJson: JSON.stringify(manifest('org.example.b')),
    });
    const store = fakeStore([rowA, rowB]);
    const { transport, calls } = scriptedTransport(() => ({
      status: 304,
      contentType: null,
      body: new Uint8Array(),
    }));
    const registry = new AddonRegistry({ store, transport, now: () => clock });
    const summary = await registry.refreshManifests({ addonId: 'bbbbbbbbbbbbbbbb' });
    expect(summary.total).toBe(1);
    expect(summary.notModified).toBe(1);
    expect(calls).toEqual([{ url: URL_B, ifNoneMatch: undefined }]);
  });
});
describe('AddonRegistry local health', () => {
  it('records health on transitions only and exposes derived status', async () => {
    let clock = 7_000_000;
    const store = fakeStore([makeRow()]);
    const registry = new AddonRegistry({ store, transport: async () => ok({}), now: () => clock });
    await registry.markAddonOk('aaaaaaaaaaaaaaaa');
    await registry.markAddonOk('aaaaaaaaaaaaaaaa');
    expect(store.health).toHaveLength(1);
    expect((await registry.listInstalled())[0]?.health).toBe('ok');
    clock += 10;
    await registry.markAddonError('aaaaaaaaaaaaaaaa', 'ADDON_TIMEOUT');
    await registry.markAddonError('aaaaaaaaaaaaaaaa', 'ADDON_TIMEOUT');
    expect(store.health).toHaveLength(2);
    const [errored] = await registry.listInstalled();
    expect(errored?.health).toBe('error');
    expect(errored?.lastErrorCode).toBe('ADDON_TIMEOUT');
    clock += 10;
    await registry.markAddonOk('aaaaaaaaaaaaaaaa');
    expect(store.health).toHaveLength(3);
    expect((await registry.listInstalled())[0]?.health).toBe('ok');
  });
  it('reports unknown when an addon has never been checked', async () => {
    const store = fakeStore([makeRow()]);
    const registry = new AddonRegistry({ store, transport: async () => ok({}) });
    const [row] = await registry.listInstalled();
    expect(row?.health).toBe('unknown');
    expect(row?.lastOkAt).toBe(0);
    expect(row?.lastErrorAt).toBe(0);
  });
});
