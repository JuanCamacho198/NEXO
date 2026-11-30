import { describe, expect, it } from 'vitest';
import {
  localBookmarkFromRemote,
  pdfBookmarkLocation,
  pdfPageOfBookmark,
} from '$lib/shared/sync/bookmarkLocation';

describe('bookmark locations across clients', () => {
  it("reads Android's zero-based pdfpage and the desktop's one-based page", () => {
    expect(pdfPageOfBookmark('pdfpage:10')).toBe(11);
    expect(pdfPageOfBookmark('page:11')).toBe(11);
    expect(pdfPageOfBookmark('epubcfi(/6/4!/4/2/1:0)')).toBeNull();
    expect(pdfPageOfBookmark('')).toBeNull();
  });

  it('writes PDF bookmarks in the form Android reads, and reads them back', () => {
    expect(pdfBookmarkLocation(11)).toBe('pdfpage:10');
    expect(pdfPageOfBookmark(pdfBookmarkLocation(11))).toBe(11);
  });

  it('keeps a pulled bookmark’s id, place and locator instead of dropping them on page 1', () => {
    const saved = localBookmarkFromRemote({
      id: 'bm-android',
      userId: 'u',
      bookId: 'book-1',
      cfiLocation: 'epubcfi(/6/8!/4/2/1:5)',
      locatorJson: '{"href":"ch3.xhtml","locations":{"totalProgression":0.31}}',
      titleSnippet: 'Capítulo 3',
      updatedAt: '2026-11-30T12:00:00Z',
    });

    expect(saved).toMatchObject({
      id: 'bm-android',
      bookId: 'book-1',
      pageNumber: 1,
      title: 'Capítulo 3',
      cfiLocation: 'epubcfi(/6/8!/4/2/1:5)',
      locatorJson: '{"href":"ch3.xhtml","locations":{"totalProgression":0.31}}',
    });
  });

  it('lands a pulled Android PDF bookmark on its page', () => {
    const saved = localBookmarkFromRemote({
      id: 'bm-pdf',
      userId: 'u',
      bookId: 'book-1',
      cfiLocation: 'pdfpage:41',
      updatedAt: '2026-11-30T12:00:00Z',
    });
    expect(saved.pageNumber).toBe(42);
  });
});
