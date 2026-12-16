/**
 * Torrent option gating + dedupe wiring (T8).
 *
 * Direct-file and external-page options keep their exact existing behavior.
 * Torrent options exist only when the addon holds `torrent` consent AND the
 * global master switch is on; the stream consent alone never exposes them.
 * Cross-addon torrents collapse by infoHash with contributors, and a
 * withdrawal hides the addon's torrents on the next resolve.
 */
import { describe, expect, it } from 'vitest';
import {
  createAddonClient,
  type AddonClient,
  type AddonDescriptor,
  type AddonManifestV3,
  type ResourceTransport,
  type StreamDelivery,
} from '@nexo/addon-protocol';
import {
  AddonFanoutCatalogProvider,
  EMPTY_ADDON_ACCESS,
  visibleStreamOptions,
} from '$lib/shared/services/addons/AddonCatalogProvider';
import {
  AddonConsentService,
  InMemoryAddonConsentStore,
} from '$lib/shared/services/addons/AddonConsent';
import { addonSource, type CatalogBook } from '$lib/shared/services/catalog/CatalogProvider';

const ADDON_A = 'aaaaaaaaaaaaaaaa';
const ADDON_B = 'bbbbbbbbbbbbbbbb';
const BOOK_ID = 'gutenberg:1342';
const BOOK: CatalogBook = {
  id: BOOK_ID,
  provider: addonSource(ADDON_A),
  title: 'Moby Dick',
  authors: ['Herman Melville'],
  coverUrl: null,
  languages: ['en'],
  subjects: ['sea'],
  downloadUrl: null,
};
const HASH = '8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70';
const HASH_UPPER = HASH.toUpperCase();
const OTHER_HASH = '1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b';

function streamManifest(id: string): AddonManifestV3 {
  return {
    id,
    version: '3.0.0',
    name: `Addon ${id}`,
    types: ['book'],
    catalogs: [],
    resources: [
      { name: 'meta', types: ['book'], idPrefixes: ['gutenberg:'] },
      { name: 'stream', types: ['book'], idPrefixes: ['gutenberg:'] },
    ],
  };
}

function descriptor(addonId: string, addedAt: number): AddonDescriptor {
  return {
    id: addonId,
    installUrl: `https://${addonId}.example/manifest.json`,
    addedAt,
    enabled: true,
    manifest: streamManifest(`org.example.${addonId}`),
  };
}

const ADDON_A_DESCRIPTOR = descriptor(ADDON_A, 100);
const ADDON_B_DESCRIPTOR = descriptor(ADDON_B, 300);

function addonClient(handler: (url: string) => unknown): AddonClient {
  const transport: ResourceTransport = async (url) => ({
    status: 200,
    body: handler(url),
  });
  return createAddonClient({ transport });
}

function consentService(): AddonConsentService {
  return new AddonConsentService(new InMemoryAddonConsentStore());
}

function providerWith(
  addons: AddonDescriptor[],
  client: AddonClient,
  options: {
    consent?: AddonConsentService;
    torrentConsent?: AddonConsentService;
    torrentMasterEnabled?: boolean | (() => boolean);
  },
): AddonFanoutCatalogProvider {
  return new AddonFanoutCatalogProvider({
    loadAddons: async () => addons,
    clientFor: () => client,
    ...options,
  });
}

function torrentEntry(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    name: 'Torrent option',
    title: 'Moby Dick · EPUB',
    infoHash: HASH,
    fileIdx: 2,
    fileMustInclude: 'moby-dick.epub',
    sources: [{ url: 'https://tracker-a.example/announce' }],
    behaviorHints: { accessType: 'public-domain', format: 'epub' },
    ...overrides,
  };
}

const DIRECT_ENTRY = {
  url: 'https://a.example/pd.epub',
  behaviorHints: { accessType: 'public-domain', format: 'epub' },
};
const EXTERNAL_ENTRY = {
  externalUrl: 'https://a.example/read',
  behaviorHints: { accessType: 'borrow' },
};

describe('visibleStreamOptions gate helper', () => {
  const streams: StreamDelivery[] = [
    {
      source: 'download',
      url: 'https://a.example/pd.epub',
      accessType: 'public-domain',
      format: 'epub',
      addonId: ADDON_A,
    },
    {
      source: 'external',
      url: 'https://a.example/read',
      accessType: 'borrow',
      format: 'epub',
      addonId: ADDON_A,
    },
    {
      source: 'torrent',
      infoHash: HASH,
      accessType: 'public-domain',
      format: 'epub',
      sources: [],
      addonId: ADDON_A,
    },
    {
      source: 'torrent',
      infoHash: OTHER_HASH,
      accessType: 'borrow',
      format: 'pdf',
      sources: [],
      addonId: ADDON_B,
    },
  ];
  const consentA = (id: string): boolean => id === ADDON_A;

  it('master off + no consent hides every torrent, keeps direct/external', () => {
    expect(visibleStreamOptions(streams).map((s) => s.source)).toEqual(['download', 'external']);
    expect(
      visibleStreamOptions(streams, {
        torrentMasterEnabled: false,
        hasTorrentConsent: () => true,
      }).map((s) => s.source),
    ).toEqual(['download', 'external']);
  });

  it('consent only (master off) still hides torrents', () => {
    expect(
      visibleStreamOptions(streams, {
        torrentMasterEnabled: false,
        hasTorrentConsent: consentA,
      }).map((s) => s.source),
    ).toEqual(['download', 'external']);
  });

  it('master only (no per-addon consent) hides torrents', () => {
    expect(
      visibleStreamOptions(streams, { torrentMasterEnabled: true }).map((s) => s.source),
    ).toEqual(['download', 'external']);
    expect(
      visibleStreamOptions(streams, {
        torrentMasterEnabled: true,
        hasTorrentConsent: () => false,
      }).map((s) => s.source),
    ).toEqual(['download', 'external']);
  });

  it('both master on and per-addon consent exposes only that addon torrent', () => {
    const visible = visibleStreamOptions(streams, {
      torrentMasterEnabled: true,
      hasTorrentConsent: consentA,
    });
    expect(visible.map((s) => s.source)).toEqual(['download', 'external', 'torrent']);
    expect(visible.at(-1)).toMatchObject({ addonId: ADDON_A, infoHash: HASH });
  });

  it('both flags on for every addon exposes all options in original order', () => {
    expect(
      visibleStreamOptions(streams, {
        torrentMasterEnabled: true,
        hasTorrentConsent: () => true,
      }).map((s) => s.source),
    ).toEqual(['download', 'external', 'torrent', 'torrent']);
  });

  it('a torrent without an addonId fails closed even when both flags are on', () => {
    const orphans: StreamDelivery[] = [
      { source: 'torrent', infoHash: HASH, accessType: 'unknown', format: 'epub', sources: [] },
    ];
    expect(
      visibleStreamOptions(orphans, { torrentMasterEnabled: true, hasTorrentConsent: () => true }),
    ).toEqual([]);
  });
});

describe('AddonFanoutCatalogProvider torrent options', () => {
  it('keeps direct and external options exactly as before when torrents are hidden', async () => {
    const streamConsent = consentService();
    await streamConsent.grant(ADDON_A);
    const client = addonClient(() => ({
      streams: [DIRECT_ENTRY, EXTERNAL_ENTRY, torrentEntry()],
    }));
    const provider = providerWith([ADDON_A_DESCRIPTOR], client, {
      consent: streamConsent,
      torrentConsent: streamConsent,
      torrentMasterEnabled: true,
    });
    const resolution = await provider.resolveAddonAccess(BOOK);
    expect(resolution.options).toEqual([
      {
        group: 'FREE',
        titleKey: 'discover.accessOpen',
        url: 'https://a.example/pd.epub',
        opensInApp: false,
        accessType: 'public-domain',
        label: 'EPUB',
        downloadable: true,
      },
      {
        group: 'SUBSCRIBE',
        titleKey: 'discover.accessOpen',
        url: 'https://a.example/read',
        opensInApp: false,
        accessType: 'borrow',
        externalUrl: 'https://a.example/read',
        label: 'EPUB',
        downloadable: false,
      },
    ]);
    expect(resolution.torrentOptions).toBeUndefined();
    expect(resolution.canDownloadInApp).toBe(true);
    expect(resolution.downloadUrl).toBe('https://a.example/pd.epub');
  });

  it('a torrent grant alone with master off hides torrents', async () => {
    const consent = consentService();
    await consent.grant(ADDON_A);
    await consent.grantTorrent(ADDON_A);
    const client = addonClient(() => ({ streams: [torrentEntry()] }));
    const provider = providerWith([ADDON_A_DESCRIPTOR], client, {
      consent,
      torrentConsent: consent,
      // master switch omitted ⇒ default off
    });
    const resolution = await provider.resolveAddonAccess(BOOK);
    expect(resolution.options).toEqual([]);
    expect(resolution.torrentOptions).toBeUndefined();
  });

  it('stream consent alone with master on hides torrents', async () => {
    const consent = consentService();
    await consent.grant(ADDON_A);
    const client = addonClient(() => ({ streams: [torrentEntry()] }));
    const provider = providerWith([ADDON_A_DESCRIPTOR], client, {
      consent,
      torrentConsent: consent,
      torrentMasterEnabled: true,
    });
    const resolution = await provider.resolveAddonAccess(BOOK);
    expect(resolution.options).toEqual([]);
    expect(resolution.torrentOptions).toBeUndefined();
  });

  it('master on + stream + torrent consent exposes the validated torrent option', async () => {
    const consent = consentService();
    await consent.grant(ADDON_A);
    await consent.grantTorrent(ADDON_A);
    const client = addonClient(() => ({ streams: [DIRECT_ENTRY, torrentEntry()] }));
    const provider = providerWith([ADDON_A_DESCRIPTOR], client, {
      consent,
      torrentConsent: consent,
      torrentMasterEnabled: () => true,
    });
    const resolution = await provider.resolveAddonAccess(BOOK);
    expect(resolution.torrentOptions).toEqual([
      {
        source: 'torrent',
        addonId: ADDON_A,
        infoHash: HASH,
        name: 'Torrent option',
        title: 'Moby Dick · EPUB',
        accessType: 'public-domain',
        format: 'epub',
        formatHint: 'epub',
        fileIdx: 2,
        fileMustInclude: 'moby-dick.epub',
        sources: ['https://tracker-a.example/announce'],
        contributors: [ADDON_A],
      },
    ]);
    expect(resolution.options.map((option) => option.url)).toEqual(['https://a.example/pd.epub']);
  });

  it('collapses the same infoHash across addons, unions sources and keeps contributors', async () => {
    const consent = consentService();
    for (const id of [ADDON_A, ADDON_B]) {
      await consent.grant(id);
      await consent.grantTorrent(id);
    }
    const client = addonClient((url) =>
      url.includes('a.example')
        ? {
            streams: [
              torrentEntry({
                name: 'Early torrent',
                infoHash: HASH_UPPER,
                sources: [{ url: 'https://tracker-a.example/announce' }],
              }),
            ],
          }
        : {
            streams: [
              torrentEntry({
                name: 'Late torrent',
                behaviorHints: { accessType: 'purchase', format: 'pdf' },
                fileIdx: 9,
                fileMustInclude: 'other.pdf',
                sources: [{ url: 'https://tracker-b.example/announce' }],
              }),
            ],
          },
    );
    const provider = providerWith([ADDON_A_DESCRIPTOR, ADDON_B_DESCRIPTOR], client, {
      consent,
      torrentConsent: consent,
      torrentMasterEnabled: true,
    });
    const resolution = await provider.resolveAddonAccess(BOOK);
    expect(resolution.torrentOptions).toHaveLength(1);
    expect(resolution.torrentOptions?.[0]).toMatchObject({
      infoHash: HASH,
      addonId: ADDON_A,
      name: 'Early torrent',
      fileIdx: 2,
      sources: ['https://tracker-a.example/announce', 'https://tracker-b.example/announce'],
      contributors: [ADDON_A, ADDON_B],
    });
  });

  it('filters torrents per addon before dedupe so an unconsented addon is hidden entirely', async () => {
    const consent = consentService();
    await consent.grant(ADDON_A);
    await consent.grantTorrent(ADDON_A);
    await consent.grant(ADDON_B);
    await consent.grantTorrent(ADDON_B);
    await consent.revokeTorrent(ADDON_B);
    const client = addonClient((url) =>
      url.includes('a.example')
        ? { streams: [torrentEntry()] }
        : {
            streams: [
              torrentEntry({
                name: 'Unconsented Bource',
                sources: [{ url: 'https://tracker-b.example/announce' }],
              }),
              torrentEntry({ infoHash: OTHER_HASH }),
            ],
          },
    );
    const provider = providerWith([ADDON_A_DESCRIPTOR, ADDON_B_DESCRIPTOR], client, {
      consent,
      torrentConsent: consent,
      torrentMasterEnabled: true,
    });
    const resolution = await provider.resolveAddonAccess(BOOK);
    expect(resolution.torrentOptions).toHaveLength(1);
    expect(resolution.torrentOptions?.[0]?.sources).toEqual(['https://tracker-a.example/announce']);
    expect(resolution.torrentOptions?.[0]?.contributors).toEqual([ADDON_A]);
  });

  it('revoking torrent consent hides that addon’s options on the next resolve', async () => {
    const consent = consentService();
    await consent.grant(ADDON_A);
    await consent.grantTorrent(ADDON_A);
    const client = addonClient(() => ({ streams: [DIRECT_ENTRY, torrentEntry()] }));
    const provider = providerWith([ADDON_A_DESCRIPTOR], client, {
      consent,
      torrentConsent: consent,
      torrentMasterEnabled: true,
    });
    const before = await provider.resolveAddonAccess(BOOK);
    expect(before.torrentOptions).toHaveLength(1);
    await consent.revokeTorrent(ADDON_A);
    const after = await provider.resolveAddonAccess(BOOK);
    expect(after.torrentOptions).toBeUndefined();
    expect(after.options.map((option) => option.url)).toEqual(['https://a.example/pd.epub']);
  });

  it('keeps the legacy empty resolution shape when nothing is offered', async () => {
    const consent = consentService();
    await consent.grant(ADDON_A);
    await consent.grantTorrent(ADDON_A);
    const provider = providerWith(
      [ADDON_A_DESCRIPTOR],
      addonClient(() => ({ streams: [] })),
      { consent, torrentConsent: consent, torrentMasterEnabled: true },
    );
    expect(await provider.resolveAddonAccess(BOOK)).toEqual({
      ...EMPTY_ADDON_ACCESS,
      owned: false,
    });
  });
});
