import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { SHAPES } from '../src/constants';
import type { AddonShape } from '../src/manifest';
import {
  type BookStream,
  type TorrentStream,
  assertDeliverableStream,
  dedupeStreams,
  orderStreams,
  parseCatalogPayload,
  parseMetaPayload,
  parseStreamPayload,
} from '../src/payload';
import { shapeGutendexCatalog, shapeGutendexMeta } from '../src/shapes/gutendex';
import { shapeOpenlibraryCatalog, shapeOpenlibraryMeta } from '../src/shapes/openlibrary';

const fixturesDir = join(__dirname, 'fixtures', 'payloads');

function loadFixture(name: string): unknown {
  return JSON.parse(readFileSync(join(fixturesDir, `${name}.json`), 'utf8'));
}

const MALFORMED_BODIES: unknown[] = [
  null,
  undefined,
  'nope',
  42,
  true,
  [],
  {},
  { metas: {} },
  { metas: 'nope' },
  { streams: {} },
  { streams: 'nope' },
];

function stream(overrides: Partial<BookStream> = {}): BookStream {
  return {
    source: 'download',
    url: 'https://example.org/book.epub',
    accessType: 'unknown',
    format: 'epub',
    ...overrides,
  };
}

describe('parseCatalogPayload', () => {
  it('parses a metas envelope and coerces missing author arrays', () => {
    const { metas, skipped } = parseCatalogPayload(loadFixture('catalog-raw'), 'raw');

    expect(skipped).toBe(2);
    expect(metas).toHaveLength(3);
    expect(metas[0]).toEqual({
      id: 'gutenberg:1342',
      type: 'book',
      name: 'Pride and Prejudice',
      poster: 'https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg',
      description: "Austen's most famous novel.",
      releaseInfo: '1813',
      authors: ['Jane Austen'],
      languages: ['en'],
      subjects: ['Courtship -- Fiction'],
    });
    expect(metas[1]).toEqual({
      id: 'isbn:9780141439518',
      type: 'book',
      name: 'Pride and Prejudice (Penguin Classics)',
      authors: ['Jane Austen'],
      languages: ['en'],
      subjects: [],
      isbn13: '9780141439518',
    });
    expect(metas[2]).toEqual({
      id: 'gutenberg:84',
      type: 'book',
      name: 'Frankenstein; Or, The Modern Prometheus',
      authors: [],
      languages: [],
      subjects: [],
    });
  });

  it('caps metas at 200 and counts the overflow as skipped', () => {
    const body = {
      metas: Array.from({ length: 250 }, (_, index) => ({
        id: `gutenberg:${index}`,
        type: 'book',
        name: `Book ${index}`,
      })),
    };

    const { metas, skipped } = parseCatalogPayload(body, 'raw');

    expect(metas).toHaveLength(200);
    expect(skipped).toBe(50);
    expect(metas[199]?.id).toBe('gutenberg:199');
  });

  it('truncates a long string at 2048 chars instead of dropping the meta', () => {
    const { metas, skipped } = parseCatalogPayload(
      { metas: [{ id: 'gutenberg:1', name: 'Long', description: 'x'.repeat(3000) }] },
      'raw',
    );

    expect(skipped).toBe(0);
    expect(metas[0]?.description).toHaveLength(2048);
    expect(metas[0]?.name).toBe('Long');
  });

  it('skips a meta whose isbn id is not a 13 digit isbn', () => {
    const { metas } = parseCatalogPayload({ metas: [{ id: 'isbn:0141439513', name: 'Ten digits' }] }, 'raw');

    expect(metas[0]?.isbn13).toBeUndefined();
  });

  it('returns an empty result for a malformed envelope instead of throwing', () => {
    for (const body of MALFORMED_BODIES) {
      expect(() => parseCatalogPayload(body, 'raw')).not.toThrow();
      expect(parseCatalogPayload(body, 'raw')).toEqual({ metas: [], skipped: 1 });
    }
  });

  it('reads a gutendex native payload through its shape', () => {
    const { metas, skipped } = parseCatalogPayload(loadFixture('gutendex-books'), 'gutendex');

    expect(skipped).toBe(1);
    expect(metas).toHaveLength(2);
    expect(metas[0]).toEqual({
      id: 'gutenberg:1342',
      type: 'book',
      name: 'Pride and Prejudice',
      poster: 'https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg',
      authors: ['Austen, Jane'],
      languages: ['en'],
      subjects: ['Courtship -- Fiction', 'England -- Fiction'],
    });
  });

  it('reads an openlibrary search payload through its shape', () => {
    const { metas, skipped } = parseCatalogPayload(loadFixture('openlibrary-search'), 'openlibrary');

    expect(skipped).toBe(1);
    expect(metas).toHaveLength(1);
    expect(metas[0]).toEqual({
      id: 'openlibrary:OL66554W',
      type: 'book',
      name: 'Pride and prejudice',
      poster: 'https://covers.openlibrary.org/b/id/8732464-M.jpg',
      releaseInfo: '1813',
      authors: ['Jane Austen'],
      languages: ['eng'],
      subjects: ['Courtship', 'Fiction'],
      isbn13: '9780141439518',
    });
  });

  it('reads a legacy-v2 catalog payload through its shape', () => {
    const { metas, skipped } = parseCatalogPayload(loadFixture('legacy-v2-catalog'), 'legacy-v2');

    expect(skipped).toBe(1);
    expect(metas).toHaveLength(2);
    expect(metas[0]).toEqual({
      id: '1342',
      type: 'book',
      name: 'Pride and Prejudice',
      poster: 'https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg',
      authors: ['Jane Austen'],
      languages: ['en'],
      subjects: ['Courtship -- Fiction', 'England -- Fiction'],
    });
    // A non-https cover is dropped; the book still installs and lists.
    expect(metas[1]).toEqual({
      id: '84',
      type: 'book',
      name: 'Frankenstein; Or, The Modern Prometheus',
      authors: ['Shelley, Mary Wollstonecraft'],
      languages: ['en'],
      subjects: [],
    });
  });

  it('returns an empty result when a legacy-v2 body is not a results envelope', () => {
    for (const body of MALFORMED_BODIES) {
      expect(parseCatalogPayload(body, 'legacy-v2')).toEqual({ metas: [], skipped: 1 });
    }
    expect(parseCatalogPayload({ results: [] }, 'legacy-v2')).toEqual({ metas: [], skipped: 0 });
  });

  it('counts an unknown shape as one unreadable payload, never a throw', () => {
    const unknown = 'mystery' as AddonShape;
    expect(() => parseCatalogPayload(loadFixture('catalog-raw'), unknown)).not.toThrow();
    expect(parseCatalogPayload(loadFixture('catalog-raw'), unknown)).toEqual({
      metas: [],
      skipped: 1,
    });
    expect(() => parseMetaPayload(loadFixture('meta-raw'), unknown)).not.toThrow();
    expect(parseMetaPayload(loadFixture('meta-raw'), unknown)).toBeNull();
  });

  it('never throws for any body and shape combination', () => {
    for (const shape of SHAPES) {
      for (const body of MALFORMED_BODIES) {
        expect(() => parseCatalogPayload(body, shape)).not.toThrow();
      }
    }
  });
});

describe('parseMetaPayload', () => {
  it('reads a single meta from the envelope', () => {
    expect(parseMetaPayload(loadFixture('meta-raw'), 'raw')).toEqual({
      id: 'openlibrary:OL66554W',
      type: 'book',
      name: 'Pride and Prejudice',
      poster: 'https://covers.openlibrary.org/b/id/8732464-M.jpg',
      description: 'A novel of manners.',
      releaseInfo: '1813',
      authors: ['Jane Austen'],
      languages: ['en'],
      subjects: ['Courtship -- Fiction'],
      isbn13: '9780141439518',
    });
  });

  it('carries the publisher of a raw meta envelope', () => {
    const meta = parseMetaPayload(
      {
        meta: {
          id: 'isbn:9780141439518',
          type: 'book',
          name: 'Pride and Prejudice',
          publisher: 'Penguin Classics',
        },
      },
      'raw',
    );

    expect(meta?.publisher).toBe('Penguin Classics');
  });

  it('takes the first Open Library publisher and leaves a missing list undefined', () => {
    const work = {
      key: '/works/OL66554W',
      title: 'Pride and prejudice',
      publishers: ['Penguin Classics', 'John Murray'],
    };

    expect(parseMetaPayload(work, 'openlibrary')?.publisher).toBe('Penguin Classics');
    expect(parseMetaPayload({ ...work, publishers: [] }, 'openlibrary')?.publisher).toBeUndefined();
    expect(parseMetaPayload({ key: work.key, title: work.title }, 'openlibrary')?.publisher).toBeUndefined();
  });

  it('leaves publisher undefined for a legacy-v2 book, whose wire format has no such field', () => {
    const meta = parseMetaPayload(loadFixture('legacy-v2-meta'), 'legacy-v2');

    expect(meta).not.toBeNull();
    expect(meta?.publisher).toBeUndefined();
    // A stray `publisher` key is not part of the v2 contract, so it is not read.
    expect(parseMetaPayload({ ...(loadFixture('legacy-v2-meta') as object), publisher: 'X' }, 'legacy-v2')?.publisher).toBeUndefined();
  });

  it('returns null for a malformed meta envelope', () => {
    for (const body of MALFORMED_BODIES) {
      expect(parseMetaPayload(body, 'raw')).toBeNull();
    }
  });

  it('returns null when the single entry is missing id or name', () => {
    expect(parseMetaPayload({ meta: { type: 'book', name: 'No id' } }, 'raw')).toBeNull();
    expect(parseMetaPayload({ meta: { id: 'gutenberg:1', type: 'book' } }, 'raw')).toBeNull();
    expect(parseMetaPayload({ meta: null }, 'raw')).toBeNull();
  });

  it('reads a gutendex book and an openlibrary work through their shapes', () => {
    const books = loadFixture('gutendex-books') as { results: unknown[] };
    expect(parseMetaPayload(books.results[1], 'gutendex')?.id).toBe('gutenberg:84');
    expect(parseMetaPayload(books.results[2], 'gutendex')).toBeNull();

    const work = parseMetaPayload(loadFixture('openlibrary-work'), 'openlibrary');
    expect(work?.id).toBe('openlibrary:OL66554W');
    expect(work?.description).toBe('A novel of manners.');
    expect(work?.releaseInfo).toBe('1813');
    expect(work?.poster).toBe('https://covers.openlibrary.org/b/id/8732464-M.jpg');
  });

  it('reads a legacy-v2 book object through its shape', () => {
    expect(parseMetaPayload(loadFixture('legacy-v2-meta'), 'legacy-v2')).toEqual({
      id: '1342',
      type: 'book',
      name: 'Pride and Prejudice',
      poster: 'https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg',
      authors: ['Jane Austen'],
      languages: ['en'],
      subjects: ['Courtship -- Fiction'],
    });
  });

  it('returns null for a legacy-v2 book without an id or a title', () => {
    expect(parseMetaPayload({ id: '1342' }, 'legacy-v2')).toBeNull();
    expect(parseMetaPayload({ title: 'Pride and Prejudice' }, 'legacy-v2')).toBeNull();
    expect(parseMetaPayload({ meta: loadFixture('legacy-v2-meta') }, 'legacy-v2')).toBeNull();
  });
});

describe('parseStreamPayload', () => {
  it('maps url streams to download and externalUrl streams to external', () => {
    const { streams, skipped } = parseStreamPayload(loadFixture('streams-raw'));

    expect(skipped).toBe(1);
    expect(streams).toHaveLength(3);
    expect(streams[0]).toEqual({
      source: 'download',
      url: 'https://standardebooks.org/ebooks/jane-austen/pride-and-prejudice/downloads/jane-austen_pride-and-prejudice.epub',
      name: 'Standard Ebooks',
      title: 'EPUB · Public domain',
      accessType: 'public-domain',
      format: 'epub',
    });
    expect(streams[1]).toEqual({
      source: 'external',
      url: 'https://openlibrary.org/borrow/ia/prideandprejudice00aust',
      name: 'Open Library',
      title: 'Borrow for 14 days',
      accessType: 'borrow',
      format: 'epub',
    });
    expect(streams[2]).toEqual({
      source: 'download',
      url: 'https://archive.org/download/prideandprejudice/prideandprejudice.pdf?token=abc',
      name: 'Archive scan',
      accessType: 'unknown',
      format: 'pdf',
    });
  });

  it('drops every malformed infoHash torrent and counts it as skipped', () => {
    const body = {
      streams: [
        { url: 'https://example.org/book.epub' },
        { url: 'https://example.org/a.epub', infoHash: 'aaa' },
        { url: 'https://example.org/b.epub', infoHash: 'bbb', sources: ['tracker:udp://x'] },
        { url: 'https://example.org/c.epub', infoHash: null },
      ],
    };

    const { streams, skipped } = parseStreamPayload(body);

    expect(streams).toHaveLength(1);
    expect(streams[0]).toMatchObject({
      source: 'download',
      url: 'https://example.org/book.epub',
    });
    expect(skipped).toBe(3);
  });

  it('accepts a valid torrent stream alongside direct and external streams', () => {
    const { streams, skipped } = parseStreamPayload({
      streams: [
        { infoHash: '8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70', name: 'Torrent' },
        { url: 'https://example.org/book.epub' },
        { infoHash: 'not-a-hash' },
        { externalUrl: 'https://example.org/borrow/1' },
      ],
    });

    expect(streams.map((entry) => entry.source)).toEqual(['torrent', 'download', 'external']);
    expect(skipped).toBe(1);
  });

  it('drops a stream whose behaviorHints declare bittorrent', () => {
    const { streams, skipped } = parseStreamPayload({
      streams: [
        { url: 'https://example.org/a.epub', behaviorHints: { bittorrent: { infoHash: 'aaa' } } },
        { url: 'https://example.org/b.epub', behaviorHints: { accessType: 'borrow' } },
      ],
    });

    expect(streams).toHaveLength(1);
    expect(skipped).toBe(1);
  });

  it('drops a stream with sources of type torrent', () => {
    const { streams, skipped } = parseStreamPayload({
      streams: [
        { url: 'https://example.org/a.epub', sources: [{ type: 'torrent' }] },
        { url: 'https://example.org/b.epub', sources: [{ type: 'TORRENT' }] },
        { url: 'https://example.org/c.epub', sources: [{ type: 'web' }] },
      ],
    });

    expect(streams.map((entry) => (entry.source === 'torrent' ? entry.infoHash : entry.url))).toEqual([
      'https://example.org/c.epub',
    ]);
    expect(skipped).toBe(2);
  });

  it('drops a non http link even when it is the only link present', () => {
    const { streams, skipped } = parseStreamPayload({
      streams: [
        { url: 'magnet:?xt=urn:btih:8f2a1c4b' },
        { externalUrl: 'magnet:?xt=urn:btih:8f2a1c4b' },
        { url: 'ftp://example.org/book.epub' },
      ],
    });

    expect(streams).toEqual([]);
    expect(skipped).toBe(3);
  });

  it('infers format from the url extension, defaulting to epub', () => {
    const { streams } = parseStreamPayload({
      streams: [
        { url: 'https://example.org/book.pdf' },
        { url: 'https://example.org/book.PDF?download=1#page=2' },
        { url: 'https://example.org/book.epub' },
        { externalUrl: 'https://openlibrary.org/borrow/ia/somebook' },
        { url: 'https://example.org/book.mobi', behaviorHints: { format: 'pdf' } },
      ],
    });

    expect(streams.map((entry) => entry.format)).toEqual(['pdf', 'pdf', 'epub', 'epub', 'pdf']);
  });

  it('reads accessType from behaviorHints and defaults to unknown', () => {
    const { streams } = parseStreamPayload({
      streams: [
        { url: 'https://example.org/a.epub', behaviorHints: { accessType: 'public-domain' } },
        { url: 'https://example.org/b.epub', behaviorHints: { accessType: 'borrow' } },
        { url: 'https://example.org/c.epub', behaviorHints: { accessType: 'purchase' } },
        { url: 'https://example.org/d.epub', behaviorHints: { accessType: 'rented' } },
        { url: 'https://example.org/e.epub' },
      ],
    });

    expect(streams.map((entry) => entry.accessType)).toEqual([
      'public-domain',
      'borrow',
      'purchase',
      'unknown',
      'unknown',
    ]);
  });

  it('caps streams at 100 and counts the overflow as skipped', () => {
    const body = {
      streams: Array.from({ length: 150 }, (_, index) => ({
        url: `https://example.org/${index}.epub`,
      })),
    };

    const { streams, skipped } = parseStreamPayload(body);

    expect(streams).toHaveLength(100);
    expect(skipped).toBe(50);
  });

  it('returns an empty result for a malformed stream envelope instead of throwing', () => {
    for (const body of MALFORMED_BODIES) {
      expect(() => parseStreamPayload(body)).not.toThrow();
      expect(parseStreamPayload(body)).toEqual({ streams: [], skipped: 1 });
    }
  });

  it('a TPB-shaped addon keeps only its valid torrent stream and counts the rest', () => {
    const body = loadFixture('tpb-torrents') as { streams: unknown[] };
    expect(body.streams).toHaveLength(3);

    const result = parseStreamPayload(body);

    expect(result.streams).toEqual([
      {
        source: 'torrent',
        infoHash: 'c91e3d5f7a9b1c3e5f7a9b1d3c5e7f9a1b3c5d70',
        accessType: 'unknown',
        format: 'epub',
        sources: [],
        name: 'The Pirate Bay',
        title: 'Pride and Prejudice 1813 720p',
      },
    ]);
    expect(result.skipped).toBe(2);
  });
});

describe('assertDeliverableStream', () => {
  it('accepts a plain download or external link', () => {
    expect(assertDeliverableStream({ url: 'https://example.org/book.epub' })).toEqual({
      source: 'download',
      url: 'https://example.org/book.epub',
      accessType: 'unknown',
      format: 'epub',
    });
    expect(assertDeliverableStream({ externalUrl: 'https://example.org/borrow/1' })).toEqual({
      source: 'external',
      url: 'https://example.org/borrow/1',
      accessType: 'unknown',
      format: 'epub',
    });
  });

  it('rejects every torrent identity and every entry without a usable link', () => {
    const rejected: unknown[] = [
      null,
      undefined,
      'https://example.org/book.epub',
      [],
      {},
      { name: 'No link' },
      { url: '' },
      { url: 42 },
      { infoHash: 'aaa' },
      { infoHash: 'aaa', url: 'https://example.org/book.epub' },
      { infoHash: null, url: 'https://example.org/book.epub' },
      { url: 'https://example.org/book.epub', behaviorHints: { bittorrent: {} } },
      { url: 'https://example.org/book.epub', behaviorHints: { bittorrent: null } },
      { url: 'https://example.org/book.epub', sources: [{ type: 'torrent' }] },
      { url: 'https://example.org/book.epub', sources: [{ type: ' Torrent ' }] },
      { url: 'magnet:?xt=urn:btih:aaa' },
      { externalUrl: 'magnet:?xt=urn:btih:aaa' },
      { url: 'data:text/plain,hello' },
    ];

    for (const raw of rejected) {
      expect(assertDeliverableStream(raw)).toBeNull();
    }
  });

  it('lets a valid stream through when behaviorHints carry unrelated keys', () => {
    expect(
      assertDeliverableStream({
        url: 'https://example.org/book.epub',
        behaviorHints: { bingeGroup: 'x', proxyHeaders: {} },
      }),
    ).not.toBeNull();
  });
});

describe('torrent classifier', () => {
  const HEX = '8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70';

  it('normalizes a 40-char hex infoHash to lowercase and keeps bounded fields', () => {
    expect(
      assertDeliverableStream({
        infoHash: HEX.toUpperCase(),
        name: 'Torrent Books',
        title: 'Pride and Prejudice',
        behaviorHints: { format: 'EPUB', bingeGroup: 'ignored', accessType: 'public-domain' },
        fileIdx: 0,
        fileMustInclude: 'pride.epub',
        sources: [{ url: 'https://tracker.example.org/announce' }],
      }),
    ).toEqual({
      source: 'torrent',
      infoHash: HEX,
      accessType: 'public-domain',
      format: 'epub',
      formatHint: 'epub',
      fileIdx: 0,
      fileMustInclude: 'pride.epub',
      sources: ['https://tracker.example.org/announce'],
      name: 'Torrent Books',
      title: 'Pride and Prejudice',
    });
  });

  it('decodes a 32-char base32 infoHash into lowercase hex', () => {
    for (const infoHash of ['AERUKZ4JVPG66AJDIVTYTK6N54ASGRLH', 'aerukz4jvpg66ajdivtytk6n54asgrlh']) {
      expect(assertDeliverableStream({ infoHash })).toEqual({
        source: 'torrent',
        infoHash: '0123456789abcdef0123456789abcdef01234567',
        accessType: 'unknown',
        format: 'epub',
        sources: [],
      });
    }
  });

  it('records a bounded format hint and infers pdf from a filename hint', () => {
    expect(
      assertDeliverableStream({
        infoHash: HEX,
        behaviorHints: { format: 'Pride.and.Prejudice.PDF' },
      }),
    ).toMatchObject({ format: 'pdf', formatHint: 'pride.and.prejudice.pdf' });
    expect(
      assertDeliverableStream({
        infoHash: HEX,
        behaviorHints: { format: 'mobi' },
      }),
    ).toMatchObject({ format: 'epub', formatHint: 'mobi' });
  });

  it('rejects malformed infoHash values and wrong lengths', () => {
    const rejected: unknown[] = [
      { infoHash: 'z'.repeat(40) },
      { infoHash: HEX.slice(0, 39) },
      { infoHash: '0123456789abcdef'.repeat(4) },
      { infoHash: 'AERUKZ4JVPG66AJDIVTYTK6N54ASGRL=' },
      { infoHash: 42 },
      { infoHash: null },
    ];
    for (const raw of rejected) expect(assertDeliverableStream(raw)).toBeNull();
  });

  it('rejects raw magnet fields and non-http sources urls', () => {
    const rejected: unknown[] = [
      { magnet: `magnet:?xt=urn:btih:${HEX}` },
      { infoHash: HEX, magnet: `magnet:?xt=urn:btih:${HEX}` },
      { infoHash: HEX, sources: [{ url: 'udp://tracker.example.org:1337/announce' }] },
      { infoHash: HEX, sources: [{ url: `magnet:?xt=urn:btih:${HEX}` }] },
      { infoHash: HEX, sources: [{ url: 'ftp://mirror.example.org/book.torrent' }] },
      { infoHash: HEX, sources: ['https://tracker.example.org/announce'] },
      { infoHash: HEX, sources: [{ url: 'https://tracker.example.org/announce', type: 'web' }] },
    ];
    for (const raw of rejected) expect(assertDeliverableStream(raw)).toBeNull();
  });

  it('rejects oversized fields, unknown keys and out-of-range fileIdx', () => {
    const rejected: unknown[] = [
      { infoHash: HEX, name: 'a'.repeat(2049) },
      { infoHash: HEX, title: 'a'.repeat(2049) },
      { infoHash: HEX, fileMustInclude: 'x'.repeat(257) },
      { infoHash: HEX, fileIdx: -1 },
      { infoHash: HEX, fileIdx: 10001 },
      { infoHash: HEX, fileIdx: 1.5 },
      { infoHash: HEX, fileIdx: '0' },
      { infoHash: HEX, description: 'unknown' },
      { infoHash: HEX, url: 'https://example.org/book.epub' },
      { infoHash: HEX, behaviorHints: null },
      { infoHash: HEX, behaviorHints: { proxyHeaders: {} } },
      { infoHash: HEX, behaviorHints: { bittorrent: { infoHash: HEX } } },
      {
        infoHash: HEX,
        sources: Array.from({ length: 33 }, (_, index) => ({
          url: `https://tracker${index}.example.org/announce`,
        })),
      },
    ];
    for (const raw of rejected) expect(assertDeliverableStream(raw)).toBeNull();
  });
});

describe('orderStreams', () => {
  it('orders options public-domain first, then epub, then addon order', () => {
    const publicEpubLate = stream({ accessType: 'public-domain', addonId: 'zz', addedAt: 200 });
    const publicEpubEarly = stream({ accessType: 'public-domain', addonId: 'mm', addedAt: 100 });
    const publicPdf = stream({ accessType: 'public-domain', format: 'pdf', addonId: 'cc', addedAt: 3 });
    const borrow = stream({ accessType: 'borrow', addonId: 'bb', addedAt: 2 });
    const purchase = stream({ accessType: 'purchase', addonId: 'aa', addedAt: 1 });
    const unknown = stream({ accessType: 'unknown', addonId: 'dd', addedAt: 4 });

    const ordered = orderStreams([unknown, purchase, publicPdf, borrow, publicEpubLate, publicEpubEarly]);

    expect(ordered.map((entry) => `${entry.accessType}/${entry.format}/${entry.addonId}`)).toEqual([
      'public-domain/epub/mm',
      'public-domain/epub/zz',
      'public-domain/pdf/cc',
      'borrow/epub/bb',
      'purchase/epub/aa',
      'unknown/epub/dd',
    ]);
  });

  it('breaks the addon order tie with the addon id', () => {
    const ordered = orderStreams([
      stream({ accessType: 'public-domain', addonId: 'b-addon', addedAt: 10 }),
      stream({ accessType: 'public-domain', addonId: 'a-addon', addedAt: 10 }),
    ]);

    expect(ordered.map((entry) => entry.addonId)).toEqual(['a-addon', 'b-addon']);
  });

  it('is stable and leaves the input untouched', () => {
    const first = stream({ accessType: 'borrow', addonId: 'same' });
    const second = stream({ accessType: 'borrow', addonId: 'same' });
    const input = [first, second];

    const ordered = orderStreams(input);

    expect(ordered).not.toBe(input);
    expect(ordered[0]).toBe(first);
    expect(ordered[1]).toBe(second);
    expect(
      orderStreams(input).map((entry) => (entry.source === 'torrent' ? entry.infoHash : entry.url)),
    ).toEqual(['https://example.org/book.epub', 'https://example.org/book.epub']);
  });

  it('orders torrent and file streams by the same product rules', () => {
    const ordered = orderStreams([
      stream({ accessType: 'unknown', addonId: 'b' }),
      {
        source: 'torrent',
        infoHash: '8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70',
        accessType: 'public-domain',
        format: 'epub',
        sources: [],
        addonId: 'a',
      },
    ]);

    expect(ordered.map((entry) => entry.source)).toEqual(['torrent', 'download']);
  });
});

describe('dedupeStreams', () => {
  const HASH = '8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70';
  const OTHER_HASH = '0123456789abcdef0123456789abcdef01234567';

  function torrent(overrides: Partial<TorrentStream> = {}): TorrentStream {
    return {
      source: 'torrent',
      infoHash: HASH,
      accessType: 'public-domain',
      format: 'epub',
      sources: [],
      ...overrides,
    };
  }

  function label(entry: { source: string } & Record<string, unknown>): string {
    return entry.source === 'torrent'
      ? `${entry.source}/${String(entry.infoHash)}/${String(entry.addonId)}`
      : `${entry.source}/${String(entry.url)}/${String(entry.addonId)}`;
  }

  it('collapses the same infoHash from two addons by install order and records contributors', () => {
    const late = torrent({ addonId: 'late', addedAt: 200, name: 'Late title' });
    const early = torrent({ addonId: 'early', addedAt: 100, name: 'Early title' });

    const deduped = dedupeStreams([late, early]);

    expect(deduped).toHaveLength(1);
    expect(deduped[0]).toMatchObject({
      source: 'torrent',
      infoHash: HASH,
      addonId: 'early',
      addedAt: 100,
      name: 'Early title',
      contributors: ['early', 'late'],
    });
  });

  it('uses the addon id as the install-order tie breaker', () => {
    const b = torrent({ addonId: 'b-addon', addedAt: 10 });
    const a = torrent({ addonId: 'a-addon', addedAt: 10 });

    const deduped = dedupeStreams([b, a]);

    expect(deduped).toHaveLength(1);
    expect(deduped[0]).toMatchObject({ addonId: 'a-addon', contributors: ['a-addon', 'b-addon'] });
  });

  it('honors product priority before install order when picking the winner', () => {
    const freeEarly = torrent({
      addonId: 'early-borrow',
      addedAt: 100,
      accessType: 'borrow',
      name: 'Borrowed copy',
    });
    const paidLate = torrent({
      addonId: 'late-free',
      addedAt: 200,
      accessType: 'public-domain',
      name: 'Free copy',
    });

    const deduped = dedupeStreams([freeEarly, paidLate]);

    expect(deduped).toHaveLength(1);
    expect(deduped[0]).toMatchObject({
      addonId: 'late-free',
      accessType: 'public-domain',
      name: 'Free copy',
      contributors: ['late-free', 'early-borrow'],
    });
  });

  it('collapses three addons and keeps contributors unique in winner-first order', () => {
    const third = torrent({ addonId: 'third', addedAt: 300 });
    const first = torrent({ addonId: 'first', addedAt: 100 });
    const second = torrent({ addonId: 'second', addedAt: 200 });
    const duplicate = torrent({ addonId: 'first', addedAt: 100 });

    const deduped = dedupeStreams([third, duplicate, second, first]);

    expect(deduped).toHaveLength(1);
    expect(deduped[0]).toMatchObject({
      addonId: 'first',
      contributors: ['first', 'second', 'third'],
    });
  });

  it('treats infoHash case differences as the same torrent', () => {
    const upper = assertDeliverableStream({ infoHash: HASH.toUpperCase(), name: 'Upper' });
    const lower = assertDeliverableStream({ infoHash: HASH, name: 'Lower' });
    expect(upper).not.toBeNull();
    expect(lower).not.toBeNull();

    const deduped = dedupeStreams([
      { ...(upper as TorrentStream), addonId: 'upper', addedAt: 200 },
      { ...(lower as TorrentStream), addonId: 'lower', addedAt: 100 },
    ]);

    expect(deduped).toHaveLength(1);
    expect(deduped[0]).toMatchObject({
      infoHash: HASH,
      addonId: 'lower',
      name: 'Lower',
      contributors: ['lower', 'upper'],
    });

    // Defensive: a hand-built option with uppercase hex still groups by hash.
    const handBuilt = dedupeStreams([
      torrent({ infoHash: HASH.toUpperCase(), addonId: 'a', addedAt: 1 }),
      torrent({ infoHash: HASH, addonId: 'b', addedAt: 2 }),
    ]);
    expect(handBuilt).toHaveLength(1);
    expect(handBuilt[0]).toMatchObject({ infoHash: HASH, contributors: ['a', 'b'] });
  });

  it('keeps different infoHash options separate', () => {
    const first = torrent({ infoHash: HASH, addonId: 'a', addedAt: 1 });
    const second = torrent({ infoHash: OTHER_HASH, addonId: 'b', addedAt: 2 });

    const deduped = dedupeStreams([first, second]);

    expect(deduped).toHaveLength(2);
    expect(deduped.map((entry) => label(entry as never))).toEqual([
      `torrent/${HASH}/a`,
      `torrent/${OTHER_HASH}/b`,
    ]);
    expect(deduped[0]).toMatchObject({ contributors: ['a'] });
    expect(deduped[1]).toMatchObject({ contributors: ['b'] });
  });

  it('leaves direct url and external options untouched in the merged order', () => {
    const duplicateUrl = stream({ addonId: 'web-a', url: 'https://cdn.test/b.epub' });
    const sameUrlAgain = stream({ addonId: 'web-b', url: 'https://cdn.test/b.epub' });
    const external = stream({
      addonId: 'web-c',
      source: 'external',
      url: 'https://example.org/borrow/1',
      accessType: 'borrow',
    });
    const torrentLate = torrent({ addonId: 'tor-late', addedAt: 200 });
    const torrentEarly = torrent({ addonId: 'tor-early', addedAt: 100 });

    const input = [duplicateUrl, external, torrentLate, sameUrlAgain, torrentEarly];
    const deduped = dedupeStreams(input);

    expect(deduped.map((entry) => label(entry as never))).toEqual([
      `torrent/${HASH}/tor-early`,
      'external/https://example.org/borrow/1/web-c',
      'download/https://cdn.test/b.epub/web-a',
      'download/https://cdn.test/b.epub/web-b',
    ]);
    expect(deduped[0]).toMatchObject({ contributors: ['tor-early', 'tor-late'] });
    expect(deduped[1]).toBe(external);
    expect(deduped[2]).toBe(duplicateUrl);
    expect(deduped[3]).toBe(sameUrlAgain);
    expect(input).toHaveLength(5);
  });

  it('merges metadata from the winner and unions validated sources without losing fields', () => {
    const winner = torrent({
      addonId: 'winner',
      addedAt: 100,
      name: 'Winner name',
      title: 'Winner title',
      format: 'pdf',
      formatHint: 'winner.pdf',
      accessType: 'borrow',
      fileIdx: 2,
      fileMustInclude: 'winner.pdf',
      sources: ['https://tracker-a.example.org/announce'],
    });
    const loser = torrent({
      addonId: 'loser',
      addedAt: 200,
      name: 'Loser name',
      title: 'Loser title',
      format: 'pdf',
      accessType: 'borrow',
      formatHint: 'loser.pdf',
      fileIdx: 0,
      fileMustInclude: 'loser.epub',
      sources: [
        'https://tracker-a.example.org/announce',
        'https://tracker-b.example.org/announce',
      ],
    });

    const [deduped] = dedupeStreams([loser, winner]);

    expect(deduped).toEqual({
      ...winner,
      infoHash: HASH,
      sources: [
        'https://tracker-a.example.org/announce',
        'https://tracker-b.example.org/announce',
      ],
      contributors: ['winner', 'loser'],
    });
  });

  it('returns an empty list for empty input and never mutates the caller list', () => {
    expect(dedupeStreams([])).toEqual([]);

    const input = [torrent({ addonId: 'a', addedAt: 1 })];
    const snapshot = structuredClone(input);
    dedupeStreams(input);
    expect(input).toEqual(snapshot);
  });

  it('omits undefined addon ids from contributors', () => {
    const deduped = dedupeStreams([
      torrent({ addedAt: 1 }),
      torrent({ addedAt: 2, addonId: 'later' }),
    ]);

    expect(deduped).toHaveLength(1);
    expect(deduped[0]).toMatchObject({ contributors: ['later'] });
  });
});

describe('shape modules', () => {
  it('counts native entries they cannot read', () => {
    expect(shapeGutendexCatalog(null)).toEqual({ metas: [], skipped: 1 });
    expect(shapeOpenlibraryCatalog({ docs: 'nope' })).toEqual({ metas: [], skipped: 1 });
  });

  it('return null for a single unreadable native entry', () => {
    expect(shapeGutendexMeta({})).toBeNull();
    expect(shapeOpenlibraryMeta({ key: '/works/OL1W' })).toBeNull();
  });
});
