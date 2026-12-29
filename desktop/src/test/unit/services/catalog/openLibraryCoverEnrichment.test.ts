import { describe, it, expect, vi } from 'vitest';
import {
  findAndSaveOpenLibraryCover,
  hasRealBookCover,
} from '$lib/shared/services/catalog/openLibraryCoverEnrichment';

describe('hasRealBookCover', () => {
  it('returns false for missing cover or auto-generated SVG placeholder covers', () => {
    expect(hasRealBookCover(null)).toBe(false);
    expect(hasRealBookCover({ coverPath: null })).toBe(false);
    expect(hasRealBookCover({ coverPath: '   ' })).toBe(false);
    expect(hasRealBookCover({ coverPath: 'C:/AppData/covers/book-1.svg' })).toBe(false);
    expect(hasRealBookCover({ coverPath: 'C:/AppData/covers/book-1.SVG?t=123' })).toBe(false);
  });

  it('returns true for real raster covers', () => {
    expect(hasRealBookCover({ coverPath: 'C:/AppData/covers/book-1.jpg' })).toBe(true);
    expect(hasRealBookCover({ coverPath: 'C:/AppData/covers/book-1.png' })).toBe(true);
    expect(hasRealBookCover({ coverPath: 'C:/AppData/covers/book-1.webp' })).toBe(true);
  });
});

describe('findAndSaveOpenLibraryCover', () => {
  it('prefers ISBN cover lookup and persists bytes via upsertBookCover', async () => {
    const feedFetch = vi.fn(async () => new Response(JSON.stringify({ numFound: 0, docs: [] })));
    const downloadCover = vi.fn(async (url: string) => {
      if (url.includes('/b/isbn/9780441172719-L.jpg')) {
        return { data: [0xff, 0xd8, 0xff, 0xe0], mimeType: 'image/jpeg' };
      }
      return null;
    });
    const upsertBookCover = vi.fn(async () => {});

    const result = await findAndSaveOpenLibraryCover(
      {
        id: 'book-dune',
        title: 'Dune',
        author: 'Frank Herbert',
        isbn13: '978-0-441-17271-9',
      },
      {
        feedFetch: feedFetch as unknown as typeof fetch,
        downloadCover,
        libraryPort: { upsertBookCover },
      },
    );

    expect(result).toEqual({
      status: 'updated',
      coverUrl: 'https://covers.openlibrary.org/b/isbn/9780441172719-L.jpg?default=false',
      mimeType: 'image/jpeg',
    });
    expect(upsertBookCover).toHaveBeenCalledWith({
      bookId: 'book-dune',
      data: [0xff, 0xd8, 0xff, 0xe0],
      mimeType: 'image/jpeg',
    });
  });

  it('searches Open Library by title and author even for borrowable/copyrighted books and falls back from -L to -M', async () => {
    const feedFetch = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      expect(url).toContain('https://openlibrary.org/search.json?');
      expect(url).toContain('title=The+Way+of+Kings');
      expect(url).toContain('author=Brandon+Sanderson');
      return new Response(
        JSON.stringify({
          numFound: 2,
          docs: [
            {
              key: '/works/OL1W',
              title: 'Unrelated Commentary',
              author_name: ['Someone Else'],
              cover_i: 11111,
              ebook_access: 'no_ebook',
            },
            {
              key: '/works/OL2W',
              title: 'The Way of Kings',
              author_name: ['Brandon Sanderson'],
              cover_i: 999888,
              ebook_access: 'borrowable',
            },
          ],
        }),
        { status: 200, headers: { 'content-type': 'application/json' } },
      );
    });

    const downloadCover = vi.fn(async (url: string) => {
      if (url.endsWith('/999888-L.jpg?default=false')) return null;
      if (url.endsWith('/999888-M.jpg?default=false')) {
        return { data: [137, 80, 78, 71], mimeType: 'image/png' };
      }
      return null;
    });
    const upsertBookCover = vi.fn(async () => {});

    const result = await findAndSaveOpenLibraryCover(
      {
        id: 'book-wok',
        title: 'The Way of Kings',
        author: 'Brandon Sanderson',
        isbn13: null,
      },
      {
        feedFetch: feedFetch as unknown as typeof fetch,
        downloadCover,
        libraryPort: { upsertBookCover },
      },
    );

    expect(result).toEqual({
      status: 'updated',
      coverUrl: 'https://covers.openlibrary.org/b/id/999888-M.jpg?default=false',
      mimeType: 'image/png',
    });
    expect(downloadCover).toHaveBeenNthCalledWith(
      1,
      'https://covers.openlibrary.org/b/id/999888-L.jpg?default=false',
    );
    expect(downloadCover).toHaveBeenNthCalledWith(
      2,
      'https://covers.openlibrary.org/b/id/999888-M.jpg?default=false',
    );
    expect(upsertBookCover).toHaveBeenCalledWith({
      bookId: 'book-wok',
      data: [137, 80, 78, 71],
      mimeType: 'image/png',
    });
  });

  it('returns not_found and never writes when Open Library has no matching cover', async () => {
    const feedFetch = vi.fn(async () => new Response(JSON.stringify({ numFound: 0, docs: [] })));
    const downloadCover = vi.fn(async () => null);
    const upsertBookCover = vi.fn(async () => {});

    const result = await findAndSaveOpenLibraryCover(
      {
        id: 'book-obscure',
        title: 'Obscure Local Manuscript',
        author: '',
        isbn13: null,
      },
      {
        feedFetch: feedFetch as unknown as typeof fetch,
        downloadCover,
        libraryPort: { upsertBookCover },
      },
    );

    expect(result).toEqual({ status: 'not_found' });
    expect(downloadCover).not.toHaveBeenCalled();
    expect(upsertBookCover).not.toHaveBeenCalled();
  });
});
