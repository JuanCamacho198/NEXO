import { describe, expect, it } from 'vitest';
import {
  BOOK_FILE_EXTENSIONS,
  BOOK_FORMAT_CAPABILITIES,
  BOOK_FORMATS,
  getFormatCapabilities,
  bookFormatFromFileName,
  bookFormatFromMimeType,
  isBookFormat,
  parseBookFormat,
  stripBookExtension,
} from '$lib/shared/books/bookFormat';

describe('parseBookFormat', () => {
  it('reads the stored lowercase names', () => {
    expect(parseBookFormat('epub')).toBe('epub');
    expect(parseBookFormat('pdf')).toBe('pdf');
  });

  it('ignores case and surrounding space', () => {
    expect(parseBookFormat('EPUB')).toBe('epub');
    expect(parseBookFormat(' Pdf ')).toBe('pdf');
  });

  it('returns null for anything it does not know', () => {
    expect(parseBookFormat('mobi')).toBeNull();
    expect(parseBookFormat('')).toBeNull();
    expect(parseBookFormat(null)).toBeNull();
    expect(parseBookFormat(undefined)).toBeNull();
  });
});

describe('bookFormatFromFileName', () => {
  it('reads the extension in any case', () => {
    expect(bookFormatFromFileName('Dune.epub')).toBe('epub');
    expect(bookFormatFromFileName('C:\\books\\Manual.PDF')).toBe('pdf');
    expect(bookFormatFromFileName('archive.tar.epub')).toBe('epub');
  });

  it('returns null for an unknown or missing extension', () => {
    expect(bookFormatFromFileName('notes.txt')).toBeNull();
    expect(bookFormatFromFileName('README')).toBeNull();
    expect(bookFormatFromFileName('book.epub.bak')).toBeNull();
    expect(bookFormatFromFileName(null)).toBeNull();
  });
});

describe('bookFormatFromMimeType', () => {
  it('reads the mime type, ignoring parameters and case', () => {
    expect(bookFormatFromMimeType('application/epub+zip')).toBe('epub');
    expect(bookFormatFromMimeType('Application/PDF; charset=binary')).toBe('pdf');
  });

  it('returns null for an unknown mime type', () => {
    expect(bookFormatFromMimeType('text/plain')).toBeNull();
    expect(bookFormatFromMimeType(undefined)).toBeNull();
  });
});

describe('helpers', () => {
  it('lists one extension per format', () => {
    expect(BOOK_FILE_EXTENSIONS).toEqual(['epub', 'pdf']);
    expect(BOOK_FORMATS.every(isBookFormat)).toBe(true);
    expect(isBookFormat('EPUB')).toBe(false);
  });

  it('strips only a recognised book extension', () => {
    expect(stripBookExtension('Dune.EPUB')).toBe('Dune');
    expect(stripBookExtension('Manual.pdf')).toBe('Manual');
    expect(stripBookExtension('notes.txt')).toBe('notes.txt');
  });
});

describe('getFormatCapabilities', () => {
  it('gives every format a complete descriptor', () => {
    expect(Object.keys(BOOK_FORMAT_CAPABILITIES).sort()).toEqual([...BOOK_FORMATS].sort());
    for (const format of BOOK_FORMATS) {
      const capabilities = getFormatCapabilities(format);
      expect(['scale', 'fontSize']).toContain(capabilities.zoomKind);
      expect(['page', 'cfi']).toContain(capabilities.positionScheme);
      expect(typeof capabilities.knowsCurrentChapter).toBe('boolean');
    }
  });

  it('keeps EPUB reflowable and chaptered, PDF paged and scaled', () => {
    expect(getFormatCapabilities('epub')).toEqual({
      zoomKind: 'fontSize',
      positionScheme: 'cfi',
      knowsCurrentChapter: true,
    });
    expect(getFormatCapabilities('pdf')).toEqual({
      zoomKind: 'scale',
      positionScheme: 'page',
      knowsCurrentChapter: false,
    });
  });

  it('answers null when there is no format', () => {
    expect(getFormatCapabilities(null)).toBeNull();
    expect(getFormatCapabilities(undefined)).toBeNull();
  });
});
