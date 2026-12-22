/**
 * LiveCatalogProvider — desktop composition seam for Discover: the composite
 * rebuilds from installed addon rows whenever the registry mutates, so
 * install/enable/disable/uninstall change the active source set immediately,
 * and rows are re-read after restart (design A1/A4 wiring; no Discover UI
 * changes needed — DiscoverDomainState just consumes this provider).
 *
 * Installed addons are served by ONE `AddonFanoutCatalogProvider`: the v3
 * router decides which addons answer a catalog request, each addon answers
 * through its memoized protocol client, and the pages union in install order.
 * A failing addon becomes a non-blocking notice instead of an empty screen.
 */
import { get } from 'svelte/store';

import type { AddonFailure } from '@nexo/addon-protocol';
import {
  CompositeCatalogProvider,
  defaultCatalogProviders,
  type CatalogProviderSupplier,
} from './CompositeCatalogProvider';
import { PersistentDiscoverCache, TauriDiscoverCachePort, topicCacheKey } from './DiscoverCache';
import {
  BUILTIN_GUTENDEX,
  type CatalogBook,
  type CatalogFeaturedSort,
  type CatalogFilterOptions,
  type CatalogProvider,
  type CatalogSource,
  type CatalogSourceInfo,
  type DetailRequestOptions,
  type PagedResult,
} from './CatalogProvider';
import type { AddonAccessResolution } from './CatalogProvider';
import { isCatalogItem } from '$lib/shared/books/catalogItem';
import { googleBooksKeyFromEnv } from './BuiltInCatalogProviders';
import { resolveDownloadUrl } from './mappers';
import { AddonRegistry, getAddonRegistry } from '../addons/AddonRegistry';
import { AddonFanoutCatalogProvider } from '../addons/AddonCatalogProvider';
import { addonConsent } from '../addons/AddonConsent';
import { hydrateTorrentMasterSwitch, isTorrentMasterEnabled } from '../addons/torrentSettings';
import { bindBackendTorrentTransferController } from '../addons/torrentTransfers';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import type { LibraryPort } from '$lib/shared/ports/LibraryPort';
import { i18n } from '$lib/shared/i18n';
import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
import { topicEntriesFor } from '$lib/features/discover/railRotation';
import { DISCOVER_TOPIC_RAIL_COUNT } from '$lib/features/discover/railPlan';

// Slice 7 single-state-source: the live composite listens on the SHARED
// registry instance (the same one the addons singleton mutates), so screen
// install/enable/disable/uninstall drive the existing invalidation below.
const registry: AddonRegistry = getAddonRegistry();

/**
 * Production Discover cache: an in-memory mirror over the durable
 * `discover_cache` table (best-effort write-through; preload is bounded to the
 * feature-owned keys below). Constructed once so every composite rebuild shares
 * one mirror — this is what makes rail caching real in production instead of
 * test-only.
 */
export const discoverCache = new PersistentDiscoverCache(new TauriDiscoverCachePort());

/**
 * Deterministic startup preload for the topic rails: exactly the current day's
 * two page-1 keys (`DISCOVER_TOPIC_RAIL_COUNT`), one per rotating topic shelf,
 * all under Gutendex, all in the `t:` topic namespace the rail actually reads.
 * Warming `p:` keys would seed durable rows nothing in the shipping app reads —
 * the topic rail resolves through `topic()`, never `searchSource()`.
 * The rotation terms are the only enumerable rail queries, so this stays two
 * keys and disk growth remains bounded. The Gutendex popular and Standard Ebooks
 * shelves are deliberately not preloaded: they are one unpaged feed each, already
 * warmed by the rail itself. Google Books is no longer preloaded at all: it
 * stopped being a rail source.
 * Reads stay fresh-only — preloading only makes an already-valid page reachable
 * sooner.
 */
export function discoverPreloadPageKeys(now: Date = new Date()): readonly string[] {
  return topicEntriesFor(now, DISCOVER_TOPIC_RAIL_COUNT).map((entry) =>
    topicCacheKey(BUILTIN_GUTENDEX, entry.term, 1),
  );
}

/**
 * Addons already reported this session. A dead addon keeps failing every
 * search; the user is told once, not once per keystroke.
 */
const reportedAddonFailures = new Set<string>();

/** Non-blocking notice for addon failures: the healthy results still render. */
function surfaceAddonFailures(failures: readonly AddonFailure[]): void {
  const unreported = failures.filter((failure) => !reportedAddonFailures.has(failure.addonId));
  if (unreported.length === 0) return;
  for (const failure of unreported) reportedAddonFailures.add(failure.addonId);
  pushToast('error', i18n.t(get(i18n.locale), 'addons.search.unavailable'));
}

/** Best-effort mirror seeding: an unseeded cache is a miss, never an error. */
async function preloadAuthorRailPages(): Promise<void> {
  try {
    await discoverCache.preload([], discoverPreloadPageKeys());
  } catch {
    // Unseeded is not broken: the first rail read simply refetches.
  }
}

/** Local catalog, for the "do I already own this?" question. */
const library: LibraryPort = new TauriLibraryAdapter();

/**
 * True when a book row already carries this addon item id, so the read sheet
 * flags it instead of downloading it twice. Older Discover downloads used the
 * catalog id as the row id, so that counts too. A library read failure is "not
 * owned": the flag is an optimization, never a gate on the resolve.
 */
async function isOwnedSourceItem(sourceItemId: string): Promise<boolean> {
  try {
    const books = await library.listBooks();
    return books.some((book) => isCatalogItem(book, sourceItemId));
  } catch {
    return false;
  }
}

/**
 * One composite per rebuild: built-ins and the curated bundle first, then the
 * installed addons, then the v3 addon fan-out provider.
 *
 * A per-row provider and the fan-out can both answer one addon today: the
 * per-row provider owns the consent-gated resolve and the templated routes,
 * while the fan-out reads every payload through its `nexo.shape` adapter
 * (`legacy-v2` included). Their results merge by title and author, so one book
 * is never listed twice.
 *
 * Google Books is registered only when `VITE_GOOGLE_BOOKS_KEY` is non-blank; a
 * blank key omits the provider and the app keeps working on Gutendex + OL.
 */
async function buildComposite(): Promise<CompositeCatalogProvider> {
  const rows = await registry.listInstalled();
  const reportHealth = (addonId: string, ok: boolean, errorCode: string | null): void => {
    if (ok) void registry.markAddonOk(addonId);
    else void registry.markAddonError(addonId, errorCode ?? 'ADDON_ERROR');
  };
  const addons = new AddonFanoutCatalogProvider({
    loadAddons: () => registry.listDescriptors(),
    clientFor: (addonId) => registry.addonClient(addonId),
    onFailure: surfaceAddonFailures,
    onAddonHealth: reportHealth,
    // `stream` is the one consent-gated resource; the same per-addon gate the
    // v2 adapters receive, so a grant covers both paths for one addon.
    consent: addonConsent,
    // Torrent options need the separate `torrent` scope AND the persisted
    // master switch. The getter is read at resolve time, so toggling the
    // master switch (T9) gates live without rebuilding the composite; the
    // cache is fail-closed off until the persisted setting hydrates.
    torrentConsent: addonConsent,
    torrentMasterEnabled: isTorrentMasterEnabled,
    isOwned: isOwnedSourceItem,
  });
  // `listSources` is a synchronous port method, so the roster is loaded once
  // per build; a registry mutation rebuilds the whole composite.
  await addons.ready();
  const providers: CatalogProvider[] = [
    ...defaultCatalogProviders(
      rows,
      undefined,
      googleBooksKeyFromEnv(),
      addonConsent,
      reportHealth,
    ),
    addons,
  ];
  return new CompositeCatalogProvider(providers, { cache: discoverCache });
}

function createLiveSupplier(): CatalogProviderSupplier {
  let current: Promise<CompositeCatalogProvider> | null = null;
  let built: CompositeCatalogProvider | null = null;
  let generation = 0;
  return {
    current(): Promise<CompositeCatalogProvider> {
      const gen = generation;
      return (current ??= buildComposite().then(async (composite) => {
        if (gen === generation) built = composite;
        // Every rebuild re-runs the preload, so addon changes re-seed the mirror.
        await preloadAuthorRailPages();
        return composite;
      }));
    },
    peek(): CompositeCatalogProvider | null {
      return built;
    },
    invalidate(): void {
      generation += 1;
      current = null;
      built = null;
    },
  };
}

const supplier: CatalogProviderSupplier = createLiveSupplier();
registry.onChanged(() => supplier.invalidate());
// Hydrate the persisted torrent master switch once at startup. Fail-closed:
// until this resolves, `isTorrentMasterEnabled()` answers false.
void hydrateTorrentMasterSwitch();
// T11: bind the backend torrent transfer controller so master-switch-off and
// per-addon consent withdrawals stop NEXO-started transfers, replaying any
// withdrawal queued while no controller was bound.
void bindBackendTorrentTransferController();

class LiveCatalogProvider implements CatalogProvider {
  constructor(private readonly supplier: CatalogProviderSupplier) {}

  search(query: string, page: number, filters?: CatalogFilterOptions): Promise<PagedResult> {
    return supplier.current().then((c) => c.search(query, page, filters));
  }

  getDetails(id: string, opts?: DetailRequestOptions): Promise<CatalogBook> {
    return supplier.current().then((c) => c.getDetails(id, opts));
  }

  featured(
    sort: CatalogFeaturedSort,
    limit: number,
    filters?: CatalogFilterOptions,
  ): Promise<PagedResult> {
    return supplier.current().then((c) => c.featured(sort, limit, filters));
  }

  supportsFeatured(sort: CatalogFeaturedSort): boolean {
    return supplier.peek()?.supportsFeatured(sort) ?? false;
  }

  topic(term: string, page: number, filters?: CatalogFilterOptions): Promise<PagedResult> {
    return supplier.current().then((c) => c.topic(term, page, filters));
  }

  supportsTopic(): boolean {
    return supplier.peek()?.supportsTopic() ?? false;
  }

  searchSource(
    sourceId: CatalogSource,
    query: string,
    page: number,
    filters?: CatalogFilterOptions,
  ): Promise<PagedResult> {
    return supplier.current().then((c) => c.searchSource(sourceId, query, page, filters));
  }

  resolveDownloadUrl(formats: Record<string, string>, preferEpub: boolean): string {
    return resolveDownloadUrl(formats, preferEpub);
  }

  resolveAddonAccess(book: CatalogBook): Promise<AddonAccessResolution> {
    return supplier.current().then((c) => c.resolveAddonAccess(book));
  }

  resolveBookAuthorities(book: CatalogBook): Promise<CatalogBook> {
    return supplier.current().then((c) => c.resolveBookAuthorities(book));
  }

  listSources(): CatalogSourceInfo[] {
    return supplier.peek()?.listSources() ?? [];
  }
}

export const liveCatalogProvider: CatalogProvider = new LiveCatalogProvider(supplier);
