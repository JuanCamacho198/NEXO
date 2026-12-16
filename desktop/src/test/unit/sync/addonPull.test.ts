import { beforeEach, describe, expect, it, vi } from 'vitest';

import { addonIdFromUrl } from '$lib/shared/services/addons/addonId';
import type { RemoteAddonRow } from '$lib/shared/sync/SupabaseAddonSync';

const VALID_MANIFEST = {
  id: 'my-addon',
  name: 'My Addon',
  version: '1.0.0',
  catalogs: [{ type: 'book', id: 'main', name: 'Main catalog' }],
  resources: ['catalog'],
};

const URL_A = 'https://example.com/manifest.json';

let ADDON_ID = '';

function storageOf(initial: Record<string, string> = {}) {
  const map = new Map(Object.entries(initial));
  return {
    map,
    getItem: (key: string) => map.get(key) ?? null,
    setItem: (key: string, value: string) => void map.set(key, value),
  };
}

function remote(overrides: Partial<RemoteAddonRow> = {}): RemoteAddonRow {
  return {
    addonId: ADDON_ID,
    url: URL_A,
    manifestJson: VALID_MANIFEST,
    enabled: true,
    position: 3,
    streamConsent: true,
    libraryMetaConsent: false,
    updatedAt: '2026-12-16T10:00:00.000Z',
    deletedAt: null,
    ...overrides,
  };
}

function pullDeps(rows: RemoteAddonRow[], syncedUntil: string | null = '2026-12-16T10:00:05.000Z') {
  const calls: { command: string; args: Record<string, unknown> | undefined }[] = [];
  const localRows: unknown[] = [];
  const sync = {
    fetchChangesSince: vi.fn(async () => ({
      rows,
      syncedUntil,
    })),
  };
  const invoke = vi.fn(async (command: string, args?: Record<string, unknown>) => {
    calls.push({ command, args });
    if (command === 'listInstalledAddons') return localRows;
    if (command === 'listAddonConsents') return [];
    return true;
  });
  return {
    calls,
    localRows,
    sync,
    invoke: invoke as unknown as (
      command: string,
      args?: Record<string, unknown>,
    ) => Promise<unknown>,
    consent: { reload: vi.fn(async () => undefined) },
    onApplied: vi.fn(),
  };
}

import {
  addonCursorKey,
  addonPullSince,
  backfillAddons,
  pullAddons,
} from '$lib/shared/sync/addonPull';

beforeEach(async () => {
  ADDON_ID = await addonIdFromUrl(URL_A);
});

describe('pullAddons apply rules', () => {
  it('applies a newer valid remote row and stores the server cursor', async () => {
    const storage = storageOf();
    const deps = pullDeps([remote()]);
    deps.localRows.push({
      id: ADDON_ID,
      url: URL_A,
      manifestJson: JSON.stringify(VALID_MANIFEST),
      enabled: true,
      addedAt: 50,
      position: 1,
      updatedAt: Date.parse('2026-12-16T09:00:00.000Z'),
    });

    const applied = await pullAddons('u1', {
      sync: deps.sync,
      storage,
      invoke: deps.invoke,
      consent: deps.consent,
      onApplied: deps.onApplied,
    });

    expect(applied).toBe(1);
    const applyCall = deps.calls.find((call) => call.command === 'applyRemoteAddon');
    expect(applyCall?.args).toEqual({
      addon: {
        addonId: ADDON_ID,
        url: URL_A,
        manifestJson: JSON.stringify(VALID_MANIFEST),
        enabled: true,
        position: 3,
        addedAt: null,
        updatedAt: Date.parse('2026-12-16T10:00:00.000Z'),
        deleted: false,
        streamConsent: true,
        libraryMetaConsent: false,
      },
    });
    expect(deps.consent.reload).toHaveBeenCalledTimes(1);
    expect(deps.onApplied).toHaveBeenCalledTimes(1);
    expect(storage.map.get(addonCursorKey('u1'))).toBe('2026-12-16T10:00:05.000Z');
  });

  it('ignores equal or older remote stamps (LWW) but still advances the cursor', async () => {
    const storage = storageOf();
    const deps = pullDeps([
      remote({ updatedAt: '2026-12-16T09:00:00.000Z' }),
      remote({ addonId: ADDON_ID, updatedAt: '2026-12-16T09:00:00.000Z' }),
    ]);
    deps.localRows.push({
      id: ADDON_ID,
      url: URL_A,
      manifestJson: JSON.stringify(VALID_MANIFEST),
      enabled: false,
      addedAt: 50,
      position: 1,
      updatedAt: Date.parse('2026-12-16T09:00:00.000Z'),
    });

    const applied = await pullAddons('u1', {
      sync: deps.sync,
      storage,
      invoke: deps.invoke,
      consent: deps.consent,
      onApplied: deps.onApplied,
    });

    expect(applied).toBe(0);
    expect(deps.calls.some((c) => c.command === 'applyRemoteAddon')).toBe(false);
    expect(deps.onApplied).not.toHaveBeenCalled();
    expect(storage.map.get(addonCursorKey('u1'))).toBe('2026-12-16T10:00:05.000Z');
  });

  it('applies tombstone for a newer row even when the manifest snapshot is unusable', async () => {
    const storage = storageOf();
    const deps = pullDeps([
      remote({
        manifestJson: null,
        updatedAt: '2026-12-16T10:00:00.000Z',
        deletedAt: '2026-12-16T10:00:00.000Z',
      }),
    ]);
    deps.localRows.push({
      id: ADDON_ID,
      url: URL_A,
      manifestJson: JSON.stringify(VALID_MANIFEST),
      enabled: true,
      addedAt: 50,
      position: 1,
      updatedAt: Date.parse('2026-12-16T09:00:00.000Z'),
    });

    const applied = await pullAddons('u1', {
      sync: deps.sync,
      storage,
      invoke: deps.invoke,
      consent: deps.consent,
      onApplied: deps.onApplied,
    });

    expect(applied).toBe(1);
    const applyCall = deps.calls.find((call) => call.command === 'applyRemoteAddon');
    expect(applyCall?.args).toEqual({
      addon: {
        addonId: ADDON_ID,
        url: URL_A,
        manifestJson: '{}',
        enabled: false,
        position: 0,
        addedAt: null,
        updatedAt: Date.parse('2026-12-16T10:00:00.000Z'),
        deleted: true,
        streamConsent: false,
        libraryMetaConsent: false,
      },
    });
    expect(deps.consent.reload).toHaveBeenCalled();
  });

  it('applies a configured addon row using the full configured URL hash and snapshot', async () => {
    const configuredUrl = 'https://example.com/config123/manifest.json';
    const configuredId = await addonIdFromUrl(configuredUrl);
    const configuredManifest = {
      id: 'my-addon',
      name: 'My Addon',
      version: '1.0.0',
      types: ['book'],
      catalogs: [{ type: 'book', id: 'main', name: 'Main catalog' }],
      resources: ['catalog', { name: 'meta', types: ['book'] }],
      behaviorHints: { configurable: true, configurationRequired: false },
      nexo: { configure: 'https://example.com/settings' },
    };
    const storage = storageOf();
    const deps = pullDeps([
      remote({ addonId: ADDON_ID, url: configuredUrl }),
      remote({
        addonId: configuredId,
        url: configuredUrl,
        manifestJson: configuredManifest,
        updatedAt: '2026-12-16T10:00:00.000Z',
      }),
    ]);

    const applied = await pullAddons('u1', {
      sync: deps.sync,
      storage,
      invoke: deps.invoke,
      consent: deps.consent,
      onApplied: deps.onApplied,
    });

    expect(applied).toBe(1);
    const applyCall = deps.calls.find((call) => call.command === 'applyRemoteAddon');
    expect(applyCall?.args).toEqual({
      addon: {
        addonId: configuredId,
        url: configuredUrl,
        manifestJson: JSON.stringify(configuredManifest),
        enabled: true,
        position: 3,
        addedAt: null,
        updatedAt: Date.parse('2026-12-16T10:00:00.000Z'),
        deleted: false,
        streamConsent: true,
        libraryMetaConsent: false,
      },
    });
  });

  it('ignores rows with hash mismatch, non-HTTPS url, or invalid manifest', async () => {
    const storage = storageOf();
    const deps = pullDeps([
      remote({ addonId: '0000000000000000' }),
      remote({ url: 'http://example.com/manifest.json' }),
      remote({ manifestJson: { nope: true } }),
      remote({ manifestJson: ['array'] }),
    ]);

    const applied = await pullAddons('u1', {
      sync: deps.sync,
      storage,
      invoke: deps.invoke,
      consent: deps.consent,
      onApplied: deps.onApplied,
    });

    expect(applied).toBe(0);
    expect(deps.calls.some((c) => c.command === 'applyRemoteAddon')).toBe(false);
    expect(deps.consent.reload).not.toHaveBeenCalled();
  });

  it('is a no-op when the sync object returns null (gated session)', async () => {
    const storage = storageOf();
    const calls: string[] = [];
    const applied = await pullAddons('u1', {
      sync: { fetchChangesSince: vi.fn(async () => null) },
      storage,
      invoke: (async (command: string) => {
        calls.push(command);
        return [];
      }) as unknown as (command: string, args?: Record<string, unknown>) => Promise<unknown>,
    });
    expect(applied).toBe(0);
    expect(calls).toEqual([]);
  });

  it('passes the cursor minus the overlap as the since argument', async () => {
    const storage = storageOf({ [addonCursorKey('u1')]: '2026-12-16T10:00:10.000Z' });
    const deps = pullDeps([]);
    await pullAddons('u1', {
      sync: deps.sync,
      storage,
      invoke: deps.invoke,
      consent: deps.consent,
      onApplied: deps.onApplied,
    });
    expect(deps.sync.fetchChangesSince).toHaveBeenCalledWith('2026-12-16T10:00:05.000Z');
    expect(addonPullSince(null)).toBe(new Date(0).toISOString());
    expect(addonPullSince('bad')).toBe(new Date(0).toISOString());
  });
});

describe('backfillAddons first-sync reconciliation', () => {
  it('enqueues installed rows with consent booleans once per account', async () => {
    const storage = storageOf();
    const addCoalesced = vi.fn(
      async (_entityType: string, _entityId: string, _operation: 'UPSERT', _payload: string) =>
        'id',
    );
    const add = vi.fn(
      async (
        _entityType: string,
        _entityId: string | null,
        _operation: 'UPSERT' | 'DELETE',
        _payload: string,
      ) => 'id',
    );
    const invoke = vi.fn(async (command: string) => {
      if (command === 'listInstalledAddons') {
        return [
          {
            id: 'addon-a',
            url: 'https://a.example/m.json',
            manifestJson: '{"id":"a"}',
            enabled: true,
            addedAt: 1000,
            position: 0,
            updatedAt: 1000,
          },
          {
            id: 'addon-b',
            url: 'https://b.example/m.json',
            manifestJson: '{"id":"b"}',
            enabled: false,
            addedAt: 2000,
            position: 1,
            updatedAt: 2000,
          },
        ];
      }
      if (command === 'listAddonConsents') {
        return [
          { addonId: 'addon-a', granted: true, updatedAt: 1 },
          { addonId: 'addon-a#library_meta', granted: true, updatedAt: 1 },
          { addonId: 'addon-b', granted: false, updatedAt: 1 },
        ];
      }
      return [];
    });

    const count = await backfillAddons('u1', {
      storage,
      invoke: invoke as unknown as (
        command: string,
        args?: Record<string, unknown>,
      ) => Promise<unknown>,
      dao: { addCoalesced, add },
      now: () => 9_000,
    });

    expect(count).toBe(2);
    expect(addCoalesced).toHaveBeenCalledTimes(2);
    expect(addCoalesced.mock.calls[0][0]).toBe('ADDON');
    expect(addCoalesced.mock.calls[0][1]).toBe('addon-a');
    expect(JSON.parse(String(addCoalesced.mock.calls[0][3]))).toEqual({
      userId: 'u1',
      addonId: 'addon-a',
      url: 'https://a.example/m.json',
      manifestJson: '{"id":"a"}',
      enabled: true,
      position: 0,
      streamConsent: true,
      libraryMetaConsent: true,
      updatedAt: new Date(1000).toISOString(),
      deletedAt: null,
    });
    expect(JSON.parse(String(addCoalesced.mock.calls[1][3]))).toMatchObject({
      addonId: 'addon-b',
      streamConsent: false,
      libraryMetaConsent: false,
      updatedAt: new Date(2000).toISOString(),
    });

    const second = await backfillAddons('u1', {
      storage,
      invoke: invoke as unknown as (
        command: string,
        args?: Record<string, unknown>,
      ) => Promise<unknown>,
      dao: { addCoalesced, add },
    });
    expect(second).toBe(0);
    expect(addCoalesced).toHaveBeenCalledTimes(2);
    expect(storage.map.get('sync.addonBackfill.u1')).toBeDefined();
  });
});
