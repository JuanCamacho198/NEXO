import { describe, expect, it } from 'vitest';
import {
  BOOK_FILE_EXTENSIONS,
  BOOK_FORMAT_CAPABILITIES,
  BOOK_FORMATS,
  IMPORTABLE_BOOK_EXTENSIONS,
  getFormatCapabilities,
  bookFormatFromFileName,
  bookFormatFromMimeType,
  importSourceFormatFromFileName,
  isBookFormat,
  isImportableBookFileName,
  isPackagedOnImportFileName,
  parseBookFormat,
  stripBookExtension,
  stripImportableBookExtension,
} from '$lib/shared/books/bookFormat';

describe('parseBookFormat', () => {
  it('reads the stored lowercase names', () => {
    expect(parseBookFormat('epub')).toBe('epub');
    expect(parseBookFormat('pdf')).toBe('pdf');
    expect(parseBookFormat('audiobook')).toBe('audiobook');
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
    expect(BOOK_FILE_EXTENSIONS).toEqual(['epub', 'pdf', 'm4b', 'cbz']);
    expect(BOOK_FORMATS.every(isBookFormat)).toBe(true);
    expect(isBookFormat('EPUB')).toBe(false);
  });

  it('strips only a recognised book extension', () => {
    expect(stripBookExtension('Dune.EPUB')).toBe('Dune');
    expect(stripBookExtension('Manual.pdf')).toBe('Manual');
    expect(stripBookExtension('novela.m4b')).toBe('novela');
    expect(stripBookExtension('notes.txt')).toBe('notes.txt');
  });
});

describe('getFormatCapabilities', () => {
  it('gives every format a complete descriptor', () => {
    expect(Object.keys(BOOK_FORMAT_CAPABILITIES).sort()).toEqual([...BOOK_FORMATS].sort());
    for (const format of BOOK_FORMATS) {
      const capabilities = getFormatCapabilities(format);
      expect(['scale', 'fontSize', 'none']).toContain(capabilities.zoomKind);
      expect(['page', 'cfi', 'audio']).toContain(capabilities.positionScheme);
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

  it('gives the audiobook an audio position scheme and no zoom', () => {
    expect(getFormatCapabilities('audiobook')).toEqual({
      zoomKind: 'none',
      positionScheme: 'audio',
      knowsCurrentChapter: true,
    });
  });

  it('answers null when there is no format', () => {
    expect(getFormatCapabilities(null)).toBeNull();
    expect(getFormatCapabilities(undefined)).toBeNull();
  });
});

describe('importable book formats (Wave 1 simple formats)', () => {
  it('lists epub, pdf, cbz, audiobook audio files, and simple packaged extensions', () => {
    expect(IMPORTABLE_BOOK_EXTENSIONS).toEqual([
      'epub',
      'pdf',
      'cbz',
      'm4b',
      'mp3',
      'txt',
      'md',
      'markdown',
      'html',
      'htm',
    ]);
  });

  it('maps simple formats to epub stored format and flags them as packaged on import', () => {
    for (const file of ['notes.txt', 'guide.MD', 'README.markdown', 'doc.html', 'page.HTM']) {
      expect(isImportableBookFileName(file)).toBe(true);
      expect(importSourceFormatFromFileName(file)).toBe('epub');
      expect(isPackagedOnImportFileName(file)).toBe(true);
    }

    expect(importSourceFormatFromFileName('book.epub')).toBe('epub');
    expect(isPackagedOnImportFileName('book.epub')).toBe(false);
    expect(importSourceFormatFromFileName('book.pdf')).toBe('pdf');
    expect(isPackagedOnImportFileName('book.pdf')).toBe(false);

    expect(isImportableBookFileName('paper.docx')).toBe(false);
    expect(importSourceFormatFromFileName('paper.docx')).toBeNull();
    expect(isPackagedOnImportFileName('paper.docx')).toBe(false);
  });

  it('strips any recognised importable extension', () => {
    expect(stripImportableBookExtension('notes.txt')).toBe('notes');
    expect(stripImportableBookExtension('Guide.MARKDOWN')).toBe('Guide');
    expect(stripImportableBookExtension('article.htm')).toBe('article');
    expect(stripImportableBookExtension('Dune.epub')).toBe('Dune');
    expect(stripImportableBookExtension('paper.docx')).toBe('paper.docx');
  });

  it('offers m4b and mp3 files through the audiobook import pipeline', () => {
    for (const file of ['novela.m4b', 'chapter 01.mp3', 'Track.MP3']) {
      expect(bookFormatFromFileName(file)).toBe('audiobook');
      expect(isImportableBookFileName(file)).toBe(true);
      expect(importSourceFormatFromFileName(file)).toBe('audiobook');
      expect(isPackagedOnImportFileName(file)).toBe(false);
    }
    expect(stripImportableBookExtension('chapter 01.mp3')).toBe('chapter 01');
  });
});
