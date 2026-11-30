import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushSync } from 'svelte';
import {
  createBookmarkHere,
  type BookmarkHereDeps,
} from '$lib/features/reader/chrome/useBookmarkHere.svelte';
import type { BookmarkItem } from '$lib/features/reader/chrome/bookmarksState.svelte';
import type { BookmarksPanel } from '$lib/features/reader/chrome/useBookmarksPanel.svelte';

const item = (over: Partial<BookmarkItem>): BookmarkItem => ({
  id: 'bm',
  bookId: 'book-1',
  pageNumber: 1,
  createdAt: '2026-11-30T10:00:00Z',
  ...over,
});

function setup(format: 'pdf' | 'epub', list: BookmarkItem[], over: Partial<BookmarkHereDeps> = {}) {
  const addBookmark = vi.fn().mockResolvedValue(undefined);
  const removeBookmark = vi.fn().mockResolvedValue(undefined);
  const closeBookmarks = vi.fn();
  const panel = {
    bookmarksState: { bookmarksList: list, addBookmark, removeBookmark },
    closeBookmarks,
  } as unknown as BookmarksPanel;
  const deps: BookmarkHereDeps = {
    panel,
    getBookId: () => 'book-1',
    getFormat: () => format,
    getLocationKey: () => 0,
    getPdfPage: () => 11,
    getEpub: () => null,
    getEpubChapterNumber: () => 4,
    getChapterTitle: () => 'Capítulo 3',
    getBookPercent: () => 25,
    getEpubFallbackCfi: () => 'epubcfi(/6/8!/4/2/1:0)',
    getReaderLocatorJson: () => '{"href":"c3.xhtml","locations":{"progression":0.1}}',
    navigatePdf: vi.fn(),
    navigateEpub: vi.fn(),
    navigateChapter: vi.fn(),
    closeDelayMs: 270,
    ...over,
  };
  let here!: ReturnType<typeof createBookmarkHere>;
  const destroy = $effect.root(() => {
    here = createBookmarkHere(deps);
  });
  flushSync();
  return { here, deps, addBookmark, removeBookmark, closeBookmarks, destroy };
}

describe('bookmark on this page', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('PDF: marks the page in the form Android reads, after the drawer has closed', () => {
    const t = setup('pdf', [item({ id: 'other', pageNumber: 3 })]);
    expect(t.here.pageBookmark).toBeNull();

    t.here.toggleHere();
    expect(t.closeBookmarks).toHaveBeenCalled();
    expect(t.addBookmark).not.toHaveBeenCalled();
    vi.advanceTimersByTime(270);

    expect(t.addBookmark).toHaveBeenCalledWith('book-1', 11, {
      cfiLocation: 'pdfpage:10',
      title: 'Capítulo 3',
      position: 0.25,
    });
    t.destroy();
  });

  it('PDF: a bookmarked page shows it, and the same action removes it', () => {
    const onPage = item({ id: 'here', cfiLocation: 'pdfpage:10' });
    const t = setup('pdf', [onPage]);
    expect(t.here.pageBookmark?.id).toBe('here');

    t.here.toggleHere();
    vi.advanceTimersByTime(270);

    expect(t.removeBookmark).toHaveBeenCalledWith('here', 'book-1');
    expect(t.addBookmark).not.toHaveBeenCalled();
    t.destroy();
  });

  it('EPUB: the bookmark on screen is the one whose CFI is visible', () => {
    const visible = 'epubcfi(/6/8!/4/2/1:57)';
    const t = setup(
      'epub',
      [
        item({ id: 'a', cfiLocation: 'epubcfi(/6/2!/4/1:0)' }),
        item({ id: 'b', cfiLocation: visible }),
      ],
      {
        getEpub: () => ({ getBookmarkCfi: () => visible, isCfiOnScreen: (cfi) => cfi === visible }),
      },
    );
    expect(t.here.pageBookmark?.id).toBe('b');
    t.destroy();
  });

  it('EPUB: a page turn that keeps the CFI still lifts the ribbon once the layout settles', () => {
    const marked = 'epubcfi(/6/20!/4/2/4,/1:0,/1:1)';
    let onScreen = true;
    let pageInChapter = $state(1);
    const t = setup('epub', [item({ id: 'm', cfiLocation: marked })], {
      getLocationKey: () => pageInChapter,
      getEpub: () => ({ getBookmarkCfi: () => marked, isCfiOnScreen: () => onScreen }),
    });
    expect(t.here.pageBookmark?.id).toBe('m');

    pageInChapter = 2;
    flushSync();
    // The offset lands a frame later than the page number.
    expect(t.here.pageBookmark?.id).toBe('m');
    onScreen = false;
    vi.advanceTimersByTime(200);
    flushSync();

    expect(t.here.pageBookmark).toBeNull();
    t.destroy();
  });

  it('EPUB: saves the first visible character, with the book progression in the locator', () => {
    const t = setup('epub', [], {
      getEpub: () => ({
        getBookmarkCfi: () => 'epubcfi(/6/8!/4/2/1:57)',
        isCfiOnScreen: () => false,
      }),
    });

    t.here.toggleHere();
    vi.advanceTimersByTime(270);

    const [bookId, chapter, place] = t.addBookmark.mock.calls[0]!;
    expect([bookId, chapter]).toEqual(['book-1', 4]);
    expect(place.cfiLocation).toBe('epubcfi(/6/8!/4/2/1:57)');
    expect(place.title).toBe('Capítulo 3');
    expect(JSON.parse(place.locatorJson).locations).toMatchObject({
      fragment: 'epubcfi(/6/8!/4/2/1:57)',
      totalProgression: 0.25,
    });
    t.destroy();
  });

  it('jumps to a bookmark: PDF page, EPUB CFI, or the chapter of an old one with no CFI', () => {
    const pdf = setup('pdf', []);
    pdf.here.goTo(item({ cfiLocation: 'pdfpage:41' }));
    expect(pdf.deps.navigatePdf).toHaveBeenCalledWith(42);
    pdf.destroy();

    const epub = setup('epub', []);
    epub.here.goTo(item({ cfiLocation: 'epubcfi(/6/8!/4/2/1:57)' }));
    expect(epub.deps.navigateEpub).toHaveBeenCalledWith('epubcfi(/6/8!/4/2/1:57)');
    epub.here.goTo(item({ pageNumber: 6, cfiLocation: null }));
    expect(epub.deps.navigateChapter).toHaveBeenCalledWith(5);
    expect(epub.closeBookmarks).toHaveBeenCalledTimes(2);
    epub.destroy();
  });
});
