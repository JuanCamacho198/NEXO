import { describe, expect, it, vi } from 'vitest';

import {
  AddonFetchErrorCode,
  AddonRegistry,
  type AddonManifest,
} from '$lib/shared/services/addons/AddonRegistry';
import { AddonCatalogProvider } from '$lib/shared/services/addons/AddonCatalogProvider';
import {
  CompositeCatalogProvider,
  defaultCatalogProviders,
} from '$lib/shared/services/catalog/CompositeCatalogProvider';
import { addonIdFromUrl } from '$lib/shared/services/addons/addonId';

const VALID_MANIFEST: AddonManifest = {
  id: 'my-addon',
  name: 'My Addon',
  version: '1.0.0',
  catalogs: [{ type: 'book', id: 'main', name: 'Main catalog' }],
  resources: ['catalog'],
};

interface FakeRow {
  id: string;
  url: string;
  manifestJson: string;
  enabled: boolean;
  addedAt: number;
  position: number;
  updatedAt: number;
}

/** Mirrors the Rust/Room UPSERT semantics: reinstall preserves enabled + addedAt. */
function fakeStore() {
  const rows: FakeRow[] = [];
  return {
    rows,
    async listInstalled(): Promise<FakeRow[]> {
      return rows.map((r) => ({ ...r }));
    },
    async upsert(row: FakeRow): Promise<void> {
      const existing = rows.find((r) => r.id === row.id);
      if (existing) {
        existing.manifestJson = row.manifestJson;
      } else {
        rows.push({ ...row });
      }
    },
    async setEnabled(id: string, enabled: boolean, updatedAt: number): Promise<void> {
      const row = rows.find((r) => r.id === id);
      if (row) {
        row.enabled = enabled;
        row.updatedAt = updatedAt;
      }
    },
    async uninstall(id: string): Promise<void> {
      const i = rows.findIndex((r) => r.id === id);
      if (i >= 0) rows.splice(i, 1);
    },
    async setPositions(orderedIds: string[], updatedAt: number): Promise<FakeRow[]> {
      const affected: FakeRow[] = [];
      orderedIds.forEach((id, index) => {
        const row = rows.find((r) => r.id === id);
        if (row && row.position !== index) {
          row.position = index;
          row.updatedAt = updatedAt;
          affected.push({ ...row });
        }
      });
      return affected;
    },
  };
}

type TransportResult = { status: number; contentType: string | null; body: Uint8Array };

/** Transport returning a different manifest per install call, in order. */
function scriptedTransport(...manifests: unknown[]) {
  let call = 0;
  const transport = async (_url: string): Promise<TransportResult> => {
    const manifest = manifests[Math.min(call, manifests.length - 1)];
    call += 1;
    return { status: 200, contentType: 'application/json', body: jsonBytes(manifest) };
  };
  return transport;
}

function okTransport(manifest: unknown = VALID_MANIFEST, status = 200) {
  const transport = async (_url: string): Promise<TransportResult> => ({
    status,
    contentType: 'application/json',
    body: new TextEncoder().encode(JSON.stringify(manifest)),
  });
  return Object.assign(transport, { calls: 0 }) as typeof transport & { calls: number };
}

function jsonBytes(value: unknown): Uint8Array {
  return new TextEncoder().encode(JSON.stringify(value));
}

describe('AddonRegistry.install', () => {
  it('happy path stores validated manifest keyed by sha256 addonId', async () => {
    const store = fakeStore();
    const transport = okTransport();
    const registry = new AddonRegistry({ store, transport });
    const url = 'https://example.com/manifest.json';
    const manifest = await registry.install(url);
    expect(manifest.id).toBe('my-addon');
    expect(store.rows).toHaveLength(1);
    expect(store.rows[0].id).toBe(await addonIdFromUrl(url));
    expect(store.rows[0].url).toBe(url);
    expect(store.rows[0].enabled).toBe(true);
    expect(JSON.parse(store.rows[0].manifestJson).name).toBe('My Addon');
  });

  it('rejects non-HTTPS URLs before any network I/O', async () => {
    const store = fakeStore();
    const transport = okTransport();
    const registry = new AddonRegistry({ store, transport });
    await expect(registry.install('http://example.com/manifest.json')).rejects.toMatchObject({
      code: AddonFetchErrorCode.HTTPS_REQUIRED,
    });
    await expect(registry.install('ftp://example.com/manifest.json')).rejects.toMatchObject({
      code: AddonFetchErrorCode.HTTPS_REQUIRED,
    });
    expect((transport as typeof transport & { calls: number }).calls).toBe(0);
    expect(store.rows).toHaveLength(0);
  });

  it('is idempotent: reinstall updates manifest and preserves enabled', async () => {
    const store = fakeStore();
    const transport = scriptedTransport(VALID_MANIFEST, { ...VALID_MANIFEST, version: '2.0.0' });
    const registry = new AddonRegistry({ store, transport });
    const url = 'https://example.com/manifest.json';
    await registry.install(url);
    const id = store.rows[0].id;
    await registry.setEnabled(id, false);
    await registry.install(url);
    expect(store.rows).toHaveLength(1);
    expect(store.rows[0].id).toBe(id);
    expect(JSON.parse(store.rows[0].manifestJson).version).toBe('2.0.0');
    expect(store.rows[0].enabled).toBe(false);
  });

  it('a connection failure reported by the Rust command keeps its NETWORK code', async () => {
    const registry = new AddonRegistry({
      store: fakeStore(),
      transport: async () =>
        Promise.reject(JSON.stringify({ code: 'ADDON_FETCH_NETWORK', message: 'no route' })),
    });
    await expect(registry.install('https://example.com/manifest.json')).rejects.toMatchObject({
      code: AddonFetchErrorCode.NETWORK,
    });
  });

  it('a 404 is a link that returned no addon, not a lost connection', async () => {
    const registry = new AddonRegistry({
      store: fakeStore(),
      transport: okTransport(VALID_MANIFEST, 404),
    });
    await expect(registry.install('https://example.com/manifest.json')).rejects.toMatchObject({
      code: AddonFetchErrorCode.INVALID_MANIFEST,
    });
  });

  it('rejects HTML content type as bad content type', async () => {
    const transport = async (): Promise<TransportResult> => ({
      status: 200,
      contentType: 'text/html',
      body: jsonBytes('<html>not a manifest</html>'),
    });
    const registry = new AddonRegistry({ store: fakeStore(), transport });
    await expect(registry.install('https://example.com/manifest.json')).rejects.toMatchObject({
      code: AddonFetchErrorCode.BAD_CONTENT_TYPE,
    });
  });

  it('rejects oversized manifests before parse', async () => {
    const transport = async (): Promise<TransportResult> => ({
      status: 200,
      contentType: 'application/json',
      body: new Uint8Array(65 * 1024),
    });
    const registry = new AddonRegistry({ store: fakeStore(), transport });
    await expect(registry.install('https://example.com/manifest.json')).rejects.toMatchObject({
      code: AddonFetchErrorCode.TOO_LARGE,
    });
  });

  it('rejects manifests whose id collides with a built-in source name', async () => {
    const store = fakeStore();
    const registry = new AddonRegistry({
      store,
      transport: okTransport({ ...VALID_MANIFEST, id: 'gutendex' }),
    });
    await expect(registry.install('https://example.com/manifest.json')).rejects.toMatchObject({
      code: AddonFetchErrorCode.INVALID_MANIFEST,
    });
    expect(store.rows).toHaveLength(0);
  });
});

describe('AddonRegistry.manage', () => {
  it('uninstall removes the row; other rows unaffected', async () => {
    const store = fakeStore();
    const registry = new AddonRegistry({ store, transport: okTransport() });
    await registry.install('https://one.example/m.json');
    await registry.install('https://two.example/m.json');
    const before = await registry.listInstalled();
    expect(before).toHaveLength(2);
    await registry.uninstall(before[0].id);
    const after = await registry.listInstalled();
    expect(after).toHaveLength(1);
    expect(after[0].id).not.toBe(before[0].id);
  });

  it('setEnabled persists the toggle', async () => {
    const store = fakeStore();
    const registry = new AddonRegistry({ store, transport: okTransport() });
    await registry.install('https://example.com/manifest.json');
    const id = store.rows[0].id;
    await registry.setEnabled(id, false);
    expect((await registry.listInstalled())[0].enabled).toBe(false);
    await registry.setEnabled(id, true);
    expect((await registry.listInstalled())[0].enabled).toBe(true);
  });

  it('listInstalled surfaces rows in install order with parsed manifests', async () => {
    const store = fakeStore();
    const registry = new AddonRegistry({ store, transport: okTransport() });
    await registry.install('https://one.example/m.json');
    await registry.install('https://two.example/m.json');
    const rows = await registry.listInstalled();
    expect(rows[0].addedAt).toBeLessThanOrEqual(rows[1].addedAt);
    expect(rows[0].manifest.name).toBe('My Addon');
  });
});

describe('AddonRegistry priority + sync mutations', () => {
  function syncedRegistry() {
    const store = fakeStore();
    let clock = 1000;
    const events: Array<Record<string, unknown>> = [];
    const registry = new AddonRegistry({
      store,
      transport: okTransport(),
      now: () => clock,
      onMutation: async (event) => {
        events.push(event as unknown as Record<string, unknown>);
      },
      readConsents: async () => ({ stream: true, libraryMeta: false }),
    });
    return {
      store,
      events,
      registry,
      setClock: (next: number) => {
        clock = next;
      },
    };
  }

  it('assigns increasing positions on install and emits full-row mutation events', async () => {
    const { store, events, registry } = syncedRegistry();
    await registry.install('https://one.example/m.json');
    await registry.install('https://two.example/m.json');
    expect(store.rows.map((row) => row.position)).toEqual([0, 1]);
    expect(events).toHaveLength(2);
    expect(events[0]).toMatchObject({
      addonId: store.rows[0].id,
      enabled: true,
      position: 0,
      updatedAt: 1000,
      deletedAt: null,
      streamConsent: true,
      libraryMetaConsent: false,
    });
    expect(events[1]).toMatchObject({ position: 1 });
  });

  it('reorders rows, persists positions and emits events only for changed rows', async () => {
    const { store, events, registry, setClock } = syncedRegistry();
    await registry.install('https://one.example/m.json');
    await registry.install('https://two.example/m.json');
    const firstId = store.rows[0].id;
    const secondId = store.rows[1].id;
    events.length = 0;
    setClock(5000);

    await registry.reorderAddon(secondId, 'up');

    expect(store.rows.find((row) => row.id === secondId)?.position).toBe(0);
    expect(store.rows.find((row) => row.id === firstId)?.position).toBe(1);
    expect(store.rows.every((row) => row.updatedAt === 5000)).toBe(true);
    expect(events).toHaveLength(2);
    expect(events[0]).toMatchObject({ addonId: secondId, position: 0, updatedAt: 5000 });
    expect(events[1]).toMatchObject({ addonId: firstId, position: 1, updatedAt: 5000 });
    const rows = await registry.listInstalled();
    expect(rows[0].id).toBe(secondId);
    expect(rows[0].position).toBe(0);
    expect(rows[1].id).toBe(firstId);
    expect(rows[1].position).toBe(1);

    const setPositions = vi.spyOn(store, 'setPositions');
    await registry.reorderAddon(rows[0].id, 'up');
    await registry.reorderAddon(rows[1].id, 'down');
    expect(setPositions).not.toHaveBeenCalled();
  });

  it('enable/disable and uninstall emit updated stamps and tombstones', async () => {
    const { store, events, registry, setClock } = syncedRegistry();
    await registry.install('https://one.example/m.json');
    const id = store.rows[0].id;
    events.length = 0;
    setClock(6000);

    await registry.setEnabled(id, false);
    expect(events[0]).toMatchObject({ addonId: id, enabled: false, updatedAt: 6000 });
    expect(store.rows[0].updatedAt).toBe(6000);

    events.length = 0;
    setClock(7000);
    await registry.uninstall(id);
    expect(events).toHaveLength(1);
    expect(events[0]).toMatchObject({
      addonId: id,
      deletedAt: 7000,
      updatedAt: 7000,
      url: 'https://one.example/m.json',
    });
    expect(store.rows).toHaveLength(0);
  });

  it('listDescriptors passes local position as the protocol priority tiebreak', async () => {
    const { store, registry } = syncedRegistry();
    await registry.install('https://one.example/m.json');
    await registry.install('https://two.example/m.json');
    const firstId = store.rows[0].id;
    const secondId = store.rows[1].id;
    await registry.reorderAddon(secondId, 'up');
    const descriptors = await registry.listDescriptors();
    expect(descriptors.map((d) => d.id)).toEqual([secondId, firstId]);
    expect(descriptors.map((d) => d.addedAt)).toEqual([0, 1]);
  });
});

describe('AddonCatalogProvider + dynamic composite', () => {
  it('exposes one addon-kind source and is browse-only', async () => {
    const addonId = await addonIdFromUrl('https://example.com/manifest.json');
    const provider = new AddonCatalogProvider(VALID_MANIFEST, addonId);
    const sources = provider.listSources();
    expect(sources).toHaveLength(1);
    expect(sources[0].sourceId).toBe(`addon:${addonId}`);
    expect(sources[0].kind).toBe('addon');
    expect(sources[0].name).toBe('My Addon');
    await expect(provider.search('anything', 1)).resolves.toEqual({
      results: [],
      nexoPage: null,
      totalCount: 0,
    });
    await expect(provider.getDetails(`addon:${addonId}:some-book`)).rejects.toMatchObject({
      code: 'NOT_FOUND',
    });
  });

  it('defaultCatalogProviders appends enabled addons in install order and excludes disabled', async () => {
    const store = fakeStore();
    const registry = new AddonRegistry({ store, transport: okTransport() });
    await registry.install('https://one.example/m.json');
    await registry.install('https://two.example/m.json');
    await registry.setEnabled(store.rows[0].id, false);

    const rows = await registry.listInstalled();
    const providers = defaultCatalogProviders(rows);
    // These tests read the RAW provider list, not the composite's deduped one,
    // so the curated bundle still lists its `standard-ebooks` copy here.
    const sources = providers.flatMap((p) => p.listSources());
    const addons = sources.filter((s) => s.kind === 'addon');
    expect(addons).toHaveLength(1);
    expect(addons[0].sourceId).toBe(`addon:${store.rows[1].id}`);
    expect(sources.map((s) => s.kind)).toEqual([
      // Gutendex, Open Library, Standard Ebooks, LibriVox, Internet Archive,
      // Internet Archive eBooks, Project Gutenberg OPDS, Wikisource, OAPEN / DOAB.
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      // Curated bundle: gutendex, openlibrary, standard-ebooks.
      'curated',
      'curated',
      'curated',
      // The single enabled addon.
      'addon',
    ]);
    // The last entry is the enabled addon (install order, disabled excluded).
    expect(sources[sources.length - 1].sourceId).toBe(`addon:${store.rows[1].id}`);
  });

  it('uninstall isolates: remaining composite keeps built-ins and other addons', async () => {
    const store = fakeStore();
    const registry = new AddonRegistry({ store, transport: okTransport() });
    await registry.install('https://one.example/m.json');
    await registry.install('https://two.example/m.json');
    await registry.uninstall((await registry.listInstalled())[0].id);

    const rows = await registry.listInstalled();
    const sources = defaultCatalogProviders(rows).flatMap((p) => p.listSources());
    expect(sources.filter((s) => s.kind === 'builtin')).toHaveLength(9);
    expect(sources.filter((s) => s.kind === 'curated')).toHaveLength(3);
    expect(sources.filter((s) => s.kind === 'addon')).toHaveLength(1);
    expect(sources.some((s) => s.sourceId === 'builtin:gutendex')).toBe(true);
  });

  it('defaultCatalogProviders with zero addons keeps nine real built-in sources', () => {
    const providers = defaultCatalogProviders([]);
    const kinds = providers.flatMap((p) => p.listSources()).map((s) => s.kind);
    expect(kinds).toEqual([
      // Gutendex, Open Library, Standard Ebooks, LibriVox, Internet Archive,
      // Internet Archive eBooks, Project Gutenberg OPDS, Wikisource, OAPEN / DOAB.
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      'builtin',
      // Curated bundle.
      'curated',
      'curated',
      'curated',
    ]);
    // The composite dedupes the shared `standard-ebooks` id down to one source,
    // and the first-party provider wins that dedupe.
    const deduped = new CompositeCatalogProvider(providers).listSources();
    expect(deduped.map((s) => s.kind)).toEqual(Array(9).fill('builtin'));
    expect(deduped.map((s) => s.sourceId)).toEqual([
      'builtin:gutendex',
      'builtin:openlibrary',
      'builtin:standard-ebooks',
      'builtin:librivox',
      'builtin:internet-archive',
      'builtin:internet-archive-ebooks',
      'builtin:gutenberg-opds',
      'builtin:wikisource',
      'builtin:doab-oapen',
    ]);
  });
});
