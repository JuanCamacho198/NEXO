import { describe, expect, it } from 'vitest';

import {
  createAddonClient,
  type AddonManifestV3,
  type ResourceTransport,
} from '@nexo/addon-protocol';
import { AddonFanoutCatalogProvider } from '$lib/shared/services/addons/AddonCatalogProvider';
import {
  AddonConsentService,
  InMemoryAddonConsentStore,
} from '$lib/shared/services/addons/AddonConsent';
import { AddonRegistry, type RegistryStoreRow } from '$lib/shared/services/addons/AddonRegistry';
import type { CatalogBook } from '$lib/shared/services/catalog/CatalogProvider';

const ADDON_A = 'aaaaaaaaaaaaaaaa';
const ADDON_B = 'bbbbbbbbbbbbbbbb';
const BOOK: CatalogBook = {
  id: 'gutenberg:1342',
  provider: 'addon:aaaaaaaaaaaaaaaa',
  title: 'Moby Dick',
  authors: ['Herman Melville'],
  coverUrl: null,
  languages: ['en'],
  subjects: ['sea'],
  downloadUrl: null,
};

function manifest(name: string): AddonManifestV3 {
  return {
    id: name,
    version: '3.0.0',
    name,
    types: ['book'],
    catalogs: [],
    resources: [
      { name: 'meta', types: ['book'], idPrefixes: ['gutenberg:'] },
      { name: 'stream', types: ['book'], idPrefixes: ['gutenberg:'] },
    ],
  };
}

function fakeStore(rows: RegistryStoreRow[]) {
  const state = rows.map((row) => ({ ...row }));
  return {
    async listInstalled() {
      return state
        .map((row) => ({ ...row }))
        .sort((a, b) =>
          a.position !== b.position ? a.position - b.position : a.id < b.id ? -1 : 1,
        );
    },
    async upsert(row: RegistryStoreRow) {
      const existing = state.find((candidate) => candidate.id === row.id);
      if (existing) existing.manifestJson = row.manifestJson;
      else state.push({ ...row });
    },
    async setEnabled(id: string, enabled: boolean, updatedAt: number) {
      const row = state.find((candidate) => candidate.id === id);
      if (row) {
        row.enabled = enabled;
        row.updatedAt = updatedAt;
      }
    },
    async uninstall(id: string) {
      const index = state.findIndex((candidate) => candidate.id === id);
      if (index >= 0) state.splice(index, 1);
    },
    async setPositions(orderedIds: string[], updatedAt: number) {
      const affected: RegistryStoreRow[] = [];
      orderedIds.forEach((id, index) => {
        const row = state.find((candidate) => candidate.id === id);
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

function clientReturning(streams: unknown) {
  const transport: ResourceTransport = async () => ({ status: 200, body: { streams } });
  return createAddonClient({ transport });
}

function providerFor(
  registry: AddonRegistry,
  urls: Record<string, string>,
  access: Record<string, string>,
  consent: AddonConsentService,
) {
  return new AddonFanoutCatalogProvider({
    loadAddons: () => registry.listDescriptors(),
    clientFor: (addonId) =>
      clientReturning([
        {
          name: addonId,
          url: urls[addonId as keyof typeof urls],
          behaviorHints: {
            accessType: access[addonId as keyof typeof access],
            format: 'epub',
          },
        },
      ]),
    consent,
  });
}

function row(id: string, position: number): RegistryStoreRow {
  return {
    id,
    url: `https://${id === ADDON_A ? 'a' : 'b'}.example/manifest.json`,
    manifestJson: JSON.stringify(manifest(id === ADDON_A ? 'org.example.a' : 'org.example.b')),
    enabled: true,
    addedAt: position === 0 ? 1000 : 2000,
    position,
    updatedAt: 1000,
  };
}

async function consentFor(ids: string[]) {
  const consent = new AddonConsentService(new InMemoryAddonConsentStore());
  for (const id of ids) await consent.grant(id);
  return consent;
}

describe('addon priority ordering in catalog/stream fan-out', () => {
  it('orders equal-access/format stream options by local position after reorder', async () => {
    const registry = new AddonRegistry({ store: fakeStore([row(ADDON_A, 0), row(ADDON_B, 1)]) });
    const urls = {
      [ADDON_A]: 'https://a.example/pd.epub',
      [ADDON_B]: 'https://b.example/pd.epub',
    };
    const access = { [ADDON_A]: 'public-domain', [ADDON_B]: 'public-domain' };
    const consent = await consentFor([ADDON_A, ADDON_B]);

    const first = await providerFor(registry, urls, access, consent).resolveAddonAccess(BOOK);
    expect(first.options.map((option) => option.url)).toEqual([urls[ADDON_A], urls[ADDON_B]]);

    await registry.reorderAddon(ADDON_B, 'up');
    const second = await providerFor(registry, urls, access, consent).resolveAddonAccess(BOOK);
    expect(second.options.map((option) => option.url)).toEqual([urls[ADDON_B], urls[ADDON_A]]);
  });

  it('keeps accessType ordering ahead of addon priority', async () => {
    const registry = new AddonRegistry({ store: fakeStore([row(ADDON_A, 0), row(ADDON_B, 1)]) });
    const urls = {
      [ADDON_A]: 'https://a.example/pd.epub',
      [ADDON_B]: 'https://b.example/buy.epub',
    };
    const access = { [ADDON_A]: 'public-domain', [ADDON_B]: 'purchase' };
    const consent = await consentFor([ADDON_A, ADDON_B]);
    await registry.reorderAddon(ADDON_B, 'up');
    const resolution = await providerFor(registry, urls, access, consent).resolveAddonAccess(BOOK);
    expect(resolution.options.map((option) => option.url)).toEqual([urls[ADDON_A], urls[ADDON_B]]);
  });
});
