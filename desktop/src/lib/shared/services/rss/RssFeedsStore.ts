export type RssFeedEntry = {
  id: string;
  title: string;
  url: string;
  publishedAt: string | null;
  author: string | null;
  summary: string | null;
};

export type RssFeedDto = {
  feedUrl: string;
  title: string;
  siteUrl: string | null;
  description: string | null;
  entries: RssFeedEntry[];
};

export type SavedRssFeed = {
  id: string;
  url: string;
  title: string;
  siteUrl: string | null;
  addedAt: string;
  lastFetchedAt: string | null;
};

export type StorageLike = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;

export const RSS_FEEDS_STORAGE_KEY = 'nexo.rss.feeds.v1';
const MAX_SAVED_FEEDS = 50;

function resolveStorage(explicit?: StorageLike | null): StorageLike | null {
  if (explicit !== undefined) return explicit;
  try {
    if (
      typeof globalThis !== 'undefined' &&
      'localStorage' in globalThis &&
      globalThis.localStorage
    ) {
      return globalThis.localStorage;
    }
  } catch {
    // Storage access can throw in restricted contexts.
  }
  return null;
}

function normalizeFeedUrl(raw: string): string {
  const trimmed = raw.trim();
  try {
    return new URL(trimmed).toString();
  } catch {
    return trimmed;
  }
}

function fallbackTitleFromUrl(url: string): string {
  try {
    const host = new URL(url).hostname.toLowerCase();
    return host.startsWith('www.') ? host.slice(4) : host;
  } catch {
    return url;
  }
}

function sanitizeStoredFeeds(raw: unknown): SavedRssFeed[] {
  if (!Array.isArray(raw)) return [];
  const seen = new Set<string>();
  const out: SavedRssFeed[] = [];
  for (const item of raw) {
    if (!item || typeof item !== 'object') continue;
    const candidate = item as Record<string, unknown>;
    const rawUrl = typeof candidate.url === 'string' ? candidate.url.trim() : '';
    if (!rawUrl) continue;
    const url = normalizeFeedUrl(rawUrl);
    if (seen.has(url)) continue;
    seen.add(url);
    const id = typeof candidate.id === 'string' && candidate.id.trim() ? candidate.id.trim() : url;
    const title =
      typeof candidate.title === 'string' && candidate.title.trim()
        ? candidate.title.trim()
        : fallbackTitleFromUrl(url);
    const siteUrl =
      typeof candidate.siteUrl === 'string' && candidate.siteUrl.trim()
        ? candidate.siteUrl.trim()
        : null;
    const addedAt =
      typeof candidate.addedAt === 'string' && candidate.addedAt.trim()
        ? candidate.addedAt.trim()
        : new Date().toISOString();
    const lastFetchedAt =
      typeof candidate.lastFetchedAt === 'string' && candidate.lastFetchedAt.trim()
        ? candidate.lastFetchedAt.trim()
        : null;
    out.push({ id, url, title, siteUrl, addedAt, lastFetchedAt });
    if (out.length >= MAX_SAVED_FEEDS) break;
  }
  return out;
}

export type RssFeedsStore = {
  listFeeds(): SavedRssFeed[];
  addFeed(input: {
    url: string;
    title?: string | null;
    siteUrl?: string | null;
    nowIso?: string;
  }): SavedRssFeed;
  removeFeed(urlOrId: string): boolean;
  markFetched(
    url: string,
    meta?: { title?: string | null; siteUrl?: string | null; fetchedAt?: string },
  ): SavedRssFeed | null;
  clear(): void;
};

export function createRssFeedsStore(storageOverride?: StorageLike | null): RssFeedsStore {
  const readAll = (): SavedRssFeed[] => {
    const storage = resolveStorage(storageOverride);
    if (!storage) return [];
    try {
      const raw = storage.getItem(RSS_FEEDS_STORAGE_KEY);
      if (!raw) return [];
      return sanitizeStoredFeeds(JSON.parse(raw));
    } catch {
      return [];
    }
  };

  const writeAll = (feeds: SavedRssFeed[]): void => {
    const storage = resolveStorage(storageOverride);
    if (!storage) return;
    try {
      storage.setItem(RSS_FEEDS_STORAGE_KEY, JSON.stringify(feeds.slice(0, MAX_SAVED_FEEDS)));
    } catch {
      // Ignore quota / private-mode write errors.
    }
  };

  return {
    listFeeds(): SavedRssFeed[] {
      return readAll();
    },

    addFeed(input): SavedRssFeed {
      const normalizedUrl = normalizeFeedUrl(input.url);
      const now = input.nowIso ?? new Date().toISOString();
      const title = input.title?.trim() || fallbackTitleFromUrl(normalizedUrl);
      const siteUrl = input.siteUrl?.trim() || null;

      const feeds = readAll();
      const existingIndex = feeds.findIndex((f) => f.url === normalizedUrl);
      if (existingIndex !== -1) {
        const updated: SavedRssFeed = {
          ...feeds[existingIndex],
          title: input.title?.trim() || feeds[existingIndex].title,
          siteUrl: siteUrl ?? feeds[existingIndex].siteUrl,
          lastFetchedAt: now,
        };
        const next = [updated, ...feeds.filter((_, idx) => idx !== existingIndex)];
        writeAll(next);
        return updated;
      }

      const created: SavedRssFeed = {
        id: normalizedUrl,
        url: normalizedUrl,
        title,
        siteUrl,
        addedAt: now,
        lastFetchedAt: now,
      };
      writeAll([created, ...feeds].slice(0, MAX_SAVED_FEEDS));
      return created;
    },

    removeFeed(urlOrId: string): boolean {
      const trimmed = urlOrId.trim();
      if (!trimmed) return false;
      const normalized = normalizeFeedUrl(trimmed);
      const feeds = readAll();
      const next = feeds.filter(
        (f) => f.id !== trimmed && f.url !== trimmed && f.url !== normalized,
      );
      if (next.length === feeds.length) return false;
      writeAll(next);
      return true;
    },

    markFetched(url, meta): SavedRssFeed | null {
      const normalized = normalizeFeedUrl(url);
      const feeds = readAll();
      const index = feeds.findIndex((f) => f.url === normalized || f.url === url.trim());
      if (index === -1) return null;
      const updated: SavedRssFeed = {
        ...feeds[index],
        title: meta?.title?.trim() || feeds[index].title,
        siteUrl: meta?.siteUrl !== undefined ? meta.siteUrl?.trim() || null : feeds[index].siteUrl,
        lastFetchedAt: meta?.fetchedAt ?? new Date().toISOString(),
      };
      const next = feeds.map((f, idx) => (idx === index ? updated : f));
      writeAll(next);
      return updated;
    },

    clear(): void {
      const storage = resolveStorage(storageOverride);
      if (!storage) return;
      try {
        storage.removeItem(RSS_FEEDS_STORAGE_KEY);
      } catch {
        // Ignore storage errors.
      }
    },
  };
}

export const rssFeedsStore: RssFeedsStore = createRssFeedsStore();
