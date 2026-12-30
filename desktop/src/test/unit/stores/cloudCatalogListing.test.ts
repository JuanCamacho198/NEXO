import { describe, expect, it } from 'vitest';
import { listCatalogOnlyBooks, sanitizeCloudBookTitle } from '$lib/stores/cloudCatalogListing';
import type { SupabaseUserBookRow } from '$lib/shared/sync/SupabaseBookCatalogSync';

function makeRow(overrides: Partial<SupabaseUserBookRow> = {}): SupabaseUserBookRow {
  return {
    id: 'book-1',
    userId: 'user-1',
    title: 'Dune',
    author: 'Frank Herbert',
    format: 'epub',
    filePath: null,
    coverUrl: null,
    description: null,
    totalPages: null,
    sourceDevice: 'Pixel 9',
    importedAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
    lifecycle: 'available',
    catalogVersion: 1,
    remoteName: null,
    ...overrides,
  };
}

describe('sanitizeCloudBookTitle', () => {
  it('strips trailing UUID suffixes with dash, en-dash, em-dash, double-hyphen, or underscore', () => {
    expect(
      sanitizeCloudBookTitle(
        'Middlemarch a study of provincial life – c8d6e962-e49e-4e92-a2b5-e05a78060d65',
      ),
    ).toBe('Middlemarch a study of provincial life');

    expect(
      sanitizeCloudBookTitle('Pride and Prejudice -- C8D6E962-E49E-4E92-A2B5-E05A78060D65'),
    ).toBe('Pride and Prejudice');

    expect(sanitizeCloudBookTitle('Frankenstein_c8d6e962-e49e-4e92-a2b5-e05a78060d65')).toBe(
      'Frankenstein',
    );

    expect(sanitizeCloudBookTitle('Jane Eyre — c8d6e962-e49e-4e92-a2b5-e05a78060d65 (1)')).toBe(
      'Jane Eyre',
    );
  });

  it('strips trailing torrent hash suffixes (case-insensitive)', () => {
    expect(
      sanitizeCloudBookTitle('The Yellow Wallpaper – torrentdac59051a8b9c0d1e2f3a4b5c6d7e8f9'),
    ).toBe('The Yellow Wallpaper');

    expect(sanitizeCloudBookTitle('Dracula -- TORRENTDAC59051A8B9C0D1E2F3 (2)')).toBe('Dracula');

    expect(sanitizeCloudBookTitle('Moby Dick_torrent_0123456789abcdef')).toBe('Moby Dick');
  });

  it('leaves normal titles and subtitles intact', () => {
    expect(sanitizeCloudBookTitle('Dune')).toBe('Dune');
    expect(sanitizeCloudBookTitle('The Hobbit – An Unexpected Journey')).toBe(
      'The Hobbit – An Unexpected Journey',
    );
    expect(sanitizeCloudBookTitle('Book Title - Part 2')).toBe('Book Title - Part 2');
    expect(sanitizeCloudBookTitle('A Torrent of Words - 2024')).toBe('A Torrent of Words - 2024');
  });

  it('keeps bare UUID fallbacks and avoids blanking out separator-only UUID titles', () => {
    const bareUuid = '9f3a7d1e-6b2c-4a8f-b5c2-0d7e1f2a3b4c';
    expect(sanitizeCloudBookTitle(bareUuid)).toBe(bareUuid);
    expect(sanitizeCloudBookTitle(` – ${bareUuid}`)).toBe(`– ${bareUuid}`);
    expect(sanitizeCloudBookTitle('   ')).toBe('');
  });
});

describe('listCatalogOnlyBooks', () => {
  it('sanitizes technical suffixes in displayTitle while excluding local and deleted rows', () => {
    const rows: SupabaseUserBookRow[] = [
      makeRow({
        id: 'cloud-1',
        title: 'Middlemarch – c8d6e962-e49e-4e92-a2b5-e05a78060d65',
        format: 'EPUB',
      }),
      makeRow({
        id: 'cloud-2',
        title: 'The Yellow Wallpaper -- torrentdac59051a8b9c0d1e2f3',
        format: 'pdf',
      }),
      makeRow({ id: 'local-1', title: 'Local Book' }),
      makeRow({ id: 'deleted-1', title: 'Gone Book', lifecycle: 'deleted' }),
    ];

    const books = listCatalogOnlyBooks(rows, new Set(['local-1']));

    expect(books.map((b) => ({ id: b.id, ext: b.ext, displayTitle: b.displayTitle }))).toEqual([
      { id: 'cloud-1', ext: 'epub', displayTitle: 'Middlemarch' },
      { id: 'cloud-2', ext: 'pdf', displayTitle: 'The Yellow Wallpaper' },
    ]);
  });
});
