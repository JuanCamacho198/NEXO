import { describe, expect, it } from 'vitest';
import {
  RSS_FEEDS_STORAGE_KEY,
  createRssFeedsStore,
  type StorageLike,
} from '$lib/shared/services/rss/RssFeedsStore';

function createMemoryStorage(): StorageLike & { raw: Map<string, string> } {
  const raw = new Map<string, string>();
  return {
    raw,
    getItem(key: string): string | null {
      return raw.get(key) ?? null;
    },
    setItem(key: string, value: string): void {
      raw.set(key, value);
    },
    removeItem(key: string): void {
      raw.delete(key);
    },
  };
}

describe('RssFeedsStore', () => {
  it('adds, lists, deduplicates, updates, and removes feeds in localStorage', () => {
    const storage = createMemoryStorage();
    const store = createRssFeedsStore(storage);

    expect(store.listFeeds()).toEqual([]);

    const first = store.addFeed({
      url: 'https://quietcraft.substack.com/feed',
      title: 'Quiet Craft Weekly',
      siteUrl: 'https://quietcraft.substack.com/',
      nowIso: '2026-04-20T10:00:00Z',
    });
    expect(first.title).toBe('Quiet Craft Weekly');
    expect(store.listFeeds()).toHaveLength(1);

    const second = store.addFeed({
      url: 'https://systems.example.org/atom.xml',
      title: 'Rust Systems Journal',
      nowIso: '2026-04-21T10:00:00Z',
    });
    expect(second.url).toBe('https://systems.example.org/atom.xml');
    expect(store.listFeeds().map((f) => f.title)).toEqual([
      'Rust Systems Journal',
      'Quiet Craft Weekly',
    ]);

    // Re-adding the same feed URL deduplicates and refreshes metadata.
    const updated = store.addFeed({
      url: 'https://quietcraft.substack.com/feed',
      title: 'Quiet Craft (Updated)',
      nowIso: '2026-04-22T10:00:00Z',
    });
    expect(updated.title).toBe('Quiet Craft (Updated)');
    expect(store.listFeeds()).toHaveLength(2);
    expect(store.listFeeds()[0].title).toBe('Quiet Craft (Updated)');

    // markFetched updates title and lastFetchedAt without duplicating.
    const marked = store.markFetched('https://systems.example.org/atom.xml', {
      title: 'Systems Journal v2',
      fetchedAt: '2026-04-23T12:00:00Z',
    });
    expect(marked?.title).toBe('Systems Journal v2');
    expect(marked?.lastFetchedAt).toBe('2026-04-23T12:00:00Z');

    // removeFeed deletes the matching feed.
    expect(store.removeFeed('https://systems.example.org/atom.xml')).toBe(true);
    expect(store.removeFeed('https://missing.example.com/feed')).toBe(false);
    expect(store.listFeeds()).toHaveLength(1);

    store.clear();
    expect(store.listFeeds()).toEqual([]);
  });

  it('recovers gracefully from corrupt JSON in localStorage', () => {
    const storage = createMemoryStorage();
    storage.setItem(RSS_FEEDS_STORAGE_KEY, '{not-valid-json');
    const store = createRssFeedsStore(storage);

    expect(store.listFeeds()).toEqual([]);
    store.addFeed({ url: 'https://blog.example.com/rss.xml' });
    expect(store.listFeeds()).toHaveLength(1);
    expect(store.listFeeds()[0].title).toBe('blog.example.com');
  });
});
