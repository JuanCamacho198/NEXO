import { describe, expect, it } from 'vitest';
import {
  BOOK_FILE_EXTENSIONS,
  BOOK_FORMATS,
  IMPORTABLE_BOOK_EXTENSIONS,
  bookFormatFromFileName,
  bookFormatFromMimeType,
  getFormatCapabilities,
  importSourceFormatFromFileName,
  isBookFormat,
  isImportableBookFileName,
  isPackagedOnImportFileName,
  parseBookFormat,
  stripBookExtension,
  stripImportableBookExtension,
} from '$lib/shared/books/bookFormat';
import { createCbzViewerHandle } from '$lib/features/reader/viewer-cbz/cbzViewerHandle';
import { validateBookImportInput } from '$lib/shared/validation/importSchemas';

describe('CBZ bookFormat contract', () => {
  it('recognizes cbz as a first-class stored and importable format', () => {
    expect(BOOK_FORMATS).toContain('cbz');
    expect(BOOK_FILE_EXTENSIONS).toContain('cbz');
    expect(IMPORTABLE_BOOK_EXTENSIONS).toContain('cbz');

    expect(isBookFormat('cbz')).toBe(true);
    expect(parseBookFormat('CBZ')).toBe('cbz');
    expect(parseBookFormat(' cbz ')).toBe('cbz');

    expect(bookFormatFromFileName('One Piece Vol 01.cbz')).toBe('cbz');
    expect(bookFormatFromFileName('C:\\Comics\\ISSUE_12.CBZ')).toBe('cbz');
    expect(isImportableBookFileName('manga.cbz')).toBe(true);
    expect(importSourceFormatFromFileName('manga.cbz')).toBe('cbz');
    expect(isPackagedOnImportFileName('manga.cbz')).toBe(false);

    expect(stripBookExtension('Akira.CBZ')).toBe('Akira');
    expect(stripImportableBookExtension('Akira.cbz')).toBe('Akira');
  });

  it('maps CBZ MIME types and fixed-page scale capabilities', () => {
    expect(bookFormatFromMimeType('application/vnd.comicbook+zip')).toBe('cbz');
    expect(bookFormatFromMimeType('application/x-cbz')).toBe('cbz');

    expect(getFormatCapabilities('cbz')).toEqual({
      zoomKind: 'scale',
      positionScheme: 'page',
      knowsCurrentChapter: false,
    });
  });

  it('validates cbz in book import schema', () => {
    const result = validateBookImportInput({
      sourcePath: 'C:\\Comics\\issue01.cbz',
      format: 'cbz',
    });
    expect(result.ok).toBe(true);
  });

  it('delegates navigation and zoom via createCbzViewerHandle', async () => {
    let page = 3;
    let scale = 1.25;
    const handle = createCbzViewerHandle(() => ({
      navigateToPage: async (n) => {
        page = n;
        return true;
      },
      navigatePrev: async () => {
        page -= 1;
        return true;
      },
      navigateNext: async () => {
        page += 1;
        return true;
      },
      getCurrentPage: () => page,
      getTotalPages: () => 24,
      setScale: (next) => {
        scale = next;
      },
      getScale: () => scale,
    }));

    expect(handle.kind).toBe('cbz');
    expect(handle.getCurrentPage()).toBe(3);
    expect(handle.getTotalForHeader()).toBe(24);
    expect(handle.getScaleOrZoom()).toBe(125);
    expect(handle.getCanGoPrev()).toBe(true);
    expect(handle.getCanGoNext()).toBe(true);
    expect(handle.getChapterPagesLeft()).toBeNull();

    await handle.navigateNext();
    expect(page).toBe(4);
    await handle.navigatePrev();
    expect(page).toBe(3);
    await handle.goToPage(10);
    expect(page).toBe(10);
    handle.setScaleOrZoom(150);
    expect(scale).toBe(1.5);
  });
});
