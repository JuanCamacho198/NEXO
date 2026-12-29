// @vitest-environment jsdom
import { describe, expect, it, vi } from 'vitest';
import {
  CustomOpdsDataSource,
  buildCustomOpdsSearchUrl,
  createCustomOpdsStore,
  extractCustomOpdsDownloads,
  parseOpdsFeed,
  resolveOpdsHref,
  validateCustomOpdsUrl,
  type CustomOpdsStorageLike,
} from '$lib/shared/services/catalog';

function createMemoryStorage(): CustomOpdsStorageLike {
  const data = new Map<string, string>();
  return {
    getItem: (key) => data.get(key) ?? null,
    setItem: (key, value) => {
      data.set(key, value);
    },
  };
}

const KOMGA_OPDS_FEED = `<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom">
  <id>http://192.168.1.50:25600/opds/v1.2/catalog</id>
  <title>Home Komga</title>
  <link rel="search" href="/opds/v1.2/books?search={searchTerms}" type="application/atom+xml"/>
  <link rel="next" href="/opds/v1.2/catalog?page=2" type="application/atom+xml"/>

  <entry>
    <id>komga:series:1</id>
    <title>All Series</title>
    <summary>Browse manga series</summary>
    <link rel="subsection" href="/opds/v1.2/series" type="application/atom+xml;profile=opds-catalog;kind=navigation"/>
  </entry>

  <entry>
    <id>komga:book:101</id>
    <title>Vagabond Vol. 01</title>
    <author><name>Takehiko Inoue</name></author>
    <link rel="http://opds-spec.org/image/thumbnail" href="/api/v1/books/101/thumbnail" type="image/jpeg"/>
    <link rel="http://opds-spec.org/acquisition" href="/api/v1/books/101/file/vagabond-01.cbz" type="application/vnd.comicbook+zip"/>
    <link rel="http://opds-spec.org/acquisition" href="/api/v1/books/101/file/vagabond-01.pdf" type="application/pdf"/>
  </entry>

  <entry>
    <id>komga:book:102</id>
    <title>Dune</title>
    <author><name>Frank Herbert</name></author>
    <link rel="http://opds-spec.org/acquisition" href="/api/v1/books/102/file/dune.epub" type="application/epub+zip"/>
  </entry>

  <entry>
    <id>komga:book:103</id>
    <title>Remote Unencrypted Leak</title>
    <link rel="http://opds-spec.org/acquisition" href="http://public.example.com/evil.cbz" type="application/vnd.comicbook+zip"/>
  </entry>
</feed>`;

describe('validateCustomOpdsUrl & LAN OPDS resolution', () => {
  it('accepts HTTPS anywhere and HTTP only for loopback/LAN hosts', () => {
    expect(validateCustomOpdsUrl('https://komga.myhome.dev/opds/v1.2/catalog')).toEqual({
      ok: true,
      normalizedUrl: 'https://komga.myhome.dev/opds/v1.2/catalog',
    });
    expect(validateCustomOpdsUrl('http://localhost:25600/opds/v1.2/catalog').ok).toBe(true);
    expect(validateCustomOpdsUrl('http://127.0.0.1:5000/api/opds/abc').ok).toBe(true);
    expect(validateCustomOpdsUrl('http://192.168.1.50:25600/opds/v1.2/catalog').ok).toBe(true);
    expect(validateCustomOpdsUrl('http://10.0.0.5:8083/opds').ok).toBe(true);
    expect(validateCustomOpdsUrl('http://172.16.2.10:25600/opds').ok).toBe(true);
    expect(validateCustomOpdsUrl('http://kavita.local:5000/opds').ok).toBe(true);
    expect(validateCustomOpdsUrl('http://nas:8080/opds').ok).toBe(true);

    expect(validateCustomOpdsUrl('http://example.com/opds')).toEqual({
      ok: false,
      error: 'http_remote_not_allowed',
    });
    expect(validateCustomOpdsUrl('ftp://192.168.1.50/opds')).toEqual({
      ok: false,
      error: 'unsupported_scheme',
    });
    expect(validateCustomOpdsUrl('')).toEqual({ ok: false, error: 'empty' });
  });

  it('resolves LAN HTTP links when allowLocalHttp is true while blocking remote HTTP', () => {
    expect(
      resolveOpdsHref('/api/v1/books/1/file', 'http://192.168.1.50:25600/opds/v1.2/catalog', true),
    ).toBe('http://192.168.1.50:25600/api/v1/books/1/file');
    expect(resolveOpdsHref('http://public.example.com/a.cbz', undefined, true)).toBeNull();
    // Default (allowLocalHttp = false) keeps public HTTPS-only behavior
    expect(
      resolveOpdsHref('/api/v1/books/1/file', 'http://192.168.1.50:25600/opds/v1.2/catalog'),
    ).toBeNull();
  });
});

describe('CustomOpdsStore', () => {
  it('supports CRUD operations, Basic Auth persistence, and change notifications', () => {
    const store = createCustomOpdsStore(createMemoryStorage());
    const events: number[] = [];
    const unsubscribe = store.onChanged((list) => events.push(list.length));

    expect(store.list()).toEqual([]);

    const created = store.add({
      name: 'Home Komga',
      url: 'http://192.168.1.50:25600/opds/v1.2/catalog',
      username: 'reader',
      password: 'secret',
    });
    expect(store.list()).toHaveLength(1);
    expect(store.get(created.id)).toMatchObject({
      name: 'Home Komga',
      username: 'reader',
      password: 'secret',
    });

    const updated = store.update(created.id, { name: 'Kavita LAN', username: '' });
    expect(updated).toMatchObject({
      name: 'Kavita LAN',
      username: null,
      password: null,
    });

    expect(store.remove(created.id)).toBe(true);
    expect(store.remove(created.id)).toBe(false);
    expect(store.list()).toEqual([]);
    expect(events).toEqual([1, 1, 0]);
    unsubscribe();
  });
});

describe('CustomOpdsDataSource', () => {
  it('browses Komga/Kavita LAN feeds, extracts CBZ/EPUB/PDF downloads, and sends Basic Auth', async () => {
    const fetchMock = vi.fn().mockResolvedValue(KOMGA_OPDS_FEED);
    const ds = new CustomOpdsDataSource(fetchMock);
    const server = {
      id: 'srv-1',
      name: 'Home Komga',
      url: 'http://192.168.1.50:25600/opds/v1.2/catalog',
      username: 'juan',
      password: 'pw',
      createdAt: '2026-01-01T00:00:00Z',
      updatedAt: '2026-01-01T00:00:00Z',
    };

    const result = await ds.browse(server);
    expect(fetchMock).toHaveBeenCalledWith(server.url, { username: 'juan', password: 'pw' });
    expect(result.feedTitle).toBe('Home Komga');
    expect(result.nextUrl).toBe('http://192.168.1.50:25600/opds/v1.2/catalog?page=2');
    expect(result.searchUrl).toBe('http://192.168.1.50:25600/opds/v1.2/books?search={searchTerms}');

    expect(result.navigation).toEqual([
      {
        id: 'komga:series:1',
        title: 'All Series',
        summary: 'Browse manga series',
        href: 'http://192.168.1.50:25600/opds/v1.2/series',
      },
    ]);

    expect(result.books).toHaveLength(2);
    expect(result.books[0]).toMatchObject({
      id: 'komga:book:101',
      title: 'Vagabond Vol. 01',
      authors: ['Takehiko Inoue'],
      coverUrl: 'http://192.168.1.50:25600/api/v1/books/101/thumbnail',
      primaryDownload: {
        format: 'cbz',
        label: 'CBZ',
        url: 'http://192.168.1.50:25600/api/v1/books/101/file/vagabond-01.cbz',
      },
    });
    expect(result.books[0]?.downloads.map((d) => d.format)).toEqual(['cbz', 'pdf']);
    expect(result.books[1]?.primaryDownload.format).toBe('epub');

    // Public remote HTTP acquisition must have been stripped by parser security check.
    const rawFeed = parseOpdsFeed(KOMGA_OPDS_FEED, server.url, undefined, { allowLocalHttp: true });
    expect(rawFeed.entries[3]?.acquisitions).toEqual([]);
  });

  it('builds search URLs from OpenSearch templates and supports CB7 downloads', () => {
    expect(
      buildCustomOpdsSearchUrl(
        'http://192.168.1.50:25600/opds/v1.2/catalog',
        'berserk',
        'http://192.168.1.50:25600/opds/v1.2/books?search={searchTerms}',
      ),
    ).toBe('http://192.168.1.50:25600/opds/v1.2/books?search=berserk');

    const downloads = extractCustomOpdsDownloads([
      {
        rel: 'http://opds-spec.org/acquisition',
        href: 'http://192.168.1.50:25600/file/vol1.cb7',
        type: 'application/x-cb7',
        title: null,
      },
      {
        rel: 'http://opds-spec.org/acquisition',
        href: 'http://192.168.1.50:25600/file/vol1.epub',
        type: 'application/epub+zip',
        title: null,
      },
    ]);
    expect(downloads.map((d) => d.format)).toEqual(['cb7', 'epub']);
  });
});
