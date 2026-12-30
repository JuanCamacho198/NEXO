/**
 * Runs the LibriVox normalization rule cases in
 * `packages/sync-contract-fixtures/librivox-catalog.json` against
 * `LibriVoxDataSource.ts`, plus the routing and language-filter seams the
 * composite depends on. The fixture is loaded directly: all cases must pass.
 */
import { readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  BUILTIN_LIBRIVOX,
  LIBRIVOX_API_BASE_URL,
  LIBRIVOX_LANGUAGES,
  LibriVoxCatalogProvider,
  LibriVoxDataSource,
  CompositeCatalogProvider,
  mapLibriVoxBook,
  parseCatalogSource,
  parseItunesDuration,
  type CatalogBook,
  type LibriVoxBookRecord,
} from '$lib/shared/services/catalog';
import { CatalogError } from '$lib/shared/services/catalog/errors';

interface LibriVoxCase {
  name: string;
  input: { json: LibriVoxBookRecord; rss: string };
  expected: unknown;
}

function locateFixture(file: string): string {
  let dir = resolve(process.cwd());
  for (;;) {
    const candidate = join(dir, 'packages', 'sync-contract-fixtures', file);
    try {
      statSync(candidate);
      return candidate;
    } catch {
      const parent = dirname(dir);
      if (parent === dir) throw new Error(`${file} not found above ${process.cwd()}`);
      dir = parent;
    }
  }
}

const cases = (
  JSON.parse(readFileSync(locateFixture('librivox-catalog.json'), 'utf-8')) as {
    cases: LibriVoxCase[];
  }
).cases;

const parser = (): DOMParser => new DOMParser();

/** The contract fields the fixture pins, in its exact key set. */
function contractShape(book: CatalogBook): Record<string, unknown> {
  const {
    id,
    provider,
    mediaType,
    title,
    authors,
    languages,
    coverUrl,
    durationSeconds,
    chapterCount,
    tracks,
  } = book;
  return {
    id,
    provider,
    mediaType,
    title,
    authors,
    languages,
    coverUrl,
    durationSeconds,
    chapterCount,
    tracks,
  };
}

describe('sync contract: LibriVox catalog normalization', () => {
  it('loads every committed case', () => {
    expect(cases).toHaveLength(3);
  });

  for (const contractCase of cases) {
    it(contractCase.name, () => {
      const book = mapLibriVoxBook(contractCase.input.json, contractCase.input.rss, parser);
      expect(book).not.toBeNull();
      expect(contractShape(book!)).toEqual(contractCase.expected);
      // The required CatalogBook fields the audio fixture omits keep their
      // empty defaults: an audiobook has no downloadable text and no subjects.
      expect(book!.subjects).toEqual([]);
      expect(book!.downloadUrl).toBeNull();
    });
  }
});

describe('LibriVox normalization helpers', () => {
  it('parses HH:MM:SS, MM:SS and raw-second durations', () => {
    expect(parseItunesDuration('01:02:03')).toBe(3_723_000);
    expect(parseItunesDuration('58:07')).toBe(3_487_000);
    expect(parseItunesDuration('3600')).toBe(3_600_000);
    expect(parseItunesDuration('')).toBe(0);
    expect(parseItunesDuration('abc')).toBe(0);
  });

  it('maps every supported language filter to its LibriVox selector literal', () => {
    expect(LIBRIVOX_LANGUAGES).toEqual({
      es: 'Spanish',
      en: 'English',
      fr: 'French',
      de: 'German',
      pt: 'Portuguese',
      it: 'Italian',
    });
  });

  it('accepts the built-in source id now that a provider answers it', () => {
    expect(parseCatalogSource('builtin:librivox')).toBe(BUILTIN_LIBRIVOX);
  });

  it('search sends the extended JSON page and the mapped language selector', async () => {
    const seen: string[] = [];
    const fetchFn = (async (url: string) => {
      seen.push(url);
      return { ok: true, status: 200, text: async () => '{"books":[]}' } as unknown as Response;
    }) as unknown as typeof fetch;

    await new LibriVoxDataSource(fetchFn).search('quijote', 2, 24, { language: 'es' });
    expect(seen).toHaveLength(2);
    const titleUrl = seen.find((url) => new URL(url).searchParams.has('title'));
    const authorUrl = seen.find((url) => new URL(url).searchParams.has('author'));
    expect(titleUrl).toBeDefined();
    expect(authorUrl).toBeDefined();
    const params = new URL(titleUrl!).searchParams;
    expect(titleUrl!.startsWith(LIBRIVOX_API_BASE_URL)).toBe(true);
    expect(params.get('format')).toBe('json');
    expect(params.get('extended')).toBe('1');
    expect(params.get('limit')).toBe('24');
    expect(params.get('offset')).toBe('24');
    expect(params.get('title')).toBe('quijote');
    expect(params.get('lang')).toBe('Spanish');
    const authorParams = new URL(authorUrl!).searchParams;
    expect(authorParams.get('author')).toBe('quijote');
    expect(authorParams.get('lang')).toBe('Spanish');
  });

  it('search merges title and author results, deduplicating by id and prioritizing title matches', async () => {
    const fetchFn = (async (url: string) => {
      const params = new URL(url).searchParams;
      if (params.has('title')) {
        return {
          ok: true,
          status: 200,
          text: async () =>
            JSON.stringify({
              books: [
                { id: '10', title: 'Sobre Cervantes', authors: [{ last_name: 'Otro' }] },
                { id: '20', title: 'Cervantes', authors: [{ last_name: 'Biografo' }] },
              ],
            }),
        } as unknown as Response;
      }
      return {
        ok: true,
        status: 200,
        text: async () =>
          JSON.stringify({
            books: [
              { id: '10', title: 'Sobre Cervantes', authors: [{ last_name: 'Otro' }] },
              {
                id: '30',
                title: 'Don Quijote de la Mancha',
                authors: [{ first_name: 'Miguel de', last_name: 'Cervantes' }],
              },
            ],
          }),
      } as unknown as Response;
    }) as unknown as typeof fetch;

    const result = await new LibriVoxDataSource(fetchFn).search('Cervantes', 1, 24, {
      language: 'es',
    });
    expect(result.books.map((b) => b.id)).toEqual(['librivox:20', 'librivox:10', 'librivox:30']);
  });

  it('search tolerates one parallel query failing and still throws when both fail', async () => {
    const partialFetch = (async (url: string) => {
      const params = new URL(url).searchParams;
      if (params.has('title')) {
        return { ok: false, status: 404, text: async () => '' } as unknown as Response;
      }
      return {
        ok: true,
        status: 200,
        text: async () =>
          JSON.stringify({
            books: [
              {
                id: '42',
                title: 'Pride and Prejudice',
                authors: [{ first_name: 'Jane', last_name: 'Austen' }],
              },
            ],
          }),
      } as unknown as Response;
    }) as unknown as typeof fetch;

    const result = await new LibriVoxDataSource(partialFetch).search('Jane Austen', 1, 24);
    expect(result.books.map((b) => b.id)).toEqual(['librivox:42']);

    const bothFailFetch = (async () =>
      ({
        ok: false,
        status: 502,
        text: async () => '',
      }) as unknown as Response) as unknown as typeof fetch;
    await expect(
      new LibriVoxDataSource(bothFailFetch).search('Jane Austen', 1, 24),
    ).rejects.toBeInstanceOf(CatalogError);
  });

  it('featured respects sort order (newest by id desc, popular by duration desc)', async () => {
    const payload = JSON.stringify({
      books: [
        { id: '100', title: 'Short Poem', totaltimesecs: 180 },
        { id: '500', title: 'New Release', totaltimesecs: 3600 },
        { id: '250', title: 'Epic Novel', totaltimesecs: 28800 },
      ],
    });
    const fetchFn = (async () =>
      ({
        ok: true,
        status: 200,
        text: async () => payload,
      }) as unknown as Response) as unknown as typeof fetch;
    const ds = new LibriVoxDataSource(fetchFn);

    const newest = await ds.featured(1, 24, { sort: 'newest', language: 'es' });
    expect(newest.books.map((b) => b.id)).toEqual(['librivox:500', 'librivox:250', 'librivox:100']);

    const popular = await ds.featured(1, 24, { sort: 'popular', language: 'es' });
    expect(popular.books.map((b) => b.id)).toEqual([
      'librivox:250',
      'librivox:500',
      'librivox:100',
    ]);

    const relevance = await ds.featured(1, 24, { sort: 'relevance', language: 'es' });
    expect(relevance.books.map((b) => b.id)).toEqual([
      'librivox:100',
      'librivox:500',
      'librivox:250',
    ]);
  });

  it('strictly filters out foreign-language records post-response when a language filter is active', async () => {
    const mixedPayload = JSON.stringify({
      books: [
        { id: '1', title: 'English Book', language: 'English', totaltimesecs: 3600 },
        { id: '2', title: 'Don Quijote', language: 'Spanish', totaltimesecs: 7200 },
        { id: '3', title: 'Faust', language: 'German', totaltimesecs: 5400 },
        { id: '4', title: 'Les Misérables', language: 'French', totaltimesecs: 9000 },
        { id: '5', title: 'Dutch Tales', language: 'Dutch', totaltimesecs: 4000 },
        { id: '6', title: 'La Regenta', language: 'Spanish', totaltimesecs: 6000 },
      ],
    });
    const fetchFn = (async () =>
      ({
        ok: true,
        status: 200,
        text: async () => mixedPayload,
      }) as unknown as Response) as unknown as typeof fetch;

    const ds = new LibriVoxDataSource(fetchFn);
    const spanish = await ds.featured(1, 24, { language: 'es', sort: 'newest' });
    expect(spanish.books.map((b) => b.id)).toEqual(['librivox:6', 'librivox:2']);
    expect(spanish.books.every((b) => b.languages.includes('es'))).toBe(true);
  });
});

describe('LibriVoxCatalogProvider routing', () => {
  const emptyFetch = (async () =>
    ({
      ok: true,
      status: 200,
      text: async () => '{"books":[]}',
    }) as unknown as Response) as unknown as typeof fetch;

  it('lists exactly the built-in librivox source', () => {
    const provider = new LibriVoxCatalogProvider(new LibriVoxDataSource(emptyFetch));
    expect(provider.listSources()).toEqual([
      { sourceId: BUILTIN_LIBRIVOX, name: 'LibriVox', kind: 'builtin' },
    ]);
  });

  it('rejects malformed or foreign ids with NOT_FOUND and no I/O', async () => {
    let calls = 0;
    const fetchFn = (async () => {
      calls += 1;
      return { ok: true, status: 200, text: async () => '{"books":[]}' } as unknown as Response;
    }) as unknown as typeof fetch;
    const provider = new LibriVoxCatalogProvider(new LibriVoxDataSource(fetchFn));
    await expect(provider.getDetails('gutendex:17')).rejects.toMatchObject({
      code: 'NOT_FOUND',
    });
    await expect(provider.getDetails('librivox:abc')).rejects.toMatchObject({
      code: 'NOT_FOUND',
    });
    expect(calls).toBe(0);
  });

  it('stays out of the keyword fan-out but routes searchSource and details', async () => {
    const book: LibriVoxBookRecord = {
      id: '17',
      title: 'The Adventures of Sherlock Holmes',
      language: 'English',
      num_sections: '1',
      url_rss: 'https://librivox.org/rss/17',
      url_iarchive: 'https://www.archive.org/details/adventures_holmes_1108_librivox',
      totaltimesecs: 3723,
      authors: [{ first_name: 'Arthur Conan', last_name: 'Doyle' }],
    };
    const rss =
      '<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>' +
      '<item><title>I. A Scandal in Bohemia</title>' +
      '<enclosure url="https://archive.org/download/x/a.mp3" length="1000" type="audio/mpeg"/>' +
      '<itunes:duration>01:02:03</itunes:duration></item></channel></rss>';
    const fetchFn = (async (url: string) => {
      const body = url.includes('/rss/') ? rss : JSON.stringify({ books: [book] });
      return { ok: true, status: 200, text: async () => body } as unknown as Response;
    }) as unknown as typeof fetch;

    const composite = new CompositeCatalogProvider(
      [new LibriVoxCatalogProvider(new LibriVoxDataSource(fetchFn))],
      { debounceMs: 0 },
    );
    const page = await composite.searchSource(BUILTIN_LIBRIVOX, 'sherlock', 1);
    expect(page.results).toHaveLength(1);
    expect(page.results[0]!.id).toBe('librivox:17');

    const detail = await composite.getDetails('librivox:17');
    expect(detail.mediaType).toBe('audiobook');
    expect(detail.tracks).toHaveLength(1);
    expect(detail.tracks![0]!.durationMs).toBe(3_723_000);
  });

  it('surfaces an upstream failure instead of an empty catalog', async () => {
    const failing = (async () =>
      ({
        ok: false,
        status: 502,
        text: async () => '',
      }) as unknown as Response) as unknown as typeof fetch;
    const provider = new LibriVoxCatalogProvider(new LibriVoxDataSource(failing));
    await expect(provider.getDetails('librivox:17')).rejects.toBeInstanceOf(CatalogError);
  });
});
