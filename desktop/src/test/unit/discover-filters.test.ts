// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  DISCOVER_LANGUAGE_STORAGE_KEY,
  DiscoverDomainState,
} from '$lib/features/discover/DiscoverDomainState.svelte';
import {
  BUILTIN_GUTENDEX,
  BUILTIN_OPENLIBRARY,
  BUILTIN_STANDARD_EBOOKS,
  CompositeCatalogProvider,
  GutendexCatalogProvider,
  GutendexDataSource,
  InMemoryDiscoverCache,
  OpenLibraryDataSource,
  StandardEbooksCatalogProvider,
  StandardEbooksDataSource,
  isBookDownloadable,
  matchesBookFormat,
  matchesBookLanguage,
  primaryBookFormatLabel,
  primaryBookLanguageBadge,
  toIso639_2,
  type CatalogBook,
  type CatalogLanguageCode,
} from '$lib/shared/services/catalog';
import { OpenLibraryCatalogProvider } from '$lib/shared/services/catalog/BuiltInCatalogProviders';

function makeJsonFetch(handler: (url: string) => unknown): {
  fetchFn: typeof fetch;
  urls: string[];
} {
  const urls: string[] = [];
  const fetchFn = (async (input: unknown) => {
    const url = String(input);
    urls.push(url);
    return new Response(JSON.stringify(handler(url)), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    });
  }) as typeof fetch;
  return { fetchFn, urls };
}

function gutendexBookRecord(
  id: number,
  title: string,
  languages: string[],
  formats: Record<string, string>,
) {
  return {
    id,
    title,
    authors: [{ name: 'Author' }],
    copyright: false,
    languages,
    subjects: ['Fiction'],
    formats,
  };
}

function makeBook(overrides: Partial<CatalogBook>): CatalogBook {
  return {
    id: 'gutendex:1',
    provider: BUILTIN_GUTENDEX,
    title: 'Sample Book',
    authors: ['Author'],
    coverUrl: null,
    languages: ['en'],
    subjects: [],
    downloadUrl: null,
    ...overrides,
  };
}

describe('GutendexDataSource filters (languages & sort)', () => {
  it('appends languages and sort query parameters on search()', async () => {
    const { fetchFn, urls } = makeJsonFetch(() => ({ count: 0, results: [] }));
    const ds = new GutendexDataSource(fetchFn);

    await ds.search('quijote', 1, 24, { language: 'es', sort: 'popular' });
    await ds.search('quijote', 1, 24, { language: 'fr', sort: 'newest' });
    await ds.search('quijote', 1, 24, { sort: 'relevance' });

    expect(urls[0]).toContain('search=quijote');
    expect(urls[0]).toContain('languages=es');
    expect(urls[0]).toContain('sort=popular');

    expect(urls[1]).toContain('languages=fr');
    expect(urls[1]).toContain('sort=descending');

    expect(urls[2]).not.toContain('languages=');
    expect(urls[2]).not.toContain('sort=');
  });

  it('appends languages and sort query parameters on topic()', async () => {
    const { fetchFn, urls } = makeJsonFetch(() => ({ count: 0, results: [] }));
    const ds = new GutendexDataSource(fetchFn);

    await ds.topic('science fiction', 1, 24, { language: 'es', sort: 'newest' });
    await ds.topic('science fiction', 1, 24);

    expect(urls[0]).toContain('topic=science+fiction');
    expect(urls[0]).toContain('languages=es');
    expect(urls[0]).toContain('sort=descending');

    expect(urls[1]).not.toContain('languages=');
    expect(urls[1]).not.toContain('sort=');
  });

  it('appends languages parameter on featured() when set and omits it otherwise', async () => {
    const { fetchFn, urls } = makeJsonFetch(() => ({ count: 0, results: [] }));
    const ds = new GutendexDataSource(fetchFn);

    await ds.featured('POPULAR', 1, 24, { language: 'es' });
    await ds.featured('NEWEST', 1, 24);

    expect(urls[0]).toBe('https://gutendex.com/books/?sort=popular&page=1&languages=es');
    expect(urls[1]).toBe('https://gutendex.com/books/?sort=descending&page=1');
  });
});

describe('OpenLibraryDataSource language ISO-639-2 mapping & sort', () => {
  it('maps every supported ISO-639-1 code to Open Library ISO-639-2', () => {
    const expected: Record<CatalogLanguageCode, string> = {
      es: 'spa',
      en: 'eng',
      fr: 'fre',
      de: 'ger',
      pt: 'por',
      it: 'ita',
    };
    for (const [iso1, iso2] of Object.entries(expected)) {
      expect(toIso639_2(iso1 as CatalogLanguageCode)).toBe(iso2);
    }
  });

  it('sends language=<iso639-2> and sort params, and filters docs client-side by language', async () => {
    const { fetchFn, urls } = makeJsonFetch(() => ({
      numFound: 2,
      docs: [
        {
          key: '/works/OL1W',
          title: 'Don Quijote',
          author_name: ['Cervantes'],
          ebook_access: 'public',
          language: ['spa'],
        },
        {
          key: '/works/OL2W',
          title: 'English Edition',
          author_name: ['Cervantes'],
          ebook_access: 'public',
          language: ['eng'],
        },
      ],
    }));
    const ds = new OpenLibraryDataSource(fetchFn);

    const esRes = await ds.search('quijote', 1, 24, { language: 'es', sort: 'newest' });
    expect(urls[0]).toContain('language=spa');
    expect(urls[0]).toContain('sort=new');
    expect(esRes.books.map((b) => b.title)).toEqual(['Don Quijote']);

    const popRes = await ds.search('quijote', 1, 24, { language: 'en', sort: 'popular' });
    expect(urls[1]).toContain('language=eng');
    expect(urls[1]).toContain('sort=rating');
    expect(popRes.books.map((b) => b.title)).toEqual(['English Edition']);
  });
});

describe('StandardEbooksCatalogProvider English-only skip', () => {
  it('skips network fetch and returns empty when language is non-English', async () => {
    const fetchSpy = vi.fn();
    const ds = new StandardEbooksDataSource(fetchSpy as unknown as typeof fetch);
    const provider = new StandardEbooksCatalogProvider(ds);

    const result = await provider.searchSource(BUILTIN_STANDARD_EBOOKS, '', 1, { language: 'es' });
    expect(result).toEqual({ results: [], nexoPage: null, totalCount: 0 });
    expect(fetchSpy).not.toHaveBeenCalled();

    const newestResult = await provider.newest(12, { language: 'fr' });
    expect(newestResult).toEqual({ results: [], nexoPage: null, totalCount: 0 });
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('matches Standard Ebooks only for English in client-side language check', () => {
    const seBook = makeBook({
      id: 'standard-ebooks:austen/pride',
      provider: BUILTIN_STANDARD_EBOOKS,
      languages: [],
      downloadUrl: 'https://standardebooks.org/ebooks/austen/pride.epub',
    });
    expect(matchesBookLanguage(seBook, 'en')).toBe(true);
    expect(matchesBookLanguage(seBook, 'es')).toBe(false);
    expect(primaryBookLanguageBadge(seBook)).toBe('EN');
    expect(primaryBookFormatLabel(seBook)).toBe('EPUB');
  });
});

describe('Book downloadability, format & card badge helpers', () => {
  it('detects downloadable books and format matches accurately', () => {
    const epubAndPdf = makeBook({
      languages: ['es'],
      formats: {
        'application/epub+zip': 'https://example.org/book.epub',
        'application/pdf': 'https://example.org/book.pdf',
      },
      downloadUrl: 'https://example.org/book.epub',
    });
    const metadataOnly = makeBook({
      provider: BUILTIN_OPENLIBRARY,
      languages: ['spa'],
      formats: undefined,
      downloadUrl: null,
    });

    expect(isBookDownloadable(epubAndPdf)).toBe(true);
    expect(isBookDownloadable(metadataOnly)).toBe(false);

    expect(matchesBookFormat(epubAndPdf, 'all')).toBe(true);
    expect(matchesBookFormat(epubAndPdf, 'epub')).toBe(true);
    expect(matchesBookFormat(epubAndPdf, 'pdf')).toBe(true);
    expect(matchesBookFormat(epubAndPdf, 'txt')).toBe(false);
    expect(matchesBookFormat(metadataOnly, 'epub')).toBe(false);

    expect(primaryBookLanguageBadge(epubAndPdf)).toBe('ES');
    expect(primaryBookFormatLabel(epubAndPdf)).toBe('EPUB');
    expect(primaryBookLanguageBadge(metadataOnly)).toBe('ES');
    expect(primaryBookFormatLabel(metadataOnly)).toBeNull();
  });
});

describe('DiscoverDomainState filters & localStorage persistence', () => {
  beforeEach(() => {
    globalThis.localStorage?.removeItem(DISCOVER_LANGUAGE_STORAGE_KEY);
  });

  function createStateWithRecording() {
    const { fetchFn, urls } = makeJsonFetch((url) => {
      if (url.includes('gutendex')) {
        const isEs = url.includes('languages=es');
        return {
          count: 2,
          results: [
            gutendexBookRecord(
              isEs ? 2001 : 1001,
              isEs ? 'Libro en Español' : 'English Classic',
              [isEs ? 'es' : 'en'],
              { 'application/epub+zip': 'https://example.org/book.epub' },
            ),
            gutendexBookRecord(
              isEs ? 2002 : 1002,
              isEs ? 'Solo PDF' : 'PDF Only',
              [isEs ? 'es' : 'en'],
              { 'application/pdf': 'https://example.org/book.pdf' },
            ),
          ],
        };
      }
      return { numFound: 0, docs: [] };
    });

    const cache = new InMemoryDiscoverCache();
    const provider = new CompositeCatalogProvider(
      [
        new GutendexCatalogProvider(new GutendexDataSource(fetchFn)),
        new OpenLibraryCatalogProvider(new OpenLibraryDataSource(fetchFn)),
      ],
      { debounceMs: 0, cache },
    );
    const state = new DiscoverDomainState(provider);
    return { state, urls };
  }

  it('defaults languageFilter to "all" and persists updates to localStorage', () => {
    const { state } = createStateWithRecording();
    expect(state.languageFilter).toBe('all');
    expect(state.activeFilterCount).toBe(0);

    state.setLanguageFilter('es');
    expect(state.languageFilter).toBe('es');
    expect(globalThis.localStorage?.getItem(DISCOVER_LANGUAGE_STORAGE_KEY)).toBe('es');
    expect(state.activeFilterCount).toBe(1);

    // New state instance hydrates the persisted language from localStorage.
    const { state: restored } = createStateWithRecording();
    expect(restored.languageFilter).toBe('es');
    state.dispose();
    restored.dispose();
  });

  it('reloads both active search and rails when languageFilter changes, with distinct cache keys', async () => {
    const { state, urls } = createStateWithRecording();
    await state.ensureRailsLoaded();
    state.setQuery('classic');
    await state.searchFirstPage();

    const beforeSwitchCount = urls.length;
    expect(urls.every((u) => !u.includes('languages=es'))).toBe(true);

    state.setLanguageFilter('es');
    // Wait for async rail + search reloads triggered by setLanguageFilter.
    await vi.waitFor(() => {
      expect(urls.length).toBeGreaterThan(beforeSwitchCount);
      expect(urls.some((u) => u.includes('search=classic') && u.includes('languages=es'))).toBe(
        true,
      );
      expect(urls.some((u) => u.includes('sort=popular') && u.includes('languages=es'))).toBe(true);
    });

    state.dispose();
  });

  it('filters client-side by downloadableOnly, formatFilter, and resets cleanly via clearFilters()', () => {
    const { state } = createStateWithRecording();
    const books: CatalogBook[] = [
      makeBook({
        id: 'gutendex:1',
        formats: { 'application/epub+zip': 'https://example.org/a.epub' },
        downloadUrl: 'https://example.org/a.epub',
      }),
      makeBook({
        id: 'gutendex:2',
        formats: { 'application/pdf': 'https://example.org/b.pdf' },
        downloadUrl: 'https://example.org/b.pdf',
      }),
      makeBook({
        id: 'openlibrary:/works/OL1W',
        provider: BUILTIN_OPENLIBRARY,
        formats: undefined,
        downloadUrl: null,
      }),
    ];

    state.setDownloadableOnly(true);
    expect(state.activeFilterCount).toBe(1);
    expect(state.applyClientFilters(books).map((b) => b.id)).toEqual(['gutendex:1', 'gutendex:2']);

    state.setFormatFilter('pdf');
    expect(state.activeFilterCount).toBe(2);
    expect(state.applyClientFilters(books).map((b) => b.id)).toEqual(['gutendex:2']);

    state.setSortOrder('newest');
    state.selectSource(BUILTIN_GUTENDEX);
    state.setLanguageFilter('es');
    expect(state.activeFilterCount).toBe(5);

    state.clearFilters();
    expect(state.languageFilter).toBe('all');
    expect(state.selectedSource).toBeNull();
    expect(state.downloadableOnly).toBe(false);
    expect(state.formatFilter).toBe('all');
    expect(state.sortOrder).toBe('relevance');
    expect(state.activeFilterCount).toBe(0);
    expect(globalThis.localStorage?.getItem(DISCOVER_LANGUAGE_STORAGE_KEY)).toBe('all');

    state.dispose();
  });
});
