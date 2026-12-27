import { describe, expect, it, vi } from 'vitest';
import {
  BUILTIN_WIKISOURCE,
  WikisourceCatalogProvider,
  WikisourceDataSource,
  buildWikisourceCategoryUrl,
  buildWikisourceSearchUrl,
  parseCatalogSource,
  parseWikisourceBookId,
  wikisourceBookId,
  wsExportEpubUrl,
} from '$lib/shared/services/catalog';

const ES_SEARCH_FIXTURE = {
  query: {
    pages: {
      '101': {
        pageid: 101,
        ns: 0,
        title: 'Don Quijote de la Mancha',
        extract: 'Novela escrita por Miguel de Cervantes.',
        thumbnail: { source: 'https://upload.wikimedia.org/wikipedia/commons/quijote.jpg' },
        categories: [{ title: 'Categoría:Novelas' }, { title: 'Categoría:Siglo de Oro' }],
      },
      '102': {
        pageid: 102,
        ns: 0,
        title: 'Don Quijote de la Mancha/Capítulo I',
        extract: 'Subpágina de capítulo que debe filtrarse.',
        thumbnail: { source: 'https://upload.wikimedia.org/wikipedia/commons/cap1.jpg' },
      },
      '103': {
        pageid: 103,
        ns: 0,
        title: 'Lazarillo de Tormes',
        extract: 'Obra sin portada que debe descartarse en listados y búsqueda.',
      },
      '104': {
        pageid: 104,
        ns: 0,
        title: 'La Celestina',
        extract: 'Obra con thumbnail vacío que también debe descartarse.',
        thumbnail: { source: '   ' },
      },
    },
  },
  continue: { gsroffset: 50 },
};

const COVERLESS_DETAIL_FIXTURE = {
  query: {
    pages: {
      '103': {
        pageid: 103,
        ns: 0,
        title: 'Lazarillo de Tormes',
        extract: 'Novela picaresca anónima.',
      },
    },
  },
};

const EN_SEARCH_FIXTURE = {
  query: {
    pages: {
      '201': {
        pageid: 201,
        ns: 0,
        title: 'Pride and Prejudice',
        extract: 'Novel by Jane Austen.',
        thumbnail: { source: 'https://upload.wikimedia.org/wikipedia/commons/pride.jpg' },
        categories: [{ title: 'Category:Novels' }],
      },
      '202': {
        pageid: 202,
        ns: 0,
        title: 'Sense and Sensibility',
        extract: 'Coverless entry filtered out from rails and search.',
      },
    },
  },
};

describe('WikisourceDataSource', () => {
  it('generates ws-export EPUB URLs and round-trips namespaced ids', () => {
    expect(wsExportEpubUrl('es', 'Don Quijote de la Mancha')).toBe(
      'https://ws-export.wmcloud.org/?lang=es&format=epub&page=Don_Quijote_de_la_Mancha',
    );
    const id = wikisourceBookId('es', 'Don Quijote de la Mancha');
    expect(id).toBe('wikisource:es:Don_Quijote_de_la_Mancha');
    expect(parseWikisourceBookId(id)).toEqual({ lang: 'es', title: 'Don Quijote de la Mancha' });
    expect(parseWikisourceBookId('wikisource:xx:Invalid')).toBeNull();
  });

  it('requests up to 50 items with pilimit=50 to compensate for coverless entries', () => {
    const searchUrl = buildWikisourceSearchUrl('es', 'novela', 1, 24);
    expect(searchUrl).toContain('gsrlimit=50');
    expect(searchUrl).toContain('pilimit=50');

    const categoryUrl = buildWikisourceCategoryUrl('es', 'Categoría:Novelas', 24);
    expect(categoryUrl).toContain('gcmlimit=50');
    expect(categoryUrl).toContain('pilimit=50');
  });

  it('searches ES and EN Wikisource, filters out subpages and coverless books, and interleaves results', async () => {
    const fetchFn = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.startsWith('https://es.wikisource.org/')) {
        return new Response(JSON.stringify(ES_SEARCH_FIXTURE), { status: 200 });
      }
      return new Response(JSON.stringify(EN_SEARCH_FIXTURE), { status: 200 });
    }) as unknown as typeof fetch;

    const ds = new WikisourceDataSource(fetchFn);
    const { books } = await ds.search('novela', 1);

    expect(books).toHaveLength(2);
    expect(books.every((b) => b.coverUrl !== null)).toBe(true);
    expect(books[0]).toMatchObject({
      id: 'wikisource:es:Don_Quijote_de_la_Mancha',
      provider: BUILTIN_WIKISOURCE,
      title: 'Don Quijote de la Mancha',
      languages: ['es'],
      subjects: ['Novelas', 'Siglo de Oro'],
      coverUrl: 'https://upload.wikimedia.org/wikipedia/commons/quijote.jpg',
      downloadUrl:
        'https://ws-export.wmcloud.org/?lang=es&format=epub&page=Don_Quijote_de_la_Mancha',
      isPublicDomain: true,
    });
    expect(books[1]?.id).toBe('wikisource:en:Pride_and_Prejudice');
  });

  it('filters coverless books in featured rails while keeping getBookDetail working without a cover', async () => {
    expect(parseCatalogSource('builtin:wikisource')).toBe(BUILTIN_WIKISOURCE);
    const fetchFn = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.includes('titles=Lazarillo')) {
        return new Response(JSON.stringify(COVERLESS_DETAIL_FIXTURE), { status: 200 });
      }
      return new Response(JSON.stringify(ES_SEARCH_FIXTURE), { status: 200 });
    }) as unknown as typeof fetch;
    const provider = new WikisourceCatalogProvider(new WikisourceDataSource(fetchFn));

    // Featured shelf drops coverless books (Lazarillo de Tormes & La Celestina) and chapter subpages.
    const shelf = await provider.searchSource(BUILTIN_WIKISOURCE, '', 1, { language: 'es' });
    expect(shelf.results).toHaveLength(1);
    expect(shelf.results[0]?.title).toBe('Don Quijote de la Mancha');
    expect(shelf.results[0]?.coverUrl).toBe(
      'https://upload.wikimedia.org/wikipedia/commons/quijote.jpg',
    );

    // Direct detail lookup still succeeds even when the page has no cover.
    const coverlessDetail = await provider.getDetails('wikisource:es:Lazarillo_de_Tormes');
    expect(coverlessDetail.title).toBe('Lazarillo de Tormes');
    expect(coverlessDetail.coverUrl).toBeNull();
    expect(coverlessDetail.downloadUrl).toBe(
      'https://ws-export.wmcloud.org/?lang=es&format=epub&page=Lazarillo_de_Tormes',
    );
  });
});
