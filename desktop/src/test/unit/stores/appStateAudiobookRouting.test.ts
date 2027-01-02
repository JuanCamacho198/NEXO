import { describe, expect, it, vi } from 'vitest';
import { AppState } from '$lib/shared/stores/AppState.svelte';
import { openDictionaryBook } from '$lib/features/dictionary/dictionaryBookNavigation';
import type { ReaderBook } from '$lib/shared/types';

function makeBook(overrides: Partial<ReaderBook> = {}): ReaderBook {
  return {
    id: 'cuentos-de-la-selva',
    title: 'Cuentos de la selva para los niños',
    author: 'Horacio Quiroga',
    format: 'audiobook',
    currentPage: 0,
    totalPages: 8,
    progressPercentage: 0,
    coverPath: null,
    minutesRead: 0,
    updatedAt: '2026-01-01T00:00:00.000Z',
    createdAt: '2026-01-01T00:00:00.000Z',
    filePath: 'audiobooks/cuentos-de-la-selva',
    ...overrides,
  };
}

describe('Audiobook routing across desktop entry points', () => {
  it.each([
    { label: 'canonical format=audiobook', format: 'audiobook', filePath: 'audiobooks/id-1' },
    { label: 'legacy Drive format=m4b', format: 'm4b', filePath: '/books/id-2.m4b' },
    { label: 'legacy format=mp3', format: 'mp3', filePath: '/books/id-3.mp3' },
    { label: 'legacy format=audio', format: 'audio', filePath: '/books/id-4' },
    { label: 'unknown format with audiobooks/ directory', format: '', filePath: 'audiobooks/id-5' },
  ])('AppState.startReading opens AudiobookPlayer for $label', async ({ format, filePath }) => {
    const app = new AppState();
    const book = makeBook({ format, filePath });
    const openAudiobookSpy = vi.spyOn(app.navigation, 'openAudiobook');
    const readerStartSpy = vi.spyOn(app.reader, 'startReading');

    await app.startReading(book);

    expect(openAudiobookSpy).toHaveBeenCalledWith(book.id);
    expect(app.navigation.route).toBe('audiobook');
    expect(readerStartSpy).not.toHaveBeenCalled();
  });

  it('openDictionaryBook routes audiobooks to openAudiobook instead of reader', async () => {
    const book = makeBook({ format: 'm4b', filePath: '/books/cuentos.m4b' });
    const openReader = vi.fn();
    const openAudiobook = vi.fn();
    const startReading = vi.fn(async () => undefined);

    await openDictionaryBook(
      { bookId: book.id, locator: null },
      {
        getBookById: () => book,
        promoteBookForReading: vi.fn(),
        setActiveReadingBookId: vi.fn(),
        clearShelfDetails: vi.fn(),
        openReader,
        openAudiobook,
        resetSearch: vi.fn(),
        recordReaderOpenMetric: vi.fn(),
        startReading,
        loadStats: vi.fn(),
        setSearchTargetLocator: vi.fn(),
      },
    );

    expect(openAudiobook).toHaveBeenCalledWith(book.id);
    expect(openReader).not.toHaveBeenCalled();
    expect(startReading).not.toHaveBeenCalled();
  });
});
