import { describe, expect, it, vi } from 'vitest';
import {
  AddonRegistry,
  createAddonResourceTransport,
  type AddonFetchResult,
  type AddonRegistryStore,
  type AddonTransport,
  type RegistryStoreRow,
} from '$lib/shared/services/addons/AddonRegistry';
import {
  ADDON_RESPONSE_DEFAULT_TTL_MS,
  AddonResponseCache,
  cachePolicyForBody,
  defaultAddonResponseTtlMs,
} from '$lib/shared/services/addons/addonResponseCache';
import type { AddonManifestV3 } from '@nexo/addon-protocol';
const CATALOG_URL = 'https://addons.example/catalog/book/main.json';
function bytesOf(value: unknown): Uint8Array {
  return new TextEncoder().encode(JSON.stringify(value));
}
function responseOf(body: unknown, status = 200): AddonFetchResult {
  return { status, contentType: 'application/json', body: bytesOf(body) };
}
describe('addon response cache hints', () => {
  it('keeps the protocol default TTLs when no hints are present', () => {
    expect(defaultAddonResponseTtlMs(CATALOG_URL)).toBe(ADDON_RESPONSE_DEFAULT_TTL_MS.catalog);
    expect(defaultAddonResponseTtlMs('https://addons.example/meta/book/x.json')).toBe(
      ADDON_RESPONSE_DEFAULT_TTL_MS.meta,
    );
    expect(defaultAddonResponseTtlMs('https://addons.example/stream/book/x.json')).toBe(
      ADDON_RESPONSE_DEFAULT_TTL_MS.stream,
    );
    expect(cachePolicyForBody({ metas: [] }, 300_000)).toEqual({
      ttlMs: 300_000,
      staleWindowMs: 0,
    });
  });
  it('uses cacheMaxAge as the TTL and clamps oversized/invalid hints', () => {
    const policy = cachePolicyForBody({ cacheMaxAge: 60, staleRevalidate: 30 }, 300_000);
    expect(policy).toEqual({ ttlMs: 60_000, staleWindowMs: 30_000 });
    expect(cachePolicyForBody({ cacheMaxAge: 999_999, staleRevalidate: 999_999 }, 300_000)).toEqual(
      { ttlMs: 86_400_000, staleWindowMs: 86_400_000 },
    );
    expect(cachePolicyForBody({ cacheMaxAge: -1, staleRevalidate: 'x' }, 300_000)).toEqual({
      ttlMs: 300_000,
      staleWindowMs: 0,
    });
  });
  it('serves a cached response until the hint TTL expires', async () => {
    let clock = 1_000;
    const fetch = vi.fn(async () => responseOf({ metas: [], cacheMaxAge: 60 }));
    const transport = createAddonResourceTransport({ fetch, now: () => clock });
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    clock += 59_999;
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(fetch).toHaveBeenCalledTimes(1);
    clock += 2;
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(fetch).toHaveBeenCalledTimes(2);
  });
  it('bypasses the cache when cacheMaxAge is 0 and drops an existing entry', async () => {
    let clock = 2_000;
    let body: unknown = { metas: [], cacheMaxAge: 0 };
    const fetch = vi.fn(async () => responseOf(body));
    const transport = createAddonResourceTransport({ fetch, now: () => clock });
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(fetch).toHaveBeenCalledTimes(2);

    body = { metas: [], cacheMaxAge: 60 };
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(fetch).toHaveBeenCalledTimes(3);
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(fetch).toHaveBeenCalledTimes(3);
    clock += 60_001;
    body = { metas: [], cacheMaxAge: 0 };
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(fetch).toHaveBeenCalledTimes(4);
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(fetch).toHaveBeenCalledTimes(5);
  });
  it('serves stale immediately during staleRevalidate and refreshes once in the background', async () => {
    let clock = 3_000;
    let resolveRefresh!: (value: AddonFetchResult) => void;
    const refresh = new Promise<AddonFetchResult>((resolve) => {
      resolveRefresh = resolve;
    });
    const oldBody = { metas: [], cacheMaxAge: 10, staleRevalidate: 30, tag: 'old' };
    const newBody = { metas: [], cacheMaxAge: 10, tag: 'new' };
    let calls = 0;
    const fetch: AddonTransport = async () => {
      calls += 1;
      if (calls === 1) return responseOf(oldBody);
      return refresh;
    };
    const transport = createAddonResourceTransport({ fetch, now: () => clock });
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    clock += 10_001; // stale: age in (ttl, ttl+stale]
    const first = await transport(CATALOG_URL, { timeoutMs: 1_000 });
    const second = await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(first.body).toMatchObject({ tag: 'old' });
    expect(second.body).toMatchObject({ tag: 'old' });
    await vi.waitFor(() => expect(calls).toBe(2));
    expect(calls).toBe(2);
    resolveRefresh(responseOf(newBody));
    await vi.waitFor(async () => {
      const next = await transport(CATALOG_URL, { timeoutMs: 1_000 });
      expect(next.body).toEqual(newBody);
    });
    expect(calls).toBe(2);
  });
  it('keeps serving stale when the background refresh fails, then misses past the window', async () => {
    let clock = 4_000;
    const oldBody = { metas: [], cacheMaxAge: 10, staleRevalidate: 30, tag: 'old' };
    const failing = { metas: [], cacheMaxAge: 10, tag: 'failure' };
    let calls = 0;
    const fetch: AddonTransport = async () => {
      calls += 1;
      if (calls === 1) return responseOf(oldBody);
      if (calls === 2) throw new Error('refresh down');
      if (calls === 3) return responseOf(failing, 503);
      return responseOf(failing, 503);
    };
    const transport = createAddonResourceTransport({ fetch, now: () => clock });
    await transport(CATALOG_URL, { timeoutMs: 1_000 });
    clock += 10_001;
    const stale = await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(stale.body).toMatchObject({ tag: 'old' });
    await vi.waitFor(() => expect(calls).toBe(2));
    await new Promise((resolve) => setTimeout(resolve, 0));
    clock += 5_000;
    const stillStale = await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(stillStale.body).toMatchObject({ tag: 'old' });
    await vi.waitFor(() => expect(calls).toBe(3));
    clock += 30_001; // past ttl + staleRevalidate
    const missed = await transport(CATALOG_URL, { timeoutMs: 1_000 });
    expect(missed).toEqual({ status: 503, body: undefined });
    expect(calls).toBe(4);
  });
  it('propagates an error when a miss cannot be fetched', async () => {
    let clock = 5_000;
    const fetch: AddonTransport = async () => {
      throw new Error('network down');
    };
    const transport = createAddonResourceTransport({ fetch, now: () => clock });
    await expect(transport(CATALOG_URL, { timeoutMs: 1_000 })).rejects.toThrow('network down');
  });
  it('exposes fresh/stale/miss lookup boundaries on AddonResponseCache', () => {
    let clock = 100;
    const cache = new AddonResponseCache<{ value: string }>({ now: () => clock });
    cache.set('k', { value: 'v' }, 100, 50);
    clock = 199;
    expect(cache.lookup('k')?.state).toBe('fresh');
    clock = 200;
    expect(cache.lookup('k')?.state).toBe('stale');
    clock = 250;
    expect(cache.lookup('k')).toBeNull();
  });
  it('honors cache hints through the registry addon client (protocol item cache bypassed)', async () => {
    let clock = 6_000;
    const manifest: AddonManifestV3 = {
      id: 'org.example.cached',
      version: '3.0.0',
      name: 'Cached',
      types: ['book'],
      catalogs: [
        {
          type: 'book',
          id: 'main',
          name: 'Main',
          extra: [{ name: 'search' }],
        },
      ],
      resources: [{ name: 'catalog' }, { name: 'meta', types: ['book'] }],
    };
    const row: RegistryStoreRow = {
      id: 'aaaaaaaaaaaaaaaa',
      url: 'https://a.example/manifest.json',
      manifestJson: JSON.stringify(manifest),
      enabled: true,
      addedAt: 1,
      position: 0,
      updatedAt: 1,
    };
    const store: AddonRegistryStore = {
      async listInstalled() {
        return [row];
      },
      async upsert() {},
      async setEnabled() {},
      async uninstall() {},
    };
    let hints = 0;
    const fetch = vi.fn(async () =>
      responseOf({
        metas: [{ id: 'gutenberg:1', type: 'book', name: 'Book' }],
        cacheMaxAge: hints,
      }),
    );
    const registry = new AddonRegistry({
      store,
      resourceTransport: createAddonResourceTransport({ fetch, now: () => clock }),
      now: () => clock,
    });
    const [descriptor] = await registry.listDescriptors();
    const client = registry.addonClient('aaaaaaaaaaaaaaaa');
    hints = 0;
    await client.searchCatalog([descriptor!], { catalogId: 'main', extra: { search: 'a' } });
    await client.searchCatalog([descriptor!], { catalogId: 'main', extra: { search: 'a' } });
    expect(fetch).toHaveBeenCalledTimes(2);
    hints = 120;
    await client.searchCatalog([descriptor!], { catalogId: 'main', extra: { search: 'b' } });
    await client.searchCatalog([descriptor!], { catalogId: 'main', extra: { search: 'b' } });
    expect(fetch).toHaveBeenCalledTimes(3);
  });
});
