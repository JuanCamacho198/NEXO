/**
 * The per-format position codecs must read and write exactly the values both
 * clients already store: every sample below is a stored row from an existing
 * test (bookmarkHere, bookmarkLocation, useHighlights, SupabaseProgressSync).
 */
import { describe, expect, it } from 'vitest';
import {
  POSITION_CODECS,
  decodeBookmarkPlace,
  encodeBookmarkPlace,
  type StoredBookmarkPlace,
} from '$lib/features/reader/viewer-shared/readingPosition';
import { BOOK_FORMATS } from '$lib/shared/books/bookFormat';

const PDF_BOOKMARKS: StoredBookmarkPlace[] = [
  { pageNumber: 11, cfiLocation: 'pdfpage:10' },
  { pageNumber: 42, cfiLocation: 'pdfpage:41' },
  { pageNumber: 1, cfiLocation: 'pdfpage:0' },
];

const EPUB_BOOKMARKS: StoredBookmarkPlace[] = [
  { pageNumber: 4, cfiLocation: 'epubcfi(/6/8!/4/2/1:57)' },
  { pageNumber: 1, cfiLocation: 'epubcfi(/6/8!/4/2/1:5)' },
  { pageNumber: 1, cfiLocation: 'epubcfi(/6/20!/4/2/4,/1:0,/1:1)' },
  { pageNumber: 6, cfiLocation: null },
  { pageNumber: 3, cfiLocation: 'readium:OEBPS/ch3.xhtml' },
];

const PDF_RECT_JSON = [
  '{"v":1,"rects":[{"left":12.5,"top":40,"width":210.75,"height":14},{"left":12.5,"top":56,"width":80,"height":14}]}',
  '{"v":1,"rects":[{"left":10.12,"top":20.01,"width":151,"height":12},{"left":10.12,"top":36,"width":90.5,"height":12}]}',
  '{"v":1,"rects":[{"left":1,"top":2,"width":3,"height":4}]}',
];

describe('reading position codecs', () => {
  it('has a codec for every book format', () => {
    expect(Object.keys(POSITION_CODECS).sort()).toEqual([...BOOK_FORMATS].sort());
  });

  it('PDF bookmarks: encode(decode(stored)) is the stored row', () => {
    for (const stored of PDF_BOOKMARKS) {
      expect(encodeBookmarkPlace(decodeBookmarkPlace('pdf', stored))).toEqual(stored);
    }
  });

  it('EPUB bookmarks: encode(decode(stored)) is the stored row, other clients’ locators included', () => {
    for (const stored of EPUB_BOOKMARKS) {
      expect(encodeBookmarkPlace(decodeBookmarkPlace('epub', stored))).toEqual(stored);
    }
  });

  it('decode(encode(position)) is the position', () => {
    const positions = [
      { format: 'pdf', page: 11 },
      { format: 'epub', cfi: 'epubcfi(/6/8!/4/2/1:57)', chapter: 4 },
      { format: 'epub', cfi: null, chapter: 6 },
    ] as const;
    for (const position of positions) {
      expect(decodeBookmarkPlace(position.format, encodeBookmarkPlace(position))).toEqual(position);
    }
  });

  it('reads the legacy desktop `page:N` form and re-encodes it in Android’s form', () => {
    const position = decodeBookmarkPlace('pdf', { pageNumber: 1, cfiLocation: 'page:11' });
    expect(position).toEqual({ format: 'pdf', page: 11 });
    expect(encodeBookmarkPlace(position).cfiLocation).toBe('pdfpage:10');
  });

  it('PDF highlights: encode(decode(rect_json)) is the stored rect_json', () => {
    const pdf = POSITION_CODECS.pdf;
    for (const stored of PDF_RECT_JSON) {
      expect(pdf.encodeHighlightRects(pdf.decodeHighlightRects(stored))).toBe(stored);
    }
    const rects = [{ left: 12.5, top: 40, width: 210.75, height: 14 }];
    expect(pdf.decodeHighlightRects(pdf.encodeHighlightRects(rects))).toEqual(rects);
  });

  it('PDF highlights: a legacy NULL rect_json stays no geometry both ways', () => {
    expect(POSITION_CODECS.pdf.decodeHighlightRects(null)).toEqual([]);
    expect(POSITION_CODECS.pdf.encodeHighlightRects([])).toBeNull();
  });

  it('EPUB highlights never store or read a rect list', () => {
    expect(
      POSITION_CODECS.epub.encodeHighlightRects([{ left: 1, top: 2, width: 3, height: 4 }]),
    ).toBeNull();
    expect(POSITION_CODECS.epub.decodeHighlightRects(PDF_RECT_JSON[0])).toEqual([]);
  });

  it('falls back to the first page each format counts from', () => {
    expect(POSITION_CODECS.pdf.firstHighlightPage).toBe(1);
    expect(POSITION_CODECS.epub.firstHighlightPage).toBe(0);
  });
});
