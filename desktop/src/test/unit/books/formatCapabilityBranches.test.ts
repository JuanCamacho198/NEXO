/**
 * The branches that used to ask "is it a PDF?" now ask a capability. Swapping
 * the two formats' descriptors proves each branch follows the descriptor, not
 * the format's name, so a new format only has to declare its capabilities.
 */
import { describe, expect, it, vi } from 'vitest';
import type { BookFormat, FormatCapabilities } from '$lib/shared/books/bookFormat';

vi.mock('$lib/shared/books/bookFormat', async (importOriginal) => {
  const real = await importOriginal<typeof import('$lib/shared/books/bookFormat')>();
  const swapped: Record<BookFormat, FormatCapabilities> = {
    epub: real.BOOK_FORMAT_CAPABILITIES.pdf,
    pdf: real.BOOK_FORMAT_CAPABILITIES.epub,
    audiobook: real.BOOK_FORMAT_CAPABILITIES.audiobook,
    cbz: real.BOOK_FORMAT_CAPABILITIES.cbz,
  };
  return {
    ...real,
    getFormatCapabilities: (format: BookFormat | null | undefined) =>
      format ? swapped[format] : null,
  };
});

const { inBookOrder } = await import('$lib/features/reader/chrome/bookmarkSpots');
const { resolveLastChapter } = await import('$lib/features/home/resolveLastChapter');
const { buildEvidence } = await import('$lib/shared/dictionary/captureFromSelection');

describe('format capability branches', () => {
  it('orders bookmarks by page when the format stores pages', () => {
    const list = [
      { id: 'p9', pageNumber: 9, createdAt: '2026-11-30T10:00:00Z' },
      { id: 'p3', pageNumber: 3, createdAt: '2026-11-30T10:00:00Z' },
    ];
    expect(inBookOrder(list, 'epub').map((b) => b.id)).toEqual(['p3', 'p9']);
  });

  it('names the last chapter only for a format that knows its chapter', async () => {
    const deps = {
      getProgress: vi.fn(async () => ({ cfiLocation: 'epubcfi(/6/4!/4/2)' })),
      getToc: vi.fn(async () => [{ index: 2, label: 'Uno' }]),
    };
    expect(await resolveLastChapter({ id: 'b', format: 'epub', filePath: 'b' }, deps)).toBeNull();
    expect(deps.getProgress).not.toHaveBeenCalled();
    expect(await resolveLastChapter({ id: 'b', format: 'pdf', filePath: 'b' }, deps)).toBe('Uno');
  });

  it('keeps dictionary evidence for a format located by CFI', () => {
    const book = { id: 'b', title: 'T', author: 'A' };
    expect(buildEvidence({ quote: 'q' }, book, 'epub')).toBeNull();
    expect(buildEvidence({ quote: 'q' }, book, 'pdf')?.quote).toBe('q');
  });
});
